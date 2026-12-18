"""Today summary, reporting agent (schedule, alerts dedupe), report history and privacy."""
from datetime import date, datetime, timedelta

from fastapi.testclient import TestClient

from app import models, reports as agent
from app.database import SessionLocal
from app.main import app

client = TestClient(app)


def _user(tag: str):
    r = client.post("/auth/register", json={
        "email": f"rep-{tag}@example.com", "password": "password123", "full_name": f"Riya {tag}",
    })
    assert r.status_code == 201, r.text
    h = {"Authorization": f"Bearer {r.json()['access_token']}"}
    pid = client.get("/people", headers=h).json()[0]["id"]
    return h, pid


def _seed(h, pid):
    past = (date.today() - timedelta(days=10)).isoformat()
    assert client.post("/vaccinations", headers=h, json={"person_id": pid, "vaccine_name": "Tetanus", "next_due": past}).status_code in (200, 201)
    assert client.post("/medicines", headers=h, json={"person_id": pid, "name": "Metformin", "remaining": 2}).status_code in (200, 201)
    acct = client.get("/finance/accounts", headers=h).json()[0]
    cat = next(c for c in client.get("/finance/categories", headers=h).json() if c["kind"] == "expense")
    ym = date.today().strftime("%Y-%m")
    client.post("/finance/transactions", headers=h, json={
        "account_id": acct["id"], "category_id": cat["id"], "txn_type": "expense", "amount": 900, "txn_date": f"{ym}-01",
    })
    assert client.post("/finance/budgets", headers=h, json={"category_id": cat["id"], "year_month": ym, "amount": 500}).status_code == 200
    return cat


def test_summary_lists_what_needs_attention():
    h, pid = _user("sum")
    cat = _seed(h, pid)
    s = client.get("/dashboard/summary", headers=h).json()
    assert s["first_name"] == "Riya"
    assert [v["name"] for v in s["health"]["overdue_vaccines"]] == ["Tetanus"]
    assert [m["name"] for m in s["health"]["low_medicines"]] == ["Metformin"]
    assert s["money"]["expense"] == 900
    assert s["money"]["over_budget"][0]["category"] == cat["name"]
    titles = [a["title"] for a in s["attention"]]
    assert any("Tetanus" in t for t in titles) and any("over budget" in t for t in titles)
    assert all(a["severity"] in ("high", "medium", "info") for a in s["attention"])


def test_alerts_once_digest_and_history():
    h, pid = _user("alerts")
    _seed(h, pid)
    r = client.post("/reports/run", headers=h, json={"kind": "alerts"})
    assert r.status_code == 200 and r.json() is not None, r.text
    alert = r.json()
    assert alert["kind"] == "alert" and "Tetanus" in alert["body"] and "Metformin" in alert["body"]
    # Same conditions don't alert twice.
    assert client.post("/reports/run", headers=h, json={"kind": "alerts"}).json() is None

    d = client.post("/reports/run", headers=h, json={"kind": "daily"}).json()
    assert d["kind"] == "daily" and d["title"].startswith("Good morning, Riya") and "Needs attention" in d["body"]
    w = client.post("/reports/run", headers=h, json={"kind": "weekly"}).json()
    assert w["title"].startswith("Weekly review") and "Spent" in w["body"]

    listed = client.get("/reports", headers=h).json()
    assert [x["kind"] for x in listed][:3] == ["weekly", "daily", "alert"]
    assert client.get("/dashboard/summary", headers=h).json()["unread_reports"] == 3
    assert client.post(f"/reports/{d['id']}/read", headers=h).json()["read"] is True
    assert client.post("/reports/read-all", headers=h).json()["updated"] == 2
    assert client.get("/dashboard/summary", headers=h).json()["unread_reports"] == 0

    # Another login can't see or delete these reports.
    other, _ = _user("other")
    assert client.get(f"/reports/{d['id']}", headers=other).status_code == 404
    assert client.delete(f"/reports/{d['id']}", headers=other).status_code == 404
    assert client.delete(f"/reports/{d['id']}", headers=h).status_code == 204


def test_settings_validation():
    h, _ = _user("settings")
    s = client.get("/reports/settings", headers=h).json()
    assert s["daily_hour"] == 8 and s["push"] is True and s["ai_summary"] is False
    r = client.put("/reports/settings", headers=h, json={"daily_hour": 21, "weekly_day": 0, "email": True, "tz_offset_min": 330})
    assert r.status_code == 200 and r.json()["daily_hour"] == 21 and r.json()["weekly_day"] == 0
    assert client.put("/reports/settings", headers=h, json={"daily_hour": 25}).status_code == 422


def test_agent_schedule_runs_once_per_day():
    h, _ = _user("sched")
    db = SessionLocal()
    try:
        user = db.query(models.User).filter(models.User.email == "rep-sched@example.com").one()
        s = agent.get_settings(db, user)
        s.daily_hour, s.tz_offset_min, s.alerts, s.push = 8, 0, False, False
        s.weekly_day = (date(2030, 1, 7).weekday() + 3) % 7  # not the test day
        db.commit()
        before = datetime(2030, 1, 7, 7, 59)   # Monday 07:59 UTC
        at = datetime(2030, 1, 7, 8, 0)
        assert agent.run_for_user(db, user, before) == []
        made = agent.run_for_user(db, user, at)
        assert [r.kind for r in made] == ["daily"]
        assert agent.run_for_user(db, user, at + timedelta(hours=3)) == []   # once a day
        assert [r.kind for r in agent.run_for_user(db, user, at + timedelta(days=1))] == ["daily"]
        s.weekly_day = date(2030, 1, 9).weekday()
        db.commit()
        assert [r.kind for r in agent.run_for_user(db, user, datetime(2030, 1, 9, 9, 0))] == ["weekly"]
        s.enabled = False
        db.commit()
        assert agent.run_for_user(db, user, datetime(2030, 1, 10, 9, 0)) == []
    finally:
        db.close()


def test_scheduler_entry_point_survives_a_full_tick():
    _user("tick")
    out = agent.run_due_reports()
    assert isinstance(out, dict) and out["reports"] >= 0
    # Second tick right away produces no duplicate digests.
    assert agent.run_due_reports()["reports"] == 0
