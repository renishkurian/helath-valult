"""Sign in with Google: verify a Google ID token from the Android app.

The phone gets the token from Google's Credential Manager, requested for the
server's *web* OAuth client id (the same client used for Drive / Gmail). We
check it with Google's tokeninfo endpoint, which validates the signature, and
then insist on the audience, issuer, expiry and a verified email ourselves.
"""
from __future__ import annotations

import json
import time
import urllib.error
import urllib.parse
import urllib.request

from sqlalchemy.orm import Session

TOKENINFO = "https://oauth2.googleapis.com/tokeninfo"
ISSUERS = {"accounts.google.com", "https://accounts.google.com"}


class GoogleTokenError(Exception):
    pass


def client_id(db: Session) -> str:
    from app.drive_backup import oauth_creds
    cid, _ = oauth_creds(db)
    return cid


def _fetch_tokeninfo(id_token: str) -> dict:
    url = TOKENINFO + "?" + urllib.parse.urlencode({"id_token": id_token})
    try:
        with urllib.request.urlopen(url, timeout=10) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        raise GoogleTokenError("Google rejected the sign-in token") from exc
    except (urllib.error.URLError, TimeoutError, ValueError) as exc:
        raise GoogleTokenError("Couldn't reach Google to check the sign-in") from exc


def verify_id_token(id_token: str, expected_aud: str) -> dict:
    """Return {email, name, sub} or raise GoogleTokenError."""
    if not id_token or not expected_aud:
        raise GoogleTokenError("Google sign-in isn't set up on this server")
    info = _fetch_tokeninfo(id_token)
    if info.get("aud") != expected_aud:
        raise GoogleTokenError("Sign-in token was issued for a different app")
    if info.get("iss") not in ISSUERS:
        raise GoogleTokenError("Sign-in token has the wrong issuer")
    try:
        if int(info.get("exp", 0)) < int(time.time()):
            raise GoogleTokenError("Sign-in token has expired")
    except (TypeError, ValueError):
        raise GoogleTokenError("Sign-in token is malformed")
    if str(info.get("email_verified", "")).lower() != "true" or not info.get("email"):
        raise GoogleTokenError("This Google account's email isn't verified")
    return {
        "email": str(info["email"]).strip().lower(),
        "name": (info.get("name") or "").strip(),
        "sub": info.get("sub"),
    }
