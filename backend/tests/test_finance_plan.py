"""Budgets (upsert, SQL spent totals) and auto-tag rules validation."""
from datetime import date

from fastapi.testclient import TestClient

from app.main import app

client = TestClient(app)


def _headers(tag: str):
    r = client.post("/auth/register", json={
        "email": f"planner-{tag}@example.com", "password": "password123", "full_name": "Plan User",
    })
    assert r.status_code == 201, r.text
    return {"Authorization": f"Bearer {r.json()['access_token']}"}


def _setup(h):
    acct = client.get("/finance/accounts", headers=h).json()[0]
    cat = next(c for c in client.get("/finance/categories", headers=h).json() if c["kind"] == "expense")
    return acct, cat


def test_budget_upsert_and_spent():
    h = _headers("budget")
    acct, cat = _setup(h)
    ym = date.today().strftime("%Y-%m")
    for amt in (120, 80):
        r = client.post("/finance/transactions", headers=h, json={
            "account_id": acct["id"], "category_id": cat["id"], "txn_type": "expense",
            "amount": amt, "txn_date": f"{ym}-01",
        })
        assert r.status_code == 200, r.text

    r = client.post("/finance/budgets", headers=h, json={"category_id": cat["id"], "year_month": ym, "amount": 500})
    assert r.status_code == 200, r.text
    assert r.json()["spent"] == 200
    first_id = r.json()["id"]

    # Same category + month updates instead of duplicating.
    r = client.post("/finance/budgets", headers=h, json={"category_id": cat["id"], "year_month": ym, "amount": 300})
    assert r.status_code == 200 and r.json()["id"] == first_id and r.json()["amount"] == 300
    rows = client.get(f"/finance/budgets?year_month={ym}", headers=h).json()
    assert len(rows) == 1 and rows[0]["spent"] == 200 and rows[0]["amount"] == 300

    assert client.post("/finance/budgets", headers=h, json={"category_id": cat["id"], "year_month": "2026-13", "amount": 5}).status_code == 400
    assert client.post("/finance/budgets", headers=h, json={"category_id": cat["id"], "year_month": ym, "amount": 0}).status_code == 400

    assert client.delete(f"/finance/budgets/{first_id}", headers=h).status_code == 200
    assert client.get(f"/finance/budgets?year_month={ym}", headers=h).json() == []


def test_rules_validation_and_delete():
    h = _headers("rules")
    _, cat = _setup(h)
    assert client.post("/finance/rules", headers=h, json={"match_text": "  "}).status_code == 400
    assert client.post("/finance/rules", headers=h, json={"match_text": "x", "txn_type": "bogus"}).status_code == 400
    assert client.post("/finance/rules", headers=h, json={"match_text": "x", "category_id": "nope"}).status_code == 404
    r = client.post("/finance/rules", headers=h, json={"match_text": " SWIGGY ", "category_id": cat["id"], "txn_type": "expense"})
    assert r.status_code == 200, r.text
    assert r.json()["match_text"] == "SWIGGY" and r.json()["category_name"] == cat["name"]
    rid = r.json()["id"]
    assert [x["id"] for x in client.get("/finance/rules", headers=h).json()] == [rid]
    assert client.delete(f"/finance/rules/{rid}", headers=h).status_code == 200
    assert client.get("/finance/rules", headers=h).json() == []


def test_recurring_delete():
    h = _headers("recurring")
    acct, _ = _setup(h)
    r = client.post("/finance/recurring", headers=h, json={"account_id": acct["id"], "amount": 99, "next_due": "2026-05-01"})
    assert r.status_code == 200, r.text
    assert client.delete(f"/finance/recurring/{r.json()['id']}", headers=h).status_code == 200
    assert client.delete(f"/finance/recurring/{r.json()['id']}", headers=h).status_code == 404
