from fastapi import APIRouter, Depends, HTTPException, Request, status
from fastapi.security import OAuth2PasswordRequestForm
from sqlalchemy.orm import Session

from app.database import get_db
from app import models, schemas, security
from app.accounts import AccountExists, create_vault_user
from app.deps import get_current_user, require_owner, vault_id
from app.login_guard import authenticate, client_ip, client_ua, log_attempt, rate_limited, touch_last_seen
from app import totp as totp_util
from app import google_signin

router = APIRouter(prefix="/auth", tags=["auth"])


@router.post("/register", response_model=schemas.LoginResponse, status_code=201)
def register(body: schemas.RegisterRequest, db: Session = Depends(get_db)):
    try:
        user = create_vault_user(
            db, email=body.email, password=body.password,
            full_name=body.full_name, role=models.UserRole.owner.value,
        )
    except AccountExists:
        raise HTTPException(status_code=409, detail="An account with this email already exists")
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc))

    return schemas.LoginResponse(
        access_token=security.create_access_token(user.id),
        refresh_token=security.create_refresh_token(user.id),
    )


@router.post("/login", response_model=schemas.LoginResponse)
def login(
    request: Request,
    form: OAuth2PasswordRequestForm = Depends(),
    db: Session = Depends(get_db),
):
    user, err = authenticate(db, request, email=form.username, password=form.password)
    if err or not user:
        code = status.HTTP_429_TOO_MANY_REQUESTS if err and err.startswith("Too many") else status.HTTP_401_UNAUTHORIZED
        raise HTTPException(status_code=code, detail=err or "Incorrect email or password")
    if totp_util.is_enabled(user):
        return schemas.LoginResponse(
            totp_required=True,
            totp_token=security.create_totp_pending_token(user.id),
        )
    return schemas.LoginResponse(
        access_token=security.create_access_token(user.id),
        refresh_token=security.create_refresh_token(user.id),
    )


@router.get("/google/config", response_model=schemas.GoogleConfigOut)
def google_config(db: Session = Depends(get_db)):
    """Public: the web client id the app asks Google for an ID token against."""
    cid = google_signin.client_id(db)
    return schemas.GoogleConfigOut(enabled=bool(cid), client_id=cid)


@router.post("/google", response_model=schemas.LoginResponse)
def google_login(body: schemas.GoogleLoginIn, request: Request, db: Session = Depends(get_db)):
    """Sign in with a Google ID token. Same rate limits, block and 2FA rules as password login."""
    ip, ua = client_ip(request), client_ua(request)
    if rate_limited(db, "", ip)[0]:
        raise HTTPException(status_code=429, detail="Too many failed attempts. Try again later.")
    try:
        ident = google_signin.verify_id_token(body.id_token, google_signin.client_id(db))
    except google_signin.GoogleTokenError as exc:
        log_attempt(db, email="", ip=ip, user_agent=ua, success=False, reason="google_invalid")
        raise HTTPException(status_code=401, detail=str(exc))
    email = ident["email"]
    user = db.query(models.User).filter(models.User.email == email).first()
    if not user:
        user = db.query(models.User).filter(models.User.email.ilike(email)).first()
    if not user:
        if not body.create:
            log_attempt(db, email=email, ip=ip, user_agent=ua, success=False, reason="google_no_account")
            raise HTTPException(
                status_code=404,
                detail="No Vault account uses this Google email. Sign in with your password, or create an account.",
            )
        import secrets
        try:
            user = create_vault_user(
                db, email=email, password=secrets.token_urlsafe(32),
                full_name=ident["name"] or email.split("@")[0], role=models.UserRole.owner.value,
            )
        except (AccountExists, ValueError) as exc:
            raise HTTPException(status_code=400, detail=str(exc))
    if totp_util.is_blocked(user):
        log_attempt(db, email=email, ip=ip, user_agent=ua, success=False, reason="blocked")
        raise HTTPException(status_code=401, detail="This account is blocked. Ask a super admin to restore access.")
    if totp_util.is_enabled(user):
        log_attempt(db, email=email, ip=ip, user_agent=ua, success=True, reason="google_totp_pending")
        return schemas.LoginResponse(totp_required=True, totp_token=security.create_totp_pending_token(user.id))
    log_attempt(db, email=email, ip=ip, user_agent=ua, success=True, reason="google")
    touch_last_seen(user)
    return schemas.LoginResponse(
        access_token=security.create_access_token(user.id),
        refresh_token=security.create_refresh_token(user.id),
    )


@router.post("/refresh", response_model=schemas.LoginResponse)
async def refresh(
    request: Request,
    db: Session = Depends(get_db),
    refresh_token: str | None = None,
):
    token = refresh_token
    if not token:
        try:
            data = await request.json()
            if isinstance(data, dict):
                token = data.get("refresh_token")
        except Exception:
            token = None
    if not token:
        raise HTTPException(status_code=400, detail="refresh_token required")
    try:
        payload = security.decode_token(str(token))
        if payload.get("type") != "refresh":
            raise ValueError("wrong token type")
    except ValueError:
        raise HTTPException(status_code=401, detail="Invalid or expired refresh token")

    user = db.query(models.User).filter(models.User.id == payload["sub"]).first()
    if not user or totp_util.is_blocked(user):
        raise HTTPException(status_code=401, detail="Invalid refresh token")

    return schemas.LoginResponse(
        access_token=security.create_access_token(user.id),
        refresh_token=security.create_refresh_token(user.id),
    )


@router.get("/me", response_model=schemas.UserOut)
def me(
    current_user: models.User = Depends(get_current_user),
    db: Session = Depends(get_db),
):
    from app import modules as mod

    out = schemas.UserOut.model_validate(current_user)
    out.enabled_modules = mod.enabled_keys(db, current_user)
    return out


@router.post("/invite", response_model=schemas.UserOut, status_code=201)
def invite_viewer(
    body: schemas.InviteViewerRequest,
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    """Invite a family member login (formerly view-only). Prefer POST /family/invite."""
    require_owner(current_user)
    existing = db.query(models.User).filter(models.User.email == body.email).first()
    if existing:
        raise HTTPException(status_code=409, detail="An account with this email already exists")
    import secrets as _secrets
    member = models.User(
        email=body.email,
        hashed_password=security.hash_password(body.password),
        full_name=body.full_name,
        role=models.UserRole.member.value,
        vault_owner_id=vault_id(current_user),
        family_status="accepted",  # legacy invite: bypass pending workflow
    )
    db.add(member)
    db.flush()
    linked_any = False
    for pid in body.person_ids or []:
        person = (
            db.query(models.Person)
            .filter(models.Person.id == pid, models.Person.user_id == vault_id(current_user))
            .first()
        )
        if person:
            db.add(models.ViewerAccess(viewer_user_id=member.id, person_id=person.id))
            if not person.linked_user_id:
                person.linked_user_id = member.id
                linked_any = True
    if not linked_any:
        initials = "".join([p[0].upper() for p in (body.full_name or "FM").split()[:2]]) or "FM"
        db.add(models.Person(
            user_id=vault_id(current_user),
            linked_user_id=member.id,
            name=body.full_name,
            relation=models.Relation.other,
            avatar_initials=initials,
            ice_token=_secrets.token_urlsafe(18),
        ))
    db.commit()
    db.refresh(member)
    return member


@router.get("/members", response_model=list[schemas.UserOut])
def list_vault_members(
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    require_owner(current_user)
    return (
        db.query(models.User)
        .filter(models.User.vault_owner_id == vault_id(current_user))
        .order_by(models.User.created_at.asc())
        .all()
    )


@router.delete("/members/{user_id}", status_code=204)
def remove_vault_member(
    user_id: str,
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    require_owner(current_user)
    if user_id == current_user.id:
        raise HTTPException(status_code=400, detail="Cannot remove yourself")
    member = (
        db.query(models.User)
        .filter(models.User.id == user_id, models.User.vault_owner_id == vault_id(current_user))
        .first()
    )
    if not member:
        raise HTTPException(status_code=404, detail="Member not found")
    db.query(models.DeviceToken).filter(models.DeviceToken.user_id == member.id).delete()
    db.query(models.ViewerAccess).filter(models.ViewerAccess.viewer_user_id == member.id).delete()
    db.delete(member)
    db.commit()


@router.post("/devices", status_code=204)
def register_device(
    body: schemas.DeviceTokenIn,
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    existing = db.query(models.DeviceToken).filter(models.DeviceToken.token == body.token).first()
    if existing:
        existing.user_id = current_user.id
        existing.platform = body.platform
    else:
        db.add(models.DeviceToken(user_id=current_user.id, token=body.token, platform=body.platform))
    db.commit()


@router.post("/totp/setup", response_model=schemas.TotpSetupOut)
def totp_setup(db: Session = Depends(get_db), current_user: models.User = Depends(get_current_user)):
    require_owner(current_user)
    secret = totp_util.begin_setup(current_user)
    db.commit()
    return schemas.TotpSetupOut(secret=secret, otpauth_url=totp_util.otpauth_url(current_user.email, secret))


@router.post("/totp/enable", status_code=204)
def totp_enable(body: schemas.TotpVerifyIn, db: Session = Depends(get_db), current_user: models.User = Depends(get_current_user)):
    require_owner(current_user)
    if not totp_util.verify_code(current_user, body.code):
        raise HTTPException(status_code=400, detail="Invalid authenticator code")
    totp_util.enable(current_user)
    db.commit()


@router.post("/totp/disable", status_code=204)
def totp_disable(body: schemas.TotpVerifyIn, db: Session = Depends(get_db), current_user: models.User = Depends(get_current_user)):
    require_owner(current_user)
    if current_user.totp_enabled and not totp_util.verify_code(current_user, body.code):
        raise HTTPException(status_code=400, detail="Invalid authenticator code")
    totp_util.disable(current_user)
    db.commit()


@router.post("/app-approve", response_model=schemas.UserOut)
def set_app_approve(
    body: schemas.AppApproveIn,
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    require_owner(current_user)
    current_user.app_approve = bool(body.enabled)
    if not current_user.app_approve:
        db.query(models.LoginChallenge).filter(
            models.LoginChallenge.user_id == current_user.id,
            models.LoginChallenge.status == "pending",
        ).update({"status": "expired"}, synchronize_session=False)
    db.commit()
    db.refresh(current_user)
    return current_user


@router.post("/ask-ai-fab", response_model=schemas.UserOut)
def set_ask_ai_fab(
    body: schemas.AskAiFabIn,
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    current_user.show_ask_ai_fab = bool(body.enabled)
    db.commit()
    db.refresh(current_user)
    return current_user


@router.get("/vault-lock", response_model=schemas.VaultLockStatusOut)
def vault_lock_status(
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    from app import vault_lock as vlock
    return schemas.VaultLockStatusOut(
        passwords=vlock.is_locked(current_user, "passwords"),
        locker=vlock.is_locked(current_user, "locker"),
        health=vlock.is_locked(current_user, "health"),
        methods=vlock.unlock_methods(current_user, db),
        unlock_minutes=vlock.UNLOCK_MINUTES,
    )


@router.post("/vault-lock", response_model=schemas.UserOut)
def set_vault_lock(
    body: schemas.VaultLockIn,
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    from app import vault_lock as vlock
    require_owner(current_user)
    module = vlock.normalize_module(body.module)
    if not module:
        raise HTTPException(status_code=400, detail="Unknown module")
    if body.enabled and not vlock.can_use_locks(current_user, db):
        raise HTTPException(
            status_code=400,
            detail="Enable authenticator or configure outbound email before locking a vault",
        )
    if totp_util.is_enabled(current_user):
        if not totp_util.verify_code(current_user, body.code or ""):
            raise HTTPException(status_code=400, detail="Invalid authenticator code")
    vlock.set_lock(current_user, module, body.enabled)
    db.commit()
    db.refresh(current_user)
    return current_user


@router.post("/vault-lock/email", status_code=204)
def vault_lock_email(
    body: schemas.VaultUnlockEmailIn,
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    from app import vault_lock as vlock
    module = vlock.normalize_module(body.module)
    if not module:
        raise HTTPException(status_code=400, detail="Unknown module")
    if not vlock.is_locked(current_user, module):
        raise HTTPException(status_code=400, detail="This vault is not locked")
    if not vlock.issue_api_email_otp(db, current_user, module):
        raise HTTPException(status_code=400, detail="Could not send email OTP")


@router.post("/vault-lock/unlock", response_model=schemas.VaultUnlockOut)
def vault_lock_unlock(
    body: schemas.VaultUnlockIn,
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    from app import vault_lock as vlock
    module = vlock.normalize_module(body.module)
    if not module:
        raise HTTPException(status_code=400, detail="Unknown module")
    if not vlock.is_locked(current_user, module):
        raise HTTPException(status_code=400, detail="This vault is not locked")
    if not vlock.verify_api_unlock_code(db, current_user, module, body.code, method=body.method):
        raise HTTPException(status_code=401, detail="Invalid unlock code")
    token = vlock.create_unlock_token(current_user.id, module)
    return schemas.VaultUnlockOut(
        module=module,
        unlock_token=token,
        expires_in_seconds=vlock.UNLOCK_MINUTES * 60,
    )


@router.post("/vault-lock/item-email", status_code=204)
def vault_lock_item_email(
    body: schemas.VaultItemUnlockEmailIn,
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    """Email a one-time code to unlock a single 2FA-protected item (API clients)."""
    from app import vault_lock as vlock
    kind = vlock.normalize_item_kind(body.kind)
    if not kind or not body.item_id:
        raise HTTPException(status_code=400, detail="Unknown item")
    item = vlock.load_item(db, current_user, kind, body.item_id)
    if not item or not vlock.item_requires_2fa(item):
        raise HTTPException(status_code=400, detail="This item is not locked")
    if not vlock.issue_api_item_email_otp(db, current_user, kind, item):
        raise HTTPException(status_code=400, detail="Could not send email OTP")


@router.post("/vault-lock/item-unlock", response_model=schemas.VaultItemUnlockOut)
def vault_lock_item_unlock(
    body: schemas.VaultItemUnlockIn,
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    from app import vault_lock as vlock
    kind = vlock.normalize_item_kind(body.kind)
    if not kind or not body.item_id:
        raise HTTPException(status_code=400, detail="Unknown item")
    item = vlock.load_item(db, current_user, kind, body.item_id)
    if not item or not vlock.item_requires_2fa(item):
        raise HTTPException(status_code=400, detail="This item is not locked")
    method = (body.method or "auto").strip().lower()
    ok = False
    if method in ("auto", "totp", "authenticator") and totp_util.is_enabled(current_user):
        ok = totp_util.verify_code(current_user, body.code)
    if not ok and method in ("auto", "email"):
        ok = vlock.verify_api_item_email_otp(db, current_user, kind, body.item_id, body.code)
    if not ok:
        raise HTTPException(status_code=401, detail="Invalid unlock code")
    token = vlock.create_item_unlock_token(current_user.id, kind, body.item_id)
    return schemas.VaultItemUnlockOut(
        kind=kind,
        item_id=body.item_id,
        unlock_token=token,
        expires_in_seconds=vlock.UNLOCK_MINUTES * 60,
    )


@router.post("/totp/verify", response_model=schemas.LoginResponse)
def totp_verify(body: schemas.TotpVerifyIn, request: Request, db: Session = Depends(get_db)):
    if not body.totp_token:
        raise HTTPException(status_code=400, detail="Missing totp token")
    user = totp_util.pending_user(db, body.totp_token)
    if not user or totp_util.is_blocked(user) or not totp_util.is_enabled(user):
        raise HTTPException(status_code=401, detail="Invalid or expired totp token")
    ip, ua = client_ip(request), client_ua(request)
    blocked, retry = rate_limited(db, user.email, ip)
    if blocked:
        log_attempt(db, email=user.email, ip=ip, user_agent=ua, success=False, reason="rate_limited")
        raise HTTPException(status_code=429, detail=f"Too many failed attempts. Try again in {retry} minute(s).")
    if not totp_util.verify_code(user, body.code):
        log_attempt(db, email=user.email, ip=ip, user_agent=ua, success=False, reason="totp_bad")
        raise HTTPException(status_code=401, detail="Invalid authenticator code")
    log_attempt(db, email=user.email, ip=ip, user_agent=ua, success=True, reason="ok")
    touch_last_seen(user)
    return schemas.LoginResponse(
        access_token=security.create_access_token(user.id),
        refresh_token=security.create_refresh_token(user.id),
    )


@router.get("/login-challenges", response_model=list[schemas.LoginChallengeOut])
def list_login_challenges(
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    from app.login_challenge import pending_for_user
    return pending_for_user(db, current_user.id)


@router.get("/login-challenges/{challenge_id}", response_model=schemas.LoginChallengeOut)
def get_login_challenge(
    challenge_id: str,
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    from app.login_challenge import get_challenge, parse_qr_payload
    cid = parse_qr_payload(challenge_id) or challenge_id
    row = get_challenge(db, cid)
    if not row or row.user_id != current_user.id or row.status != "pending":
        raise HTTPException(status_code=404, detail="Login request not found")
    return row


@router.post("/login-challenges/{challenge_id}/approve", status_code=204)
def approve_login_challenge(
    challenge_id: str,
    request: Request,
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    from app.login_challenge import KIND_QR, decide, get_challenge, parse_qr_payload
    cid = parse_qr_payload(challenge_id) or challenge_id
    row = get_challenge(db, cid)
    if not row or row.user_id != current_user.id:
        raise HTTPException(status_code=404, detail="Login request not found")
    if not decide(db, row, "approved"):
        raise HTTPException(status_code=409, detail="This login request is no longer pending")
    reason = "qr_ok" if (getattr(row, "kind", None) or "") == KIND_QR else "app_ok"
    log_attempt(
        db, email=current_user.email, ip=client_ip(request),
        user_agent=client_ua(request), success=True, reason=reason,
    )


@router.post("/login-challenges/{challenge_id}/deny", status_code=204)
def deny_login_challenge(
    challenge_id: str,
    request: Request,
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    from app.login_challenge import KIND_QR, decide, get_challenge, parse_qr_payload
    cid = parse_qr_payload(challenge_id) or challenge_id
    row = get_challenge(db, cid)
    if not row or row.user_id != current_user.id:
        raise HTTPException(status_code=404, detail="Login request not found")
    if not decide(db, row, "denied"):
        raise HTTPException(status_code=409, detail="This login request is no longer pending")
    reason = "qr_denied" if (getattr(row, "kind", None) or "") == KIND_QR else "app_denied"
    log_attempt(
        db, email=current_user.email, ip=client_ip(request),
        user_agent=client_ua(request), success=False, reason=reason,
    )
