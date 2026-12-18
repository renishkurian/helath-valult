"""Sign in with Google: token checks, existing vs new accounts, 2FA and blocked users."""
import time

import pytest
from fastapi.testclient import TestClient

from app import google_signin, models
from app.database import SessionLocal
from app.main import app

client = TestClient(app)
CID = "web-client.apps.googleusercontent.com"
TOKEN = "x" * 40


@pytest.fixture
def google(monkeypatch):
    info = {}
    monkeypatch.setattr(google_signin, "client_id", lambda db: CID)
    monkeypatch.setattr(google_signin, "_fetch_tokeninfo", lambda t: dict(info))

    def set_(email, **over):
        info.clear()
        info.update({"aud": CID, "iss": "https://accounts.google.com", "exp": str(int(time.time()) + 600),
                     "email": email, "email_verified": "true", "name": "Gina G", "sub": "123"})
        info.update(over)
    return set_


def test_config_reports_client_id(google):
    r = client.get("/auth/google/config")
    assert r.json() == {"enabled": True, "client_id": CID}


def test_existing_account_signs_in(google):
    client.post("/auth/register", json={"email": "gl-old@example.com", "password": "password123", "full_name": "Old"})
    google("GL-Old@example.com")
    r = client.post("/auth/google", json={"id_token": TOKEN})
    assert r.status_code == 200, r.text
    h = {"Authorization": f"Bearer {r.json()['access_token']}"}
    assert client.get("/auth/me", headers=h).json()["email"] == "gl-old@example.com"


def test_unknown_email_needs_create(google):
    google("gl-new@example.com")
    assert client.post("/auth/google", json={"id_token": TOKEN}).status_code == 404
    r = client.post("/auth/google", json={"id_token": TOKEN, "create": True})
    assert r.status_code == 200 and r.json()["access_token"]
    # Second time it's a normal sign-in, no duplicate.
    assert client.post("/auth/google", json={"id_token": TOKEN, "create": True}).status_code == 200
    db = SessionLocal()
    assert db.query(models.User).filter(models.User.email == "gl-new@example.com").count() == 1
    db.close()


@pytest.mark.parametrize("bad", [
    {"aud": "someone-else"}, {"iss": "evil.example"}, {"email_verified": "false"},
    {"exp": str(int(time.time()) - 5)},
])
def test_bad_tokens_rejected(google, bad):
    google("gl-bad@example.com", **bad)
    assert client.post("/auth/google", json={"id_token": TOKEN, "create": True}).status_code == 401


def test_totp_and_blocked_still_apply(google):
    client.post("/auth/register", json={"email": "gl-2fa@example.com", "password": "password123", "full_name": "Two"})
    db = SessionLocal()
    u = db.query(models.User).filter(models.User.email == "gl-2fa@example.com").first()
    u.totp_enabled = True
    u.totp_secret_enc = "x"
    db.commit()
    google("gl-2fa@example.com")
    r = client.post("/auth/google", json={"id_token": TOKEN}).json()
    assert r["totp_required"] and not r["access_token"]
    u.totp_enabled = False
    u.blocked = True
    db.commit()
    db.close()
    assert client.post("/auth/google", json={"id_token": TOKEN}).status_code == 401


def test_disabled_when_no_client(monkeypatch):
    monkeypatch.setattr(google_signin, "client_id", lambda db: "")
    assert client.get("/auth/google/config").json()["enabled"] is False
    assert client.post("/auth/google", json={"id_token": TOKEN}).status_code == 401
