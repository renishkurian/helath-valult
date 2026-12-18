"""Reporting agent: runs inside the scheduler loop around the clock.

- Daily digest at each user's chosen local hour.
- Weekly review on their chosen weekday.
- Alerts (checked every 30 minutes) for conditions that need action now:
  overdue vaccines, low medicines, expiring cards/documents, budgets crossing
  80% / 100%, overdue payments and tasks. Each condition alerts once.

Every report is saved (the app shows history) and delivered by push, and
optionally Telegram and email. An AI-written opening paragraph is opt-in,
because it sends the summary to the vault's configured AI provider.
"""
from __future__ import annotations

import json
import logging
import time
from datetime import date, datetime, timedelta
from typing import Any, Optional

from sqlalchemy import func
from sqlalchemy.orm import Session

from app import models
from app.summary import build_summary, local_now

log = logging.getLogger("vault.reports")

ALERT_EVERY = timedelta(minutes=30)
KEEP_REPORTS_DAYS = 120
_AI_CLIENT = "reports_digest"


# ---------------- settings ----------------

def get_settings(db: Session, user: models.User) -> models.ReportSettings:
    row = db.get(models.ReportSettings, user.id)
    if row is None:
        row = models.ReportSettings(user_id=user.id)
        db.add(row)
        db.commit()
        db.refresh(row)
    return row


def _eligible_users(db: Session) -> list[models.User]:
    return db.query(models.User).filter(
        models.User.role.in_((models.UserRole.owner.value, models.UserRole.member.value)),
        models.User.family_status == "accepted",
    ).all()


# ---------------- text building ----------------

def _inr(v: float) -> str:
    return f"₹{v:,.0f}"


def _lines_for(summary: dict[str, Any]) -> list[str]:
    """Plain-text bullet sections for a digest."""
    out: list[str] = []
    att = summary.get("attention") or []
    if att:
        out.append("Needs attention")
        out += [f"• {a['title']} — {a['detail']}" for a in att[:10]]
        if len(att) > 10:
            out.append(f"• …and {len(att) - 10} more in the app")
    h = summary.get("health")
    if h and not h.get("locked"):
        today = h.get("reminders_today") or []
        if today:
            out.append("")
            out.append("Today's reminders")
            out += [f"• {r['title']}" + (f" ({r['person']})" if r.get("person") else "") for r in today[:8]]
    m = summary.get("money")
    if m:
        out.append("")
        out.append(f"Money this month ({m['month']})")
        out.append(f"• Spent {_inr(m['expense'])} · income {_inr(m['income'])} · net {_inr(m['net'])}")
        if m.get("prev_expense"):
            diff = m["expense"] - m["prev_expense"]
            out.append(f"• Last month you spent {_inr(m['prev_expense'])} in total"
                       + (f" ({_inr(abs(diff))} {'more' if diff > 0 else 'less'} so far)" if m["expense"] else ""))
        if m.get("budget_total"):
            left = m["budget_total"] - m["budget_spent"]
            out.append(f"• Budgets: {_inr(m['budget_spent'])} of {_inr(m['budget_total'])} used"
                       + (f", {_inr(left)} left" if left >= 0 else f", {_inr(-left)} over"))
    t = summary.get("tasks")
    if t and t.get("open"):
        out.append("")
        out.append(f"Tasks: {t['open']} open, {t['overdue_count']} overdue, {t['due_today_count']} due today")
    if not out:
        out.append("All clear: nothing needs your attention today.")
    return out


def _weekly_extra(db: Session, user: models.User, today: date) -> list[str]:
    """Week-over-week spending and tasks finished this week."""
    from app.deps import vault_id
    from app.routers import finance as fin

    uid = vault_id(user)
    out: list[str] = []
    try:
        this_start, prev_start = today - timedelta(days=6), today - timedelta(days=13)

        def spent(a: date, b: date) -> float:
            _, exp = fin._ie_totals(fin._txn_query(db, uid, viewer=user).filter(
                models.FinanceTransaction.txn_date >= a.isoformat(),
                models.FinanceTransaction.txn_date <= b.isoformat(),
            ))
            return fin._f(exp)

        now_w, prev_w = spent(this_start, today), spent(prev_start, this_start - timedelta(days=1))
        if now_w or prev_w:
            change = "" if not prev_w else f" ({(now_w - prev_w) * 100 / prev_w:+.0f}% vs last week)"
            out.append(f"• Spent {_inr(now_w)} in the last 7 days{change}")
    except Exception:  # noqa: BLE001 — finance optional
        log.debug("weekly spend failed", exc_info=True)
    done = db.query(func.count(models.TodoTask.id)).filter(
        models.TodoTask.user_id == uid, models.TodoTask.status == models.TodoStatus.done.value,
        models.TodoTask.updated_at >= datetime.utcnow() - timedelta(days=7),
    ).scalar() or 0
    if done:
        out.append(f"• Finished {done} task{'s' if done != 1 else ''} this week")
    return out


def _ai_intro(db: Session, user: models.User, summary: dict[str, Any], kind: str) -> Optional[str]:
    """Two or three friendly sentences from the vault's AI provider, or None."""
    from app import ai_usage
    from app.ai_chat import complete_chat
    from app.ai_providers import get_default_bundle

    bundle = get_default_bundle(db, user)
    if not bundle:
        return None
    slim = {k: summary.get(k) for k in ("attention", "money", "tasks") if summary.get(k)}
    prompt = json.dumps(slim, default=str)[:6000]
    system = (
        f"You write the opening of a {kind} family report for {summary.get('first_name')}. "
        "In 2-3 short, warm, plain sentences, say what matters most and one practical next step. "
        "Use ₹ for money. No greetings like 'Dear', no markdown, no lists, do not invent facts."
    )
    started = time.monotonic()
    try:
        result = complete_chat(
            kind=bundle["kind"], api_key=bundle.get("api_key"), model=bundle.get("model"),
            base_url=bundle.get("base_url"), system=system,
            messages=[{"role": "user", "content": prompt}], max_tokens=300, temperature=0.3,
        )
        text = (result.get("content") or "").strip()
        ai_usage.record(
            db, user, client=_AI_CLIENT, provider_name=bundle.get("name"), provider_kind=bundle.get("kind"),
            model=result.get("model") or bundle.get("model"), prompt_tokens=result.get("prompt_tokens"),
            completion_tokens=result.get("completion_tokens"), total_tokens=result.get("total_tokens"),
            latency_ms=int((time.monotonic() - started) * 1000), ok=True,
            request_text=prompt[:500], response_text=text[:500],
        )
        return text or None
    except Exception as exc:  # noqa: BLE001
        ai_usage.record(
            db, user, client=_AI_CLIENT, provider_name=bundle.get("name"), provider_kind=bundle.get("kind"),
            model=bundle.get("model"), latency_ms=int((time.monotonic() - started) * 1000),
            ok=False, error=str(exc)[:200],
        )
        return None


# ---------------- generate + deliver ----------------

def _save(db: Session, user: models.User, kind: str, title: str, body: str, data: Any) -> models.Report:
    row = models.Report(user_id=user.id, kind=kind, title=title, body=body,
                        data_json=json.dumps(data, default=str)[:200_000])
    db.add(row)
    db.commit()
    db.refresh(row)
    return row


def deliver(db: Session, user: models.User, report: models.Report, settings: models.ReportSettings) -> dict[str, int]:
    """Send a report on the channels the user turned on. Never raises."""
    sent = {"push": 0, "telegram": 0, "email": 0}
    first_line = next((ln.lstrip("• ").strip() for ln in report.body.splitlines() if ln.strip()), "")
    if settings.push:
        try:
            from app.push import send_fcm
            from app.server_settings import fcm_service_account
            account = fcm_service_account(db)
            if account:
                for tok in db.query(models.DeviceToken).filter(models.DeviceToken.user_id == user.id).all():
                    if send_fcm(tok.token, report.title, first_line[:180],
                                data={"type": "report", "id": report.id, "kind": report.kind}, account=account):
                        sent["push"] += 1
        except Exception:  # noqa: BLE001
            log.exception("report push failed")
    if settings.telegram:
        try:
            from app.telegram_notify import list_recipients, send_telegram_message, telegram_bot_token
            token = telegram_bot_token(db)
            if token:
                import html
                text = f"<b>{html.escape(report.title)}</b>\n\n{html.escape(report.body)}"[:4000]
                for rec in list_recipients(db, user, enabled_only=True):
                    if send_telegram_message(token, rec.chat_id, text):
                        sent["telegram"] += 1
        except Exception:  # noqa: BLE001
            log.exception("report telegram failed")
    if settings.email and user.email:
        try:
            from app.mailer import send_email
            if send_email(user.email, report.title, report.body + "\n\n— Vault Hub reporting agent", db=db):
                sent["email"] += 1
        except Exception:  # noqa: BLE001
            log.exception("report email failed")
    return sent


def make_digest(db: Session, user: models.User, kind: str = "daily", *, settings: models.ReportSettings | None = None) -> models.Report:
    settings = settings or get_settings(db, user)
    summary = build_summary(db, user, tz_offset_min=settings.tz_offset_min)
    today = local_now(settings.tz_offset_min).date()
    lines = _lines_for(summary)
    if kind == "weekly":
        extra = _weekly_extra(db, user, today)
        if extra:
            lines = ["This week"] + extra + [""] + lines
        title = f"Weekly review · {today.strftime('%d %b')}"
    else:
        n = len(summary.get("attention") or [])
        title = f"Good morning, {summary['first_name']}" + (f" · {n} thing{'s' if n != 1 else ''} to check" if n else " · all clear")
    intro = _ai_intro(db, user, summary, kind) if settings.ai_summary else None
    body = ((intro + "\n\n") if intro else "") + "\n".join(lines).strip()
    return _save(db, user, kind, title, body, summary)


def _alert_candidates(summary: dict[str, Any]) -> list[tuple[str, str]]:
    """(dedupe key, line) for conditions worth an immediate alert."""
    out: list[tuple[str, str]] = []
    h = summary.get("health") or {}
    for v in h.get("overdue_vaccines", []):
        out.append((f"vax:{v['id']}:{v['due']}", f"{v['name']} vaccine overdue for {v['person']} (due {v['due']})"))
    for m in h.get("low_medicines", []):
        out.append((f"med:{m['id']}:low", f"{m['name']} for {m['person']} is running low ({m['remaining']} left)"))
    for e in h.get("expiring", []):
        if e["days"] <= 14:
            when = "has expired" if e["days"] < 0 else f"expires {e['date']}"
            out.append((f"exp:{e['kind']}:{e['id']}:{e['date']}", f"{e['title']} for {e['person']} {when}"))
    m = summary.get("money") or {}
    ym = m.get("month", "")
    for b in m.get("over_budget", []):
        out.append((f"budget:{b['id']}:{ym}:100", f"{b['category']} is over budget: {_inr(b['spent'])} of {_inr(b['amount'])}"))
    for b in m.get("near_budget", []):
        out.append((f"budget:{b['id']}:{ym}:80", f"{b['category']} has used {b['pct']}% of its budget"))
    for p in m.get("upcoming_payments", []):
        if p["overdue"]:
            out.append((f"emi:{p['id']}:{p['due']}", f"{p['name']} payment of {_inr(p['amount'])} is overdue (due {p['due']})"))
    for t in (summary.get("tasks") or {}).get("overdue", []):
        out.append((f"todo:{t['id']}:{t['eta']}", f"Task overdue: {t['description'][:80]}"))
    return out


def check_alerts(db: Session, user: models.User, settings: models.ReportSettings) -> Optional[models.Report]:
    summary = build_summary(db, user, tz_offset_min=settings.tz_offset_min)
    cands = _alert_candidates(summary)
    if not cands:
        return None
    seen = {k for (k,) in db.query(models.ReportAlertSeen.key).filter(
        models.ReportAlertSeen.user_id == user.id,
        models.ReportAlertSeen.key.in_([k for k, _ in cands]),
    ).all()}
    fresh = [(k, line) for k, line in cands if k not in seen]
    if not fresh:
        return None
    for k, _ in fresh:
        db.add(models.ReportAlertSeen(user_id=user.id, key=k))
    title = fresh[0][1] if len(fresh) == 1 else f"{len(fresh)} things need your attention"
    body = "\n".join(f"• {line}" for _, line in fresh)
    return _save(db, user, "alert", title[:250], body, {"alerts": [k for k, _ in fresh]})


def run_for_user(db: Session, user: models.User, now_utc: datetime) -> list[models.Report]:
    """One agent tick for one user. Returns the reports produced."""
    settings = get_settings(db, user)
    if not settings.enabled:
        return []
    produced: list[models.Report] = []
    local = now_utc + timedelta(minutes=settings.tz_offset_min)
    today = local.date().isoformat()
    if local.hour >= settings.daily_hour:
        if settings.weekly and local.weekday() == settings.weekly_day and settings.last_weekly_on != today:
            settings.last_weekly_on = today
            settings.last_daily_on = today  # weekly review replaces that day's digest
            db.commit()
            produced.append(make_digest(db, user, "weekly", settings=settings))
        elif settings.daily and settings.last_daily_on != today:
            settings.last_daily_on = today
            db.commit()
            produced.append(make_digest(db, user, "daily", settings=settings))
    if settings.alerts and (settings.last_alert_check_at is None or now_utc - settings.last_alert_check_at >= ALERT_EVERY):
        settings.last_alert_check_at = now_utc
        db.commit()
        alert = check_alerts(db, user, settings)
        if alert:
            produced.append(alert)
    for r in produced:
        deliver(db, user, r, settings)
    return produced


def run_due_reports() -> dict[str, int]:
    """Scheduler entry point (called every minute)."""
    from app.database import SessionLocal

    db = SessionLocal()
    made = 0
    try:
        now = datetime.utcnow()
        for user in _eligible_users(db):
            try:
                made += len(run_for_user(db, user, now))
            except Exception:  # noqa: BLE001 — one user's failure must not stop the agent
                db.rollback()
                log.exception("report run failed for %s", user.id)
        # Housekeeping, at most once per run: drop old reports and alert keys.
        cutoff = now - timedelta(days=KEEP_REPORTS_DAYS)
        db.query(models.Report).filter(models.Report.created_at < cutoff).delete(synchronize_session=False)
        db.query(models.ReportAlertSeen).filter(models.ReportAlertSeen.created_at < cutoff).delete(synchronize_session=False)
        db.commit()
    except Exception:  # noqa: BLE001
        db.rollback()
        log.exception("report agent tick failed")
    finally:
        db.close()
    return {"reports": made}
