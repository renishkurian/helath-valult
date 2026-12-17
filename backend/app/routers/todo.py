from datetime import date, datetime
from fastapi import APIRouter, Depends, HTTPException
from sqlalchemy.orm import Session

from app.database import get_db
from app import models, schemas
from app.deps import get_current_user, require_enabled_module, vault_id

router = APIRouter(
    prefix="/todo",
    tags=["todo"],
    dependencies=[Depends(require_enabled_module("todo"))],
)


_VALID_STATUS = {s.value for s in models.TodoStatus}


def _clean_eta(raw: str | None) -> str:
    """final_eta is mandatory and must be an ISO date (YYYY-MM-DD)."""
    value = (raw or "").strip()
    if not value:
        raise HTTPException(status_code=400, detail="final_eta is required")
    try:
        return date.fromisoformat(value[:10]).isoformat()
    except ValueError:
        raise HTTPException(status_code=400, detail="final_eta must be a date like 2026-12-31")


def _get_owned(db: Session, task_id: str, user: models.User) -> models.TodoTask:
    task = db.query(models.TodoTask).filter(
        models.TodoTask.id == task_id,
        models.TodoTask.user_id == vault_id(user),
        models.TodoTask.deleted_at.is_(None),
    ).first()
    if not task:
        raise HTTPException(status_code=404, detail="Task not found")
    return task


@router.get("", response_model=list[schemas.TodoTaskOut])
def list_tasks(
    status: str | None = None,
    ready_for_qa: bool | None = None,
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    q = db.query(models.TodoTask).filter(
        models.TodoTask.user_id == vault_id(current_user),
        models.TodoTask.deleted_at.is_(None),
    )
    if status:
        if status not in _VALID_STATUS:
            raise HTTPException(status_code=400, detail=f"status must be one of {sorted(_VALID_STATUS)}")
        q = q.filter(models.TodoTask.status == status)
    if ready_for_qa is not None:
        q = q.filter(models.TodoTask.ready_for_qa == ready_for_qa)
    return q.order_by(models.TodoTask.final_eta.asc(), models.TodoTask.created_at.desc()).all()


@router.post("", response_model=schemas.TodoTaskOut, status_code=201)
def create_task(
    body: schemas.TodoTaskCreate,
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    description = body.description.strip()
    if not description:
        raise HTTPException(status_code=400, detail="description is required")
    task = models.TodoTask(
        user_id=vault_id(current_user),
        description=description,
        final_eta=_clean_eta(body.final_eta),
        ready_for_qa=body.ready_for_qa,
        status=(models.TodoStatus.ready_for_qa if body.ready_for_qa else models.TodoStatus.pending).value,
        notes=body.notes,
    )
    db.add(task)
    db.commit()
    db.refresh(task)
    return task


@router.get("/{task_id}", response_model=schemas.TodoTaskOut)
def get_task(
    task_id: str,
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    task = _get_owned(db, task_id, current_user)
    return task


@router.patch("/{task_id}", response_model=schemas.TodoTaskOut)
def update_task(
    task_id: str,
    body: schemas.TodoTaskUpdate,
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    task = _get_owned(db, task_id, current_user)

    if body.description is not None:
        if not body.description.strip():
            raise HTTPException(status_code=400, detail="description cannot be empty")
        task.description = body.description.strip()
    if body.final_eta is not None:
        task.final_eta = _clean_eta(body.final_eta)
    if body.status is not None and body.status not in _VALID_STATUS:
        raise HTTPException(status_code=400, detail=f"status must be one of {sorted(_VALID_STATUS)}")
    # Keep the QA flag and the status in step: "ready_for_qa" is both a status
    # and a flag (the flag survives into "done" so finished work stays QA-tagged).
    if body.ready_for_qa is not None:
        task.ready_for_qa = body.ready_for_qa
        if task.status != models.TodoStatus.done.value and body.status is None:
            task.status = (
                models.TodoStatus.ready_for_qa if body.ready_for_qa else models.TodoStatus.pending
            ).value
    if body.status is not None:
        task.status = body.status
        if body.status == models.TodoStatus.ready_for_qa.value:
            task.ready_for_qa = True
    if body.notes is not None:
        task.notes = body.notes
    task.updated_at = datetime.utcnow()
    db.commit()
    db.refresh(task)
    return task


@router.delete("/{task_id}", status_code=204)
def delete_task(
    task_id: str,
    db: Session = Depends(get_db),
    current_user: models.User = Depends(get_current_user),
):
    task = _get_owned(db, task_id, current_user)
    task.deleted_at = datetime.utcnow()
    db.commit()
