"""Today summary + reporting agent history and settings."""
from __future__ import annotations

from datetime import datetime

from fastapi import APIRouter, Depends, HTTPException, Query
from sqlalchemy.orm import Session

from app import models, schemas
from app import reports as agent
from app.database import get_db
from app.deps import get_current_user
from app.summary import build_summary

router = APIRouter(tags=["reports"])


def _out(r: models.Report) -> schemas.ReportOut:
    return schemas.ReportOut(id=r.id, kind=r.kind, title=r.title, body=r.body,
                             created_at=r.created_at, read=r.read_at is not None)


def _owned(db: Session, user: models.User, report_id: str) -> models.Report:
    row = db.query(models.Report).filter(models.Report.id == report_id, models.Report.user_id == user.id).first()
    if not row:
        raise HTTPException(404, "Report not found")
    return row


@router.get("/dashboard/summary")
def dashboard_summary(db: Session = Depends(get_db), current_user: models.User = Depends(get_current_user)):
    """Everything the Today screen shows, in one call."""
    settings = agent.get_settings(db, current_user)
    return build_summary(db, current_user, tz_offset_min=settings.tz_offset_min)


@router.get("/reports", response_model=list[schemas.ReportOut])
def list_reports(
    limit: int = Query(50, ge=1, le=200),
    kind: str | None = None,
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    q = db.query(models.Report).filter(models.Report.user_id == current_user.id)
    if kind:
        q = q.filter(models.Report.kind == kind)
    return [_out(r) for r in q.order_by(models.Report.created_at.desc()).limit(limit).all()]


def _settings_out(db: Session, s: models.ReportSettings, user: models.User) -> schemas.ReportSettingsOut:
    from app.ai_providers import get_default_bundle
    from app.mailer import mail_ready
    from app.telegram_notify import list_recipients, telegram_bot_token

    try:
        tg = bool(telegram_bot_token(db)) and bool(list_recipients(db, user, enabled_only=True))
    except Exception:  # noqa: BLE001
        tg = False
    try:
        ai = bool(get_default_bundle(db, user))
    except Exception:  # noqa: BLE001
        ai = False
    return schemas.ReportSettingsOut(
        enabled=s.enabled, daily=s.daily, daily_hour=s.daily_hour, weekly=s.weekly, weekly_day=s.weekly_day,
        alerts=s.alerts, push=s.push, telegram=s.telegram, email=s.email, ai_summary=s.ai_summary,
        tz_offset_min=s.tz_offset_min, telegram_available=tg, email_available=bool(mail_ready(db)),
        ai_available=ai, last_daily_on=s.last_daily_on, last_weekly_on=s.last_weekly_on,
    )


@router.get("/reports/settings", response_model=schemas.ReportSettingsOut)
def get_report_settings(db: Session = Depends(get_db), current_user: models.User = Depends(get_current_user)):
    return _settings_out(db, agent.get_settings(db, current_user), current_user)


@router.put("/reports/settings", response_model=schemas.ReportSettingsOut)
def update_report_settings(
    body: schemas.ReportSettingsIn,
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    s = agent.get_settings(db, current_user)
    data = body.model_dump(exclude_unset=True, exclude_none=True)
    # Changing the time should let today's digest still go out at the new hour.
    if "daily_hour" in data and data["daily_hour"] != s.daily_hour:
        s.last_daily_on = None
    for k, v in data.items():
        setattr(s, k, v)
    db.commit()
    db.refresh(s)
    return _settings_out(db, s, current_user)


@router.post("/reports/run", response_model=schemas.ReportOut | None)
def run_report_now(
    body: schemas.ReportRunIn,
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    """Produce a report right now (the agent also runs on its own schedule)."""
    s = agent.get_settings(db, current_user)
    if body.kind == "alerts":
        report = agent.check_alerts(db, current_user, s)
        if report is None:
            return None
    elif body.kind in ("daily", "weekly"):
        report = agent.make_digest(db, current_user, body.kind, settings=s)
    else:
        raise HTTPException(400, "kind must be daily, weekly or alerts")
    if body.deliver:
        agent.deliver(db, current_user, report, s)
    return _out(report)


@router.post("/reports/read-all")
def mark_all_read(db: Session = Depends(get_db), current_user: models.User = Depends(get_current_user)):
    n = db.query(models.Report).filter(
        models.Report.user_id == current_user.id, models.Report.read_at.is_(None),
    ).update({models.Report.read_at: datetime.utcnow()}, synchronize_session=False)
    db.commit()
    return {"ok": True, "updated": n}


@router.get("/reports/{report_id}", response_model=schemas.ReportOut)
def get_report(report_id: str, db: Session = Depends(get_db), current_user: models.User = Depends(get_current_user)):
    return _out(_owned(db, current_user, report_id))


@router.post("/reports/{report_id}/read", response_model=schemas.ReportOut)
def mark_read(report_id: str, db: Session = Depends(get_db), current_user: models.User = Depends(get_current_user)):
    row = _owned(db, current_user, report_id)
    if row.read_at is None:
        row.read_at = datetime.utcnow()
        db.commit()
    return _out(row)


@router.delete("/reports/{report_id}", status_code=204)
def delete_report(report_id: str, db: Session = Depends(get_db), current_user: models.User = Depends(get_current_user)):
    db.delete(_owned(db, current_user, report_id))
    db.commit()
