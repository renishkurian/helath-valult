"""One-call summary of everything that needs attention, for the app's Today screen
and the reporting agent's digests.

Respects module access (disabled modules are left out), vault locks (a locked
module only reports that it is locked) and family visibility (members see the
people and money they are allowed to see).
"""
from __future__ import annotations

from datetime import date, datetime, timedelta
from typing import Any, Optional

from sqlalchemy import func
from sqlalchemy.orm import Session

from app import models
from app.deps import visible_person_ids, vault_id
from app.family_access import is_family_admin
from app.modules import enabled_keys
from app.vault_lock import is_locked

LOW_MEDICINE = 5
EXPIRY_DAYS = 30
UPCOMING_DAYS = 7


def _parse_date(value: Optional[str]) -> Optional[date]:
    if not value:
        return None
    try:
        return date.fromisoformat(str(value)[:10])
    except ValueError:
        return None


def local_now(tz_offset_min: int = 330) -> datetime:
    """Naive local time for a UTC offset (the vault's users are mostly IST)."""
    return datetime.utcnow() + timedelta(minutes=tz_offset_min)


def _first_name(user: models.User) -> str:
    return (user.full_name or user.email or "").strip().split(" ")[0] or "there"


def _visible_people(db: Session, user: models.User) -> dict[str, str]:
    q = db.query(models.Person.id, models.Person.name).filter(models.Person.user_id == vault_id(user))
    allowed = visible_person_ids(db, user)
    if allowed is not None:
        q = q.filter(models.Person.id.in_(allowed or {"-"}))
    return {pid: name for pid, name in q.all()}


def _health(db: Session, user: models.User, today: date, tz_offset_min: int) -> dict[str, Any]:
    if is_locked(user, "health"):
        return {"locked": True}
    people = _visible_people(db, user)
    out: dict[str, Any] = {
        "locked": False, "people": len(people),
        "reminders_today": [], "upcoming_reminders": [], "overdue_vaccines": [],
        "due_vaccines": [], "low_medicines": [], "expiring": [],
    }
    if not people:
        return out
    pids = list(people)

    # Reminder times are compared in UTC elsewhere (see process_due_reminders).
    now = datetime.utcnow()
    end_of_day = datetime.combine(today, datetime.max.time()) - timedelta(minutes=tz_offset_min)
    horizon = now + timedelta(days=UPCOMING_DAYS)
    rems = (
        db.query(models.Reminder)
        .filter(models.Reminder.person_id.in_(pids), models.Reminder.is_active.is_(True),
                models.Reminder.remind_at >= now - timedelta(hours=1), models.Reminder.remind_at <= horizon)
        .order_by(models.Reminder.remind_at).limit(20).all()
    )
    for r in rems:
        item = {"id": r.id, "title": r.title, "person": people.get(r.person_id), "at": r.remind_at.isoformat()}
        (out["reminders_today"] if r.remind_at <= end_of_day else out["upcoming_reminders"]).append(item)

    vax = db.query(models.VaccinationRecord).filter(
        models.VaccinationRecord.person_id.in_(pids), models.VaccinationRecord.next_due.isnot(None),
    ).all()
    for v in vax:
        due = _parse_date(v.next_due)
        if not due:
            continue
        item = {"id": v.id, "name": v.vaccine_name, "person": people.get(v.person_id), "due": due.isoformat()}
        if due < today:
            out["overdue_vaccines"].append(item)
        elif due <= today + timedelta(days=EXPIRY_DAYS):
            out["due_vaccines"].append(item)

    meds = db.query(models.Medicine).filter(
        models.Medicine.person_id.in_(pids), models.Medicine.remaining.isnot(None),
        models.Medicine.remaining <= LOW_MEDICINE,
    ).all()
    out["low_medicines"] = [
        {"id": m.id, "name": m.name, "person": people.get(m.person_id), "remaining": m.remaining} for m in meds
    ]

    limit = today + timedelta(days=EXPIRY_DAYS)
    for c in db.query(models.HospitalCard).filter(
        models.HospitalCard.person_id.in_(pids), models.HospitalCard.valid_till.isnot(None),
    ).all():
        d = _parse_date(c.valid_till)
        if d and d <= limit:
            out["expiring"].append({"kind": "card", "id": c.id, "title": f"{c.hospital_name} card",
                                    "person": people.get(c.person_id), "date": d.isoformat(), "days": (d - today).days})
    for doc in db.query(models.Document).filter(
        models.Document.person_id.in_(pids), models.Document.deleted_at.is_(None),
        models.Document.expiry_date.isnot(None), models.Document.expiry_date <= limit.isoformat(),
    ).all():
        d = _parse_date(doc.expiry_date)
        if d:
            out["expiring"].append({"kind": "document", "id": doc.id, "title": doc.title,
                                    "person": people.get(doc.person_id), "date": d.isoformat(), "days": (d - today).days})
    out["expiring"].sort(key=lambda e: e["date"])
    for key in ("overdue_vaccines", "due_vaccines"):
        out[key].sort(key=lambda v: v["due"])
    return out


def _money(db: Session, user: models.User, today: date) -> dict[str, Any]:
    from app.routers import finance as fin

    uid = vault_id(user)
    ym = today.strftime("%Y-%m")
    prev_ym = (today.replace(day=1) - timedelta(days=1)).strftime("%Y-%m")
    income, expense = fin._month_totals(db, uid, ym, viewer=user)
    _, prev_expense = fin._month_totals(db, uid, prev_ym, viewer=user)
    out: dict[str, Any] = {
        "month": ym, "income": fin._f(income), "expense": fin._f(expense),
        "net": fin._f(income - expense), "prev_expense": fin._f(prev_expense),
        "budget_total": 0.0, "budget_spent": 0.0, "over_budget": [], "near_budget": [],
        "upcoming_payments": [],
    }
    if not is_family_admin(user):
        return out  # budgets and EMIs are vault-wide; members see their own totals only

    start, end = fin._month_bounds(ym)
    budgets = db.query(models.FinanceBudget).filter(
        models.FinanceBudget.user_id == uid, models.FinanceBudget.year_month == ym,
    ).all()
    if budgets:
        cats = fin._cat_map(db, uid)
        spent = dict(
            fin._txn_query(db, uid).filter(
                models.FinanceTransaction.txn_type == "expense",
                models.FinanceTransaction.txn_date >= start, models.FinanceTransaction.txn_date <= end,
                models.FinanceTransaction.category_id.in_([b.category_id for b in budgets]),
            ).with_entities(models.FinanceTransaction.category_id, func.sum(models.FinanceTransaction.amount))
            .group_by(models.FinanceTransaction.category_id).all()
        )
        for b in budgets:
            amt, sp = fin._f(b.amount), fin._f(spent.get(b.category_id) or 0)
            out["budget_total"] += amt
            out["budget_spent"] += sp
            item = {"id": b.id, "category": cats[b.category_id].name if b.category_id in cats else "Category",
                    "amount": amt, "spent": sp, "pct": round(sp * 100 / amt) if amt else 0}
            if amt and sp > amt:
                out["over_budget"].append(item)
            elif amt and sp >= 0.8 * amt:
                out["near_budget"].append(item)

    horizon = (today + timedelta(days=UPCOMING_DAYS)).isoformat()
    emis = db.query(models.FinanceEmi).filter(
        models.FinanceEmi.user_id == uid, models.FinanceEmi.active.is_(True),
        models.FinanceEmi.next_due.isnot(None), models.FinanceEmi.next_due <= horizon,
    ).order_by(models.FinanceEmi.next_due).limit(10).all()
    out["upcoming_payments"] = [
        {"id": e.id, "name": e.name, "amount": fin._f(e.amount), "due": e.next_due,
         "overdue": (e.next_due or "") < today.isoformat()} for e in emis
    ]
    return out


def _tasks(db: Session, user: models.User, today: date) -> dict[str, Any]:
    rows = db.query(models.TodoTask).filter(
        models.TodoTask.user_id == vault_id(user), models.TodoTask.deleted_at.is_(None),
        models.TodoTask.status != models.TodoStatus.done.value,
    ).order_by(models.TodoTask.final_eta).all()
    t = today.isoformat()
    overdue = [r for r in rows if r.final_eta < t]
    due_today = [r for r in rows if r.final_eta == t]
    brief = lambda r: {"id": r.id, "description": r.description[:140], "eta": r.final_eta, "status": r.status}  # noqa: E731
    return {
        "open": len(rows), "overdue_count": len(overdue), "due_today_count": len(due_today),
        "overdue": [brief(r) for r in overdue[:5]], "due_today": [brief(r) for r in due_today[:5]],
    }


def _expense(db: Session, user: models.User) -> dict[str, Any]:
    if not is_family_admin(user):
        return {"pending_review": 0}
    n = db.query(func.count(models.ExpenseAnalyserItem.id)).filter(
        models.ExpenseAnalyserItem.user_id == vault_id(user),
        models.ExpenseAnalyserItem.status.in_(("pending", "missed")),
    ).scalar() or 0
    return {"pending_review": int(n)}


def _attention(s: dict[str, Any]) -> list[dict[str, Any]]:
    """Single prioritized list of things to act on (high first)."""
    out: list[dict[str, Any]] = []
    h = s.get("health") or {}
    for v in h.get("overdue_vaccines", []):
        out.append({"severity": "high", "module": "health", "title": f"{v['name']} vaccine overdue",
                    "detail": f"{v['person']} · due {v['due']}", "target": "care"})
    for m in h.get("low_medicines", []):
        out.append({"severity": "high" if (m["remaining"] or 0) <= 2 else "medium", "module": "health",
                    "title": f"{m['name']} running low", "detail": f"{m['person']} · {m['remaining']} left", "target": "care"})
    for e in h.get("expiring", []):
        sev = "high" if e["days"] < 0 else "medium" if e["days"] <= 7 else "info"
        when = "expired" if e["days"] < 0 else "expires today" if e["days"] == 0 else f"expires in {e['days']} days"
        out.append({"severity": sev, "module": "health", "title": f"{e['title']} {when}",
                    "detail": f"{e['person']} · {e['date']}", "target": "cards" if e["kind"] == "card" else "documents"})
    m = s.get("money") or {}
    for b in m.get("over_budget", []):
        out.append({"severity": "high", "module": "finance", "title": f"{b['category']} over budget",
                    "detail": f"₹{b['spent']:,.0f} of ₹{b['amount']:,.0f} ({b['pct']}%)", "target": "budgets"})
    for b in m.get("near_budget", []):
        out.append({"severity": "medium", "module": "finance", "title": f"{b['category']} at {b['pct']}% of budget",
                    "detail": f"₹{b['amount'] - b['spent']:,.0f} left this month", "target": "budgets"})
    for p in m.get("upcoming_payments", []):
        out.append({"severity": "high" if p["overdue"] else "medium", "module": "finance",
                    "title": f"{p['name']} {'overdue' if p['overdue'] else 'due'}",
                    "detail": f"₹{p['amount']:,.0f} · {p['due']}", "target": "emi"})
    t = s.get("tasks") or {}
    for task in t.get("overdue", []):
        out.append({"severity": "medium", "module": "todo", "title": "Task overdue",
                    "detail": f"{task['description'][:80]} · was due {task['eta']}", "target": "todo"})
    e = s.get("expense") or {}
    if e.get("pending_review"):
        out.append({"severity": "info", "module": "expense", "title": f"{e['pending_review']} bank alerts to review",
                    "detail": "Match or post them in Expense Analyser", "target": "expense"})
    rank = {"high": 0, "medium": 1, "info": 2}
    out.sort(key=lambda a: rank.get(a["severity"], 3))
    return out


def build_summary(db: Session, user: models.User, *, tz_offset_min: int = 330) -> dict[str, Any]:
    now = local_now(tz_offset_min)
    today = now.date()
    keys = set(enabled_keys(db, user))
    s: dict[str, Any] = {
        "generated_at": datetime.utcnow().isoformat() + "Z",
        "local_date": today.isoformat(),
        "first_name": _first_name(user),
        "modules": sorted(keys),
    }
    if "health" in keys:
        s["health"] = _health(db, user, today, tz_offset_min)
    if "finance" in keys:
        s["money"] = _money(db, user, today)
    if "todo" in keys:
        s["tasks"] = _tasks(db, user, today)
    if "expense" in keys:
        s["expense"] = _expense(db, user)
    if "passwords" in keys:
        s["passwords"] = {"locked": is_locked(user, "passwords")}
    s["attention"] = _attention(s)
    s["unread_reports"] = db.query(func.count(models.Report.id)).filter(
        models.Report.user_id == user.id, models.Report.read_at.is_(None),
    ).scalar() or 0
    return s
