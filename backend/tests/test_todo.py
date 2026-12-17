"""To Do module: CRUD, ETA validation, QA flag/status sync, vault scoping."""
from fastapi.testclient import TestClient

from app.main import app

client = TestClient(app)


def _auth(email: str) -> dict:
    r = client.post(
        "/auth/register",
        json={"email": email, "password": "password123", "full_name": "Todo Tester"},
    )
    assert r.status_code == 201, r.text
    return {"Authorization": f"Bearer {r.json()['access_token']}"}


def test_todo_crud_and_filters():
    h = _auth("todo_crud@example.com")
    r = client.post("/todo", json={"description": "Ship release", "final_eta": "2026-12-31"}, headers=h)
    assert r.status_code == 201, r.text
    task = r.json()
    assert task["status"] == "pending" and task["ready_for_qa"] is False

    later = client.post(
        "/todo", json={"description": "Write docs", "final_eta": "2027-01-15T10:00:00", "ready_for_qa": True}, headers=h
    ).json()
    assert later["final_eta"] == "2027-01-15"
    assert later["status"] == "ready_for_qa"

    listed = client.get("/todo", headers=h).json()
    assert [t["id"] for t in listed] == [task["id"], later["id"]]  # ETA ascending
    assert [t["id"] for t in client.get("/todo?ready_for_qa=true", headers=h).json()] == [later["id"]]

    done = client.patch(f"/todo/{task['id']}", json={"status": "done"}, headers=h)
    assert done.status_code == 200 and done.json()["status"] == "done"
    assert [t["id"] for t in client.get("/todo?status=done", headers=h).json()] == [task["id"]]

    assert client.delete(f"/todo/{task['id']}", headers=h).status_code == 204
    assert client.get(f"/todo/{task['id']}", headers=h).status_code == 404
    assert len(client.get("/todo", headers=h).json()) == 1


def test_todo_validation():
    h = _auth("todo_validate@example.com")
    assert client.post("/todo", json={"description": "x", "final_eta": ""}, headers=h).status_code == 400
    assert client.post("/todo", json={"description": "x", "final_eta": "next week"}, headers=h).status_code == 400
    assert client.post("/todo", json={"description": "   ", "final_eta": "2026-12-31"}, headers=h).status_code == 400
    tid = client.post("/todo", json={"description": "x", "final_eta": "2026-12-31"}, headers=h).json()["id"]
    assert client.patch(f"/todo/{tid}", json={"status": "bogus"}, headers=h).status_code == 400
    assert client.patch(f"/todo/{tid}", json={"final_eta": "  "}, headers=h).status_code == 400
    assert client.get("/todo?status=bogus", headers=h).status_code == 400


def test_todo_qa_flag_tracks_status():
    h = _auth("todo_qa@example.com")
    tid = client.post("/todo", json={"description": "x", "final_eta": "2026-12-31"}, headers=h).json()["id"]
    r = client.patch(f"/todo/{tid}", json={"ready_for_qa": True}, headers=h).json()
    assert r["status"] == "ready_for_qa"
    r = client.patch(f"/todo/{tid}", json={"ready_for_qa": False}, headers=h).json()
    assert r["status"] == "pending"
    r = client.patch(f"/todo/{tid}", json={"status": "ready_for_qa"}, headers=h).json()
    assert r["ready_for_qa"] is True
    r = client.patch(f"/todo/{tid}", json={"status": "done"}, headers=h).json()
    # Unflagging finished work does not reopen it.
    r = client.patch(f"/todo/{tid}", json={"ready_for_qa": False}, headers=h).json()
    assert r["status"] == "done" and r["ready_for_qa"] is False


def test_todo_is_private_to_vault():
    a = _auth("todo_owner_a@example.com")
    b = _auth("todo_owner_b@example.com")
    tid = client.post("/todo", json={"description": "secret", "final_eta": "2026-12-31"}, headers=a).json()["id"]
    assert client.get(f"/todo/{tid}", headers=b).status_code == 404
    assert client.patch(f"/todo/{tid}", json={"status": "done"}, headers=b).status_code == 404
    assert client.delete(f"/todo/{tid}", headers=b).status_code == 404
    assert client.get("/todo", headers=b).json() == []
