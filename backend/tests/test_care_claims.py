"""Claims edit/delete: status validation, no cross-vault person moves; growth/UHID delete."""
from fastapi.testclient import TestClient

from app.main import app

client = TestClient(app)


def _user(tag: str):
    r = client.post("/auth/register", json={
        "email": f"claims-{tag}@example.com", "password": "password123", "full_name": f"Claims {tag}",
    })
    assert r.status_code == 201, r.text
    h = {"Authorization": f"Bearer {r.json()['access_token']}"}
    people = client.get("/people", headers=h).json()
    if not people:
        people = [client.post("/people", headers=h, json={"name": f"Person {tag}"}).json()]
    return h, people[0]["id"]


def test_claim_edit_status_and_delete():
    h, pid = _user("a")
    r = client.post("/claims", headers=h, json={"person_id": pid, "insurer": "Star", "amount": "1200"})
    assert r.status_code == 201, r.text
    cid = r.json()["id"]
    assert client.post("/claims", headers=h, json={"person_id": pid, "status": "weird"}).status_code == 400

    r = client.patch(f"/claims/{cid}", headers=h, json={"status": "submitted", "claim_number": "CL-9"})
    assert r.status_code == 200 and r.json()["status"] == "submitted" and r.json()["insurer"] == "Star"
    assert client.patch(f"/claims/{cid}", headers=h, json={"status": "weird"}).status_code == 400

    assert client.delete(f"/claims/{cid}", headers=h).status_code == 204
    assert client.get(f"/claims?person_id={pid}", headers=h).json() == []


def test_claim_cannot_move_to_other_vault_person():
    h, pid = _user("owner")
    other_h, other_pid = _user("other")
    cid = client.post("/claims", headers=h, json={"person_id": pid, "insurer": "X"}).json()["id"]
    # person_id is no longer accepted on update; it stays with the original person.
    r = client.patch(f"/claims/{cid}", headers=h, json={"person_id": other_pid, "notes": "n"})
    assert r.status_code == 200 and r.json()["person_id"] == pid
    # Another vault can't edit or delete it.
    assert client.patch(f"/claims/{cid}", headers=other_h, json={"notes": "x"}).status_code == 404
    assert client.delete(f"/claims/{cid}", headers=other_h).status_code == 404


def test_growth_and_uhid_delete():
    h, pid = _user("g")
    g = client.post("/growth", headers=h, json={"person_id": pid, "measured_at": "2026-01-01", "height_cm": "100"})
    assert g.status_code in (200, 201), g.text
    u = client.post("/uhids", headers=h, json={"person_id": pid, "hospital_name": "AIMS", "uhid": "U1"})
    assert u.status_code in (200, 201), u.text
    assert client.delete(f"/growth/{g.json()['id']}", headers=h).status_code == 204
    assert client.delete(f"/uhids/{u.json()['id']}", headers=h).status_code == 204
    assert client.get(f"/growth?person_id={pid}", headers=h).json() == []
    assert client.get(f"/uhids?person_id={pid}", headers=h).json() == []
