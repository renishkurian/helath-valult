"""Duplicate finder: same bytes in two documents is a group; within one document is not."""
from fastapi.testclient import TestClient

from app.main import app

client = TestClient(app)


def test_duplicate_groups():
    r = client.post("/auth/register", json={"email": "dups@example.com", "password": "password123", "full_name": "Dup User"})
    assert r.status_code == 201, r.text
    h = {"Authorization": f"Bearer {r.json()['access_token']}"}
    pid = client.get("/people", headers=h).json()[0]["id"]
    client.post("/cards", json={"person_id": pid, "hospital_name": "City Lab"}, headers=h)

    def upload(title, files):
        form = {"person_id": pid, "category": "lab_report", "title": title, "hospital_name": "City Lab"}
        r = client.post("/documents", data=form, files=files, headers=h)
        assert r.status_code == 201, r.text
        return r.json()["id"]

    assert client.get("/documents/duplicates", headers=h).json() == []
    # One document holding the same bytes twice is not a duplicate group.
    upload("Twice", [("files", ("a.txt", b"same-inside", "text/plain")), ("files", ("b.txt", b"same-inside", "text/plain"))])
    assert client.get("/documents/duplicates", headers=h).json() == []

    d1 = upload("First", [("files", ("x.txt", b"shared bytes", "text/plain"))])
    d2 = upload("Second", [("files", ("y.txt", b"shared bytes", "text/plain"))])
    groups = client.get("/documents/duplicates", headers=h).json()
    assert len(groups) == 1
    assert sorted(groups[0]["document_ids"]) == sorted([d1, d2])
    assert sorted(groups[0]["filenames"]) == ["x.txt", "y.txt"]

    # Trashed documents drop out.
    assert client.delete(f"/documents/{d2}", headers=h).status_code in (200, 204)
    assert client.get("/documents/duplicates", headers=h).json() == []
