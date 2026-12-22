"""Capa de persistencia SQLite (modo WAL, hilo seguro, con migraciones compatibles) para Nexus IA Bridge."""

from __future__ import annotations

import asyncio
import json
import sqlite3
import threading
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from .security import redact_sensitive


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z")


SCHEMA_SQL = """
PRAGMA journal_mode = WAL;
PRAGMA foreign_keys = ON;
PRAGMA busy_timeout = 5000;

CREATE TABLE IF NOT EXISTS schema_migrations (
    id TEXT PRIMARY KEY,
    applied_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS project_metadata (
    project_id TEXT PRIMARY KEY,
    alias TEXT NOT NULL DEFAULT '',
    favorite INTEGER NOT NULL DEFAULT 0,
    last_accessed_at TEXT,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS conversations (
    id TEXT PRIMARY KEY,
    provider TEXT NOT NULL,
    backend_session_id TEXT NOT NULL,
    project_id TEXT NOT NULL,
    project_path TEXT NOT NULL,
    title TEXT NOT NULL,
    model TEXT,
    mode TEXT NOT NULL,
    reasoning_effort TEXT,
    status TEXT NOT NULL DEFAULT 'active',
    favorite INTEGER NOT NULL DEFAULT 0,
    archived INTEGER NOT NULL DEFAULT 0,
    source_origin TEXT NOT NULL DEFAULT 'nexus_ia',
    parent_conversation_id TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS jobs (
    id TEXT PRIMARY KEY,
    conversation_id TEXT NOT NULL,
    project_id TEXT NOT NULL,
    client_request_id TEXT,
    instruction_text TEXT NOT NULL,
    input_source TEXT NOT NULL DEFAULT 'text',
    status TEXT NOT NULL,
    response_text TEXT NOT NULL DEFAULT '',
    error_message TEXT,
    stop_reason TEXT,
    model TEXT,
    mode TEXT,
    reasoning_effort TEXT,
    tools_used_json TEXT NOT NULL DEFAULT '[]',
    last_event_summary TEXT NOT NULL DEFAULT '',
    queue_position INTEGER,
    recovery_required INTEGER NOT NULL DEFAULT 0,
    usage_json TEXT,
    created_at TEXT NOT NULL,
    started_at TEXT,
    finished_at TEXT,
    FOREIGN KEY (conversation_id) REFERENCES conversations(id) ON DELETE CASCADE
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_jobs_idempotency
    ON jobs (conversation_id, client_request_id)
    WHERE client_request_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_jobs_conversation ON jobs (conversation_id, created_at);
CREATE INDEX IF NOT EXISTS idx_jobs_status ON jobs (status);

CREATE TABLE IF NOT EXISTS messages (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    conversation_id TEXT NOT NULL,
    job_id TEXT,
    role TEXT NOT NULL,
    content TEXT NOT NULL,
    input_source TEXT NOT NULL DEFAULT 'text',
    created_at TEXT NOT NULL,
    FOREIGN KEY (conversation_id) REFERENCES conversations(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_messages_conversation ON messages (conversation_id, id);

CREATE TABLE IF NOT EXISTS events (
    seq INTEGER PRIMARY KEY AUTOINCREMENT,
    event_type TEXT NOT NULL,
    conversation_id TEXT,
    job_id TEXT,
    payload_json TEXT NOT NULL,
    compact_summary TEXT NOT NULL DEFAULT '',
    requires_action INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_events_conv ON events (conversation_id, seq);

CREATE TABLE IF NOT EXISTS approval_requests (
    id TEXT PRIMARY KEY,
    job_id TEXT NOT NULL,
    conversation_id TEXT NOT NULL,
    tool_name TEXT NOT NULL,
    tool_kind TEXT NOT NULL,
    title TEXT NOT NULL,
    compact_summary TEXT NOT NULL,
    args_json TEXT NOT NULL,
    status TEXT NOT NULL,
    decision TEXT,
    decision_reason TEXT,
    expires_at TEXT NOT NULL,
    created_at TEXT NOT NULL,
    resolved_at TEXT,
    FOREIGN KEY (job_id) REFERENCES jobs(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_approvals_status ON approval_requests (status, created_at);

CREATE TABLE IF NOT EXISTS audit_log (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    event_type TEXT NOT NULL,
    actor TEXT NOT NULL,
    resource_type TEXT,
    resource_id TEXT,
    outcome TEXT NOT NULL,
    details_json TEXT NOT NULL,
    created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_audit_created ON audit_log (id DESC);

CREATE TABLE IF NOT EXISTS bridge_settings (
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS authorized_devices (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    token_hash TEXT UNIQUE NOT NULL,
    transport TEXT NOT NULL DEFAULT 'dual',
    created_at TEXT NOT NULL,
    last_seen_at TEXT,
    revoked_at TEXT
);

CREATE TABLE IF NOT EXISTS provisioning_codes (
    code_hash TEXT PRIMARY KEY,
    device_name TEXT NOT NULL,
    allowed_transport TEXT NOT NULL DEFAULT 'dual',
    expires_at TEXT NOT NULL,
    used_at TEXT,
    created_at TEXT NOT NULL
);
"""


def _ensure_column(conn: sqlite3.Connection, table: str, col: str, ddl: str) -> None:
    cols = {r["name"] for r in conn.execute(f"PRAGMA table_info({table})").fetchall()}
    if col not in cols:
        conn.execute(f"ALTER TABLE {table} ADD COLUMN {col} {ddl}")


class BridgeDatabase:
    """Almacenamiento SQLite asíncrono (vía asyncio.to_thread + lock) sin dependencias externas."""

    def __init__(self, db_path: Path):
        self.db_path = db_path
        self._lock = threading.Lock()
        self._conn: sqlite3.Connection | None = None

    def _apply_migrations_sync(self, conn: sqlite3.Connection) -> None:
        """Aplica migraciones idempotentes preservando íntegramente los datos de fases anteriores."""
        applied = {r["id"] for r in conn.execute("SELECT id FROM schema_migrations").fetchall()}
        now = utc_now_iso()

        if "phase7_conversations_v1" not in applied:
            _ensure_column(conn, "conversations", "reasoning_effort", "TEXT")
            _ensure_column(conn, "conversations", "favorite", "INTEGER NOT NULL DEFAULT 0")
            _ensure_column(conn, "conversations", "archived", "INTEGER NOT NULL DEFAULT 0")
            _ensure_column(conn, "conversations", "source_origin", "TEXT NOT NULL DEFAULT 'nexus_ia'")
            _ensure_column(conn, "conversations", "parent_conversation_id", "TEXT")
            conn.execute(
                "INSERT OR IGNORE INTO schema_migrations (id, applied_at) VALUES (?, ?)",
                ("phase7_conversations_v1", now),
            )

        if "phase7_jobs_v1" not in applied:
            _ensure_column(conn, "jobs", "model", "TEXT")
            _ensure_column(conn, "jobs", "mode", "TEXT")
            _ensure_column(conn, "jobs", "reasoning_effort", "TEXT")
            _ensure_column(conn, "jobs", "tools_used_json", "TEXT NOT NULL DEFAULT '[]'")
            _ensure_column(conn, "jobs", "last_event_summary", "TEXT NOT NULL DEFAULT ''")
            _ensure_column(conn, "jobs", "queue_position", "INTEGER")
            _ensure_column(conn, "jobs", "recovery_required", "INTEGER NOT NULL DEFAULT 0")
            conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_jobs_queue ON jobs (status, queue_position, created_at)"
            )
            conn.execute(
                "INSERT OR IGNORE INTO schema_migrations (id, applied_at) VALUES (?, ?)",
                ("phase7_jobs_v1", now),
            )

        if "phase7_project_metadata_v1" not in applied:
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS project_metadata (
                    project_id TEXT PRIMARY KEY,
                    alias TEXT NOT NULL DEFAULT '',
                    favorite INTEGER NOT NULL DEFAULT 0,
                    last_accessed_at TEXT,
                    updated_at TEXT NOT NULL
                )
                """
            )
            conn.execute(
                "INSERT OR IGNORE INTO schema_migrations (id, applied_at) VALUES (?, ?)",
                ("phase7_project_metadata_v1", now),
            )
        conn.commit()

    def _connect_sync(self) -> sqlite3.Connection:
        if self._conn is None:
            self.db_path.parent.mkdir(parents=True, exist_ok=True)
            conn = sqlite3.connect(str(self.db_path), check_same_thread=False)
            conn.row_factory = sqlite3.Row
            conn.executescript(SCHEMA_SQL)
            self._apply_migrations_sync(conn)
            self._conn = conn
        return self._conn

    async def initialize(self) -> None:
        await asyncio.to_thread(self._init_sync)

    def _init_sync(self) -> None:
        with self._lock:
            self._connect_sync()

    async def close(self) -> None:
        await asyncio.to_thread(self._close_sync)

    def _close_sync(self) -> None:
        with self._lock:
            if self._conn is not None:
                self._conn.close()
                self._conn = None

    def _run_sync(self, fn: Any, *args: Any, **kwargs: Any) -> Any:
        with self._lock:
            conn = self._connect_sync()
            return fn(conn, *args, **kwargs)

    async def mark_orphaned_records_on_startup(self) -> int:
        """Marca trabajos huérfanos tras reinicio SIN repetirlos automáticamente por seguridad."""

        def _op(conn: sqlite3.Connection) -> int:
            now = utc_now_iso()
            # Trabajos que ya estaban en ejecución o esperando aprobación -> inciertos, nunca re-ejecutar
            cur1 = conn.execute(
                """
                UPDATE jobs
                SET status = 'interrupted',
                    recovery_required = 1,
                    error_message = COALESCE(
                        error_message,
                        'Servidor reiniciado mientras el trabajo estaba en curso. No se repite automáticamente; revisa su estado.'
                    ),
                    finished_at = COALESCE(finished_at, ?)
                WHERE status IN ('running', 'waiting_approval', 'cancelling')
                """,
                (now,),
            )
            # Trabajos pendientes en cola que nunca empezaron -> pausados solicitando intervención manual
            cur_q = conn.execute(
                """
                UPDATE jobs
                SET status = 'paused_after_restart',
                    recovery_required = 1,
                    error_message = COALESCE(
                        error_message,
                        'Trabajo pendiente pausado tras reinicio del servidor. Confirma si deseas reanudarlo o cancelarlo.'
                    )
                WHERE status = 'queued'
                """
            )
            cur2 = conn.execute(
                """
                UPDATE approval_requests
                SET status = 'expired_denied',
                    decision = 'reject',
                    decision_reason = 'Denegación segura tras reinicio del servidor',
                    resolved_at = ?
                WHERE status = 'pending'
                """,
                (now,),
            )
            conn.commit()
            return (cur1.rowcount or 0) + (cur_q.rowcount or 0) + (cur2.rowcount or 0)

        return await asyncio.to_thread(self._run_sync, _op)


    # --- Metadatos y estadísticas de proyectos ---

    async def get_all_project_metadata(self) -> dict[str, dict[str, Any]]:
        def _op(conn: sqlite3.Connection) -> dict[str, dict[str, Any]]:
            rows = conn.execute("SELECT * FROM project_metadata").fetchall()
            out: dict[str, dict[str, Any]] = {}
            for r in rows:
                out[r["project_id"]] = {
                    "alias": r["alias"] or "",
                    "favorite": bool(r["favorite"]),
                    "last_accessed_at": r["last_accessed_at"],
                    "updated_at": r["updated_at"],
                }
            return out

        return await asyncio.to_thread(self._run_sync, _op)


    async def upsert_project_metadata(
        self,
        project_id: str,
        *,
        alias: str | None = None,
        favorite: bool | None = None,
        mark_accessed: bool = False,
    ) -> dict[str, Any]:
        def _op(conn: sqlite3.Connection) -> dict[str, Any]:
            now = utc_now_iso()
            existing = conn.execute(
                "SELECT * FROM project_metadata WHERE project_id = ?", (project_id,)
            ).fetchone()
            cur_alias = existing["alias"] if existing else ""
            cur_fav = int(existing["favorite"]) if existing else 0
            cur_acc = existing["last_accessed_at"] if existing else None

            new_alias = alias.strip() if alias is not None else cur_alias
            new_fav = (1 if favorite else 0) if favorite is not None else cur_fav
            new_acc = now if mark_accessed else cur_acc

            conn.execute(
                """
                INSERT INTO project_metadata (project_id, alias, favorite, last_accessed_at, updated_at)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(project_id) DO UPDATE SET
                    alias = excluded.alias,
                    favorite = excluded.favorite,
                    last_accessed_at = excluded.last_accessed_at,
                    updated_at = excluded.updated_at
                """,
                (project_id, new_alias, new_fav, new_acc, now),
            )
            conn.commit()
            return {
                "project_id": project_id,
                "alias": new_alias,
                "favorite": bool(new_fav),
                "last_accessed_at": new_acc,
                "updated_at": now,
            }

        return await asyncio.to_thread(self._run_sync, _op)


    async def get_project_stats(self) -> dict[str, dict[str, Any]]:
        def _op(conn: sqlite3.Connection) -> dict[str, dict[str, Any]]:
            stats: dict[str, dict[str, Any]] = {}

            def _ensure(pid: str) -> dict[str, Any]:
                if pid not in stats:
                    stats[pid] = {
                        "conversations_count": 0,
                        "active_jobs_count": 0,
                        "queued_jobs_count": 0,
                        "pending_approvals_count": 0,
                        "last_activity_at": None,
                    }
                return stats[pid]

            for r in conn.execute(
                """
                SELECT project_id, COUNT(*) AS cnt, MAX(updated_at) AS last_ts
                FROM conversations
                WHERE archived = 0
                GROUP BY project_id
                """
            ).fetchall():
                s = _ensure(r["project_id"])
                s["conversations_count"] = int(r["cnt"])
                s["last_activity_at"] = r["last_ts"]

            for r in conn.execute(
                """
                SELECT project_id,
                       SUM(CASE WHEN status IN ('running', 'waiting_approval', 'cancelling') THEN 1 ELSE 0 END) AS active_cnt,
                       SUM(CASE WHEN status = 'queued' THEN 1 ELSE 0 END) AS queued_cnt,
                       MAX(COALESCE(finished_at, started_at, created_at)) AS last_job_ts
                FROM jobs
                GROUP BY project_id
                """
            ).fetchall():
                s = _ensure(r["project_id"])
                s["active_jobs_count"] = int(r["active_cnt"] or 0)
                s["queued_jobs_count"] = int(r["queued_cnt"] or 0)
                jts = r["last_job_ts"]
                if jts and (s["last_activity_at"] is None or jts > s["last_activity_at"]):
                    s["last_activity_at"] = jts

            for r in conn.execute(
                """
                SELECT c.project_id, COUNT(*) AS cnt
                FROM approval_requests a
                JOIN conversations c ON c.id = a.conversation_id
                WHERE a.status = 'pending'
                GROUP BY c.project_id
                """
            ).fetchall():
                s = _ensure(r["project_id"])
                s["pending_approvals_count"] = int(r["cnt"])

            return stats

        return await asyncio.to_thread(self._run_sync, _op)


    # --- Conversaciones ---

    @staticmethod
    def _row_to_conversation(row: sqlite3.Row) -> dict[str, Any]:
        d = dict(row)
        d["favorite"] = bool(d.get("favorite", 0))
        d["archived"] = bool(d.get("archived", 0))
        d["source_origin"] = d.get("source_origin") or "nexus_ia"
        return d

    async def create_conversation(
        self,
        conv_id: str,
        provider: str,
        backend_session_id: str,
        project_id: str,
        project_path: str,
        title: str,
        model: str | None,
        mode: str,
        *,
        reasoning_effort: str | None = None,
        source_origin: str = "nexus_ia",
        parent_conversation_id: str | None = None,
    ) -> dict[str, Any]:
        def _op(conn: sqlite3.Connection) -> dict[str, Any]:
            now = utc_now_iso()
            conn.execute(
                """
                INSERT INTO conversations
                (id, provider, backend_session_id, project_id, project_path, title, model, mode,
                 reasoning_effort, status, favorite, archived, source_origin, parent_conversation_id,
                 created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'active', 0, 0, ?, ?, ?, ?)
                """,
                (
                    conv_id,
                    provider,
                    backend_session_id,
                    project_id,
                    project_path,
                    title,
                    model,
                    mode,
                    reasoning_effort,
                    source_origin,
                    parent_conversation_id,
                    now,
                    now,
                ),
            )
            conn.commit()
            row = conn.execute("SELECT * FROM conversations WHERE id = ?", (conv_id,)).fetchone()
            return self._row_to_conversation(row)

        return await asyncio.to_thread(self._run_sync, _op)


    async def get_conversation(self, conv_id: str) -> dict[str, Any] | None:
        def _op(conn: sqlite3.Connection) -> dict[str, Any] | None:
            row = conn.execute("SELECT * FROM conversations WHERE id = ?", (conv_id,)).fetchone()
            return self._row_to_conversation(row) if row else None

        return await asyncio.to_thread(self._run_sync, _op)


    async def find_conversation_by_backend_session(self, backend_session_id: str) -> dict[str, Any] | None:
        def _op(conn: sqlite3.Connection) -> dict[str, Any] | None:
            row = conn.execute(
                "SELECT * FROM conversations WHERE backend_session_id = ? LIMIT 1",
                (backend_session_id,),
            ).fetchone()
            return self._row_to_conversation(row) if row else None

        return await asyncio.to_thread(self._run_sync, _op)


    async def list_conversations(
        self,
        project_id: str | None = None,
        *,
        include_archived: bool = False,
        favorite_only: bool = False,
        query: str | None = None,
        search_messages: bool = False,
        limit: int = 50,
    ) -> list[dict[str, Any]]:
        def _op(conn: sqlite3.Connection) -> list[dict[str, Any]]:
            clauses: list[str] = []
            params: list[Any] = []
            if project_id:
                clauses.append("c.project_id = ?")
                params.append(project_id)
            if not include_archived:
                clauses.append("c.archived = 0")
            if favorite_only:
                clauses.append("c.favorite = 1")
            if query and query.strip():
                pattern = f"%{query.strip()}%"
                if search_messages:
                    clauses.append(
                        "(c.title LIKE ? OR EXISTS (SELECT 1 FROM messages m WHERE m.conversation_id = c.id AND m.content LIKE ?))"
                    )
                    params.extend([pattern, pattern])
                else:
                    clauses.append("c.title LIKE ?")
                    params.append(pattern)

            where = f"WHERE {' AND '.join(clauses)}" if clauses else ""
            params.append(limit)
            rows = conn.execute(
                f"SELECT c.* FROM conversations c {where} ORDER BY c.favorite DESC, c.updated_at DESC LIMIT ?",
                params,
            ).fetchall()
            return [self._row_to_conversation(r) for r in rows]

        return await asyncio.to_thread(self._run_sync, _op)


    async def update_conversation_metadata(
        self,
        conv_id: str,
        *,
        title: str | None = None,
        backend_session_id: str | None = None,
        model: str | None = None,
        mode: str | None = None,
        reasoning_effort: str | None = None,
        favorite: bool | None = None,
        archived: bool | None = None,
    ) -> dict[str, Any] | None:
        def _op(conn: sqlite3.Connection) -> dict[str, Any] | None:
            fields: list[str] = ["updated_at = ?"]
            values: list[Any] = [utc_now_iso()]
            if title is not None:
                fields.append("title = ?")
                values.append(title.strip())
            if backend_session_id is not None:
                fields.append("backend_session_id = ?")
                values.append(backend_session_id)
            if model is not None:
                fields.append("model = ?")
                values.append(model)
            if mode is not None:
                fields.append("mode = ?")
                values.append(mode)
            if reasoning_effort is not None:
                fields.append("reasoning_effort = ?")
                values.append(reasoning_effort)
            if favorite is not None:
                fields.append("favorite = ?")
                values.append(1 if favorite else 0)
            if archived is not None:
                fields.append("archived = ?")
                values.append(1 if archived else 0)
                fields.append("status = ?")
                values.append("archived" if archived else "active")
            values.append(conv_id)
            conn.execute(f"UPDATE conversations SET {', '.join(fields)} WHERE id = ?", values)
            conn.commit()
            row = conn.execute("SELECT * FROM conversations WHERE id = ?", (conv_id,)).fetchone()
            return self._row_to_conversation(row) if row else None

        return await asyncio.to_thread(self._run_sync, _op)


    async def delete_conversation(self, conv_id: str) -> bool:
        def _op(conn: sqlite3.Connection) -> bool:
            cur = conn.execute("DELETE FROM conversations WHERE id = ?", (conv_id,))
            conn.commit()
            return (cur.rowcount or 0) > 0

        return await asyncio.to_thread(self._run_sync, _op)


    # --- Trabajos (Jobs), Cola Persistente e Idempotencia ---

    @staticmethod
    def _row_to_job(row: sqlite3.Row) -> dict[str, Any]:
        d = dict(row)
        usage_raw = d.pop("usage_json", None)
        d["usage"] = json.loads(usage_raw) if usage_raw else None
        tools_raw = d.pop("tools_used_json", "[]")
        try:
            d["tools_used"] = json.loads(tools_raw) if tools_raw else []
        except Exception:
            d["tools_used"] = []
        d["recovery_required"] = bool(d.get("recovery_required", 0))
        d["last_event_summary"] = d.get("last_event_summary") or ""
        return d

    async def find_job_by_client_request(
        self, conversation_id: str, client_request_id: str
    ) -> dict[str, Any] | None:
        def _op(conn: sqlite3.Connection) -> dict[str, Any] | None:
            row = conn.execute(
                "SELECT * FROM jobs WHERE conversation_id = ? AND client_request_id = ?",
                (conversation_id, client_request_id),
            ).fetchone()
            return self._row_to_job(row) if row else None

        return await asyncio.to_thread(self._run_sync, _op)


    async def create_job(
        self,
        job_id: str,
        conversation_id: str,
        project_id: str,
        instruction_text: str,
        input_source: str,
        client_request_id: str | None,
        *,
        model: str | None = None,
        mode: str | None = None,
        reasoning_effort: str | None = None,
        queue_position: int | None = None,
    ) -> tuple[dict[str, Any], bool]:
        """Crea un trabajo respetando la unicidad (conversation_id, client_request_id)."""

        def _op(conn: sqlite3.Connection) -> tuple[dict[str, Any], bool]:
            now = utc_now_iso()
            pos = queue_position
            if pos is None:
                row_max = conn.execute(
                    "SELECT COALESCE(MAX(queue_position), 0) AS m FROM jobs WHERE status = 'queued'"
                ).fetchone()
                pos = int(row_max["m"]) + 1 if row_max else 1
            try:
                conn.execute(
                    """
                    INSERT INTO jobs
                    (id, conversation_id, project_id, client_request_id, instruction_text, input_source,
                     status, response_text, model, mode, reasoning_effort, tools_used_json,
                     last_event_summary, queue_position, recovery_required, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, 'queued', '', ?, ?, ?, '[]', 'En cola', ?, 0, ?)
                    """,
                    (
                        job_id,
                        conversation_id,
                        project_id,
                        client_request_id,
                        instruction_text,
                        input_source,
                        model,
                        mode,
                        reasoning_effort,
                        pos,
                        now,
                    ),
                )
                conn.execute("UPDATE conversations SET updated_at = ? WHERE id = ?", (now, conversation_id))
                conn.commit()
                row = conn.execute("SELECT * FROM jobs WHERE id = ?", (job_id,)).fetchone()
                return self._row_to_job(row), False
            except sqlite3.IntegrityError:
                if client_request_id:
                    existing = conn.execute(
                        "SELECT * FROM jobs WHERE conversation_id = ? AND client_request_id = ?",
                        (conversation_id, client_request_id),
                    ).fetchone()
                    if existing:
                        return self._row_to_job(existing), True
                raise

        return await asyncio.to_thread(self._run_sync, _op)


    async def update_job(
        self,
        job_id: str,
        *,
        status: str | None = None,
        response_text: str | None = None,
        error_message: str | None = None,
        stop_reason: str | None = None,
        usage: dict[str, Any] | None = None,
        last_event_summary: str | None = None,
        add_tool: str | None = None,
        clear_queue_position: bool = False,
        recovery_required: bool | None = None,
        started: bool = False,
        finished: bool = False,
    ) -> dict[str, Any] | None:
        def _op(conn: sqlite3.Connection) -> dict[str, Any] | None:
            now = utc_now_iso()
            fields: list[str] = []
            values: list[Any] = []
            if status is not None:
                fields.append("status = ?")
                values.append(status)
            if response_text is not None:
                fields.append("response_text = ?")
                values.append(response_text)
            if error_message is not None:
                fields.append("error_message = ?")
                values.append(error_message)
            if stop_reason is not None:
                fields.append("stop_reason = ?")
                values.append(stop_reason)
            if usage is not None:
                fields.append("usage_json = ?")
                values.append(json.dumps(usage, ensure_ascii=False))
            if last_event_summary is not None:
                fields.append("last_event_summary = ?")
                values.append(last_event_summary)
            if add_tool is not None:
                cur_row = conn.execute("SELECT tools_used_json FROM jobs WHERE id = ?", (job_id,)).fetchone()
                tools: list[str] = []
                if cur_row and cur_row["tools_used_json"]:
                    try:
                        tools = json.loads(cur_row["tools_used_json"])
                    except Exception:
                        tools = []
                if add_tool not in tools:
                    tools.append(add_tool)
                    fields.append("tools_used_json = ?")
                    values.append(json.dumps(tools[-25:], ensure_ascii=False))
            if clear_queue_position:
                fields.append("queue_position = NULL")
            if recovery_required is not None:
                fields.append("recovery_required = ?")
                values.append(1 if recovery_required else 0)
            if started:
                fields.append("started_at = COALESCE(started_at, ?)")
                values.append(now)
            if finished:
                fields.append("finished_at = ?")
                values.append(now)
            if fields:
                values.append(job_id)
                conn.execute(f"UPDATE jobs SET {', '.join(fields)} WHERE id = ?", values)
                conn.commit()
            row = conn.execute("SELECT * FROM jobs WHERE id = ?", (job_id,)).fetchone()
            return self._row_to_job(row) if row else None

        return await asyncio.to_thread(self._run_sync, _op)


    async def get_job(self, job_id: str) -> dict[str, Any] | None:
        def _op(conn: sqlite3.Connection) -> dict[str, Any] | None:
            row = conn.execute("SELECT * FROM jobs WHERE id = ?", (job_id,)).fetchone()
            return self._row_to_job(row) if row else None

        return await asyncio.to_thread(self._run_sync, _op)


    async def list_queued_jobs(self) -> list[dict[str, Any]]:
        def _op(conn: sqlite3.Connection) -> list[dict[str, Any]]:
            rows = conn.execute(
                """
                SELECT * FROM jobs
                WHERE status = 'queued'
                ORDER BY COALESCE(queue_position, 999999) ASC, created_at ASC
                """
            ).fetchall()
            return [self._row_to_job(r) for r in rows]

        return await asyncio.to_thread(self._run_sync, _op)


    async def reorder_queued_jobs(self, ordered_job_ids: list[str]) -> list[dict[str, Any]]:
        def _op(conn: sqlite3.Connection) -> list[dict[str, Any]]:
            queued = conn.execute(
                """
                SELECT id FROM jobs
                WHERE status = 'queued'
                ORDER BY COALESCE(queue_position, 999999) ASC, created_at ASC
                """
            ).fetchall()
            current_ids = [r["id"] for r in queued]
            seen: set[str] = set()
            final_order: list[str] = []
            for jid in ordered_job_ids:
                if jid in current_ids and jid not in seen:
                    final_order.append(jid)
                    seen.add(jid)
            for jid in current_ids:
                if jid not in seen:
                    final_order.append(jid)
            for idx, jid in enumerate(final_order, start=1):
                conn.execute("UPDATE jobs SET queue_position = ? WHERE id = ? AND status = 'queued'", (idx, jid))
            conn.commit()
            rows = conn.execute(
                """
                SELECT * FROM jobs
                WHERE status = 'queued'
                ORDER BY COALESCE(queue_position, 999999) ASC, created_at ASC
                """
            ).fetchall()
            return [self._row_to_job(r) for r in rows]

        return await asyncio.to_thread(self._run_sync, _op)


    async def list_jobs(
        self,
        *,
        conversation_id: str | None = None,
        project_id: str | None = None,
        active_only: bool = False,
        limit: int = 50,
    ) -> list[dict[str, Any]]:
        def _op(conn: sqlite3.Connection) -> list[dict[str, Any]]:
            clauses: list[str] = []
            params: list[Any] = []
            if conversation_id:
                clauses.append("conversation_id = ?")
                params.append(conversation_id)
            if project_id:
                clauses.append("project_id = ?")
                params.append(project_id)
            if active_only:
                clauses.append("status IN ('queued', 'running', 'waiting_approval', 'cancelling')")
            where = f"WHERE {' AND '.join(clauses)}" if clauses else ""
            params.append(limit)
            rows = conn.execute(
                f"SELECT * FROM jobs {where} ORDER BY created_at DESC LIMIT ?",
                params,
            ).fetchall()
            return [self._row_to_job(r) for r in rows]

        return await asyncio.to_thread(self._run_sync, _op)


    # --- Mensajes y búsqueda ---

    async def add_message(
        self,
        conversation_id: str,
        role: str,
        content: str,
        *,
        job_id: str | None = None,
        input_source: str = "text",
    ) -> dict[str, Any]:
        def _op(conn: sqlite3.Connection) -> dict[str, Any]:
            now = utc_now_iso()
            cur = conn.execute(
                """
                INSERT INTO messages (conversation_id, job_id, role, content, input_source, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                (conversation_id, job_id, role, content, input_source, now),
            )
            conn.execute("UPDATE conversations SET updated_at = ? WHERE id = ?", (now, conversation_id))
            conn.commit()
            row = conn.execute("SELECT * FROM messages WHERE id = ?", (cur.lastrowid,)).fetchone()
            return dict(row)

        return await asyncio.to_thread(self._run_sync, _op)


    async def list_messages(self, conversation_id: str, limit: int = 200) -> list[dict[str, Any]]:
        def _op(conn: sqlite3.Connection) -> list[dict[str, Any]]:
            rows = conn.execute(
                "SELECT * FROM messages WHERE conversation_id = ? ORDER BY id ASC LIMIT ?",
                (conversation_id, limit),
            ).fetchall()
            return [dict(r) for r in rows]

        return await asyncio.to_thread(self._run_sync, _op)


    async def search_messages(
        self,
        query: str,
        *,
        project_id: str | None = None,
        conversation_id: str | None = None,
        limit: int = 30,
    ) -> list[dict[str, Any]]:
        q = query.strip()
        if not q:
            return []

        def _op(conn: sqlite3.Connection) -> list[dict[str, Any]]:
            clauses = ["m.content LIKE ?"]
            params: list[Any] = [f"%{q}%"]
            if project_id:
                clauses.append("c.project_id = ?")
                params.append(project_id)
            if conversation_id:
                clauses.append("m.conversation_id = ?")
                params.append(conversation_id)
            params.append(limit)
            rows = conn.execute(
                f"""
                SELECT m.id AS message_id, m.conversation_id, c.title AS conversation_title,
                       c.project_id, m.role, m.content, m.created_at
                FROM messages m
                JOIN conversations c ON c.id = m.conversation_id
                WHERE {' AND '.join(clauses)}
                ORDER BY m.id DESC
                LIMIT ?
                """,
                params,
            ).fetchall()
            hits: list[dict[str, Any]] = []
            for r in rows:
                content = str(r["content"] or "")
                idx = content.lower().find(q.lower())
                start = max(0, idx - 40) if idx >= 0 else 0
                snippet = content[start : start + 140].replace("\n", " ").strip()
                if start > 0:
                    snippet = "…" + snippet
                if start + 140 < len(content):
                    snippet = snippet + "…"
                hits.append(
                    {
                        "message_id": r["message_id"],
                        "conversation_id": r["conversation_id"],
                        "conversation_title": r["conversation_title"],
                        "project_id": r["project_id"],
                        "role": r["role"],
                        "snippet": snippet,
                        "created_at": r["created_at"],
                    }
                )
            return hits

        return await asyncio.to_thread(self._run_sync, _op)


    # --- Eventos secuenciales (replay tras desconexión móvil) ---

    @staticmethod
    def _row_to_event(row: sqlite3.Row) -> dict[str, Any]:
        return {
            "seq": row["seq"],
            "event_type": row["event_type"],
            "conversation_id": row["conversation_id"],
            "job_id": row["job_id"],
            "payload": json.loads(row["payload_json"]),
            "compact_summary": row["compact_summary"],
            "requires_action": bool(row["requires_action"]),
            "created_at": row["created_at"],
        }

    async def append_event(
        self,
        event_type: str,
        payload: dict[str, Any],
        *,
        conversation_id: str | None = None,
        job_id: str | None = None,
        compact_summary: str = "",
        requires_action: bool = False,
    ) -> dict[str, Any]:
        safe_payload = redact_sensitive(payload)

        def _op(conn: sqlite3.Connection) -> dict[str, Any]:
            now = utc_now_iso()
            cur = conn.execute(
                """
                INSERT INTO events (event_type, conversation_id, job_id, payload_json, compact_summary, requires_action, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    event_type,
                    conversation_id,
                    job_id,
                    json.dumps(safe_payload, ensure_ascii=False),
                    compact_summary,
                    1 if requires_action else 0,
                    now,
                ),
            )
            conn.commit()
            row = conn.execute("SELECT * FROM events WHERE seq = ?", (cur.lastrowid,)).fetchone()
            return self._row_to_event(row)

        return await asyncio.to_thread(self._run_sync, _op)


    async def list_events_since(
        self,
        since_seq: int,
        *,
        conversation_id: str | None = None,
        limit: int = 500,
    ) -> list[dict[str, Any]]:
        def _op(conn: sqlite3.Connection) -> list[dict[str, Any]]:
            if conversation_id:
                rows = conn.execute(
                    "SELECT * FROM events WHERE seq > ? AND (conversation_id = ? OR conversation_id IS NULL) ORDER BY seq ASC LIMIT ?",
                    (since_seq, conversation_id, limit),
                ).fetchall()
            else:
                rows = conn.execute(
                    "SELECT * FROM events WHERE seq > ? ORDER BY seq ASC LIMIT ?",
                    (since_seq, limit),
                ).fetchall()
            return [self._row_to_event(r) for r in rows]

        return await asyncio.to_thread(self._run_sync, _op)


    async def get_latest_event_seq(self) -> int:
        def _op(conn: sqlite3.Connection) -> int:
            row = conn.execute("SELECT COALESCE(MAX(seq), 0) AS m FROM events").fetchone()
            return int(row["m"]) if row else 0

        return await asyncio.to_thread(self._run_sync, _op)


    # --- Solicitudes de autorización ---

    @staticmethod
    def _row_to_approval(row: sqlite3.Row) -> dict[str, Any]:
        d = dict(row)
        d["args"] = json.loads(d.pop("args_json"))
        return d

    async def create_approval(
        self,
        approval_id: str,
        job_id: str,
        conversation_id: str,
        tool_name: str,
        tool_kind: str,
        title: str,
        compact_summary: str,
        args: dict[str, Any],
        expires_at: str,
    ) -> dict[str, Any]:
        safe_args = redact_sensitive(args)

        def _op(conn: sqlite3.Connection) -> dict[str, Any]:
            now = utc_now_iso()
            conn.execute(
                """
                INSERT INTO approval_requests
                (id, job_id, conversation_id, tool_name, tool_kind, title, compact_summary, args_json, status, expires_at, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'pending', ?, ?)
                """,
                (
                    approval_id,
                    job_id,
                    conversation_id,
                    tool_name,
                    tool_kind,
                    title,
                    compact_summary,
                    json.dumps(safe_args, ensure_ascii=False),
                    expires_at,
                    now,
                ),
            )
            conn.commit()
            row = conn.execute("SELECT * FROM approval_requests WHERE id = ?", (approval_id,)).fetchone()
            return self._row_to_approval(row)

        return await asyncio.to_thread(self._run_sync, _op)


    async def resolve_approval(
        self,
        approval_id: str,
        *,
        status: str,
        decision: str,
        reason: str | None = None,
    ) -> dict[str, Any] | None:
        def _op(conn: sqlite3.Connection) -> dict[str, Any] | None:
            now = utc_now_iso()
            conn.execute(
                """
                UPDATE approval_requests
                SET status = ?, decision = ?, decision_reason = ?, resolved_at = ?
                WHERE id = ? AND status = 'pending'
                """,
                (status, decision, reason, now, approval_id),
            )
            conn.commit()
            row = conn.execute("SELECT * FROM approval_requests WHERE id = ?", (approval_id,)).fetchone()
            return self._row_to_approval(row) if row else None

        return await asyncio.to_thread(self._run_sync, _op)


    async def list_approvals(
        self, *, pending_only: bool = True, conversation_id: str | None = None, limit: int = 100
    ) -> list[dict[str, Any]]:
        def _op(conn: sqlite3.Connection) -> list[dict[str, Any]]:
            clauses: list[str] = []
            params: list[Any] = []
            if pending_only:
                clauses.append("status = 'pending'")
            if conversation_id:
                clauses.append("conversation_id = ?")
                params.append(conversation_id)
            where = f"WHERE {' AND '.join(clauses)}" if clauses else ""
            params.append(limit)
            rows = conn.execute(
                f"SELECT * FROM approval_requests {where} ORDER BY created_at DESC LIMIT ?",
                params,
            ).fetchall()
            return [self._row_to_approval(r) for r in rows]

        return await asyncio.to_thread(self._run_sync, _op)


    # --- Auditoría ---

    async def record_audit(
        self,
        event_type: str,
        outcome: str,
        *,
        actor: str = "client",
        resource_type: str | None = None,
        resource_id: str | None = None,
        details: dict[str, Any] | None = None,
    ) -> None:
        safe_details = redact_sensitive(details or {})

        def _op(conn: sqlite3.Connection) -> None:
            conn.execute(
                """
                INSERT INTO audit_log (event_type, actor, resource_type, resource_id, outcome, details_json, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    event_type,
                    actor,
                    resource_type,
                    resource_id,
                    outcome,
                    json.dumps(safe_details, ensure_ascii=False),
                    utc_now_iso(),
                ),
            )
            conn.commit()

        await asyncio.to_thread(self._run_sync, _op)

    async def list_audit(self, limit: int = 100) -> list[dict[str, Any]]:
        def _op(conn: sqlite3.Connection) -> list[dict[str, Any]]:
            rows = conn.execute(
                "SELECT * FROM audit_log ORDER BY id DESC LIMIT ?",
                (limit,),
            ).fetchall()
            return [
                {
                    "id": r["id"],
                    "event_type": r["event_type"],
                    "actor": r["actor"],
                    "resource_type": r["resource_type"],
                    "resource_id": r["resource_id"],
                    "outcome": r["outcome"],
                    "details": json.loads(r["details_json"]),
                    "created_at": r["created_at"],
                }
                for r in rows
            ]

        return await asyncio.to_thread(self._run_sync, _op)

    async def get_setting(self, key: str, default: str | None = None) -> str | None:
        def _op(conn: sqlite3.Connection) -> str | None:
            row = conn.execute("SELECT value FROM bridge_settings WHERE key = ?", (key,)).fetchone()
            return str(row["value"]) if row is not None else default

        return await asyncio.to_thread(self._run_sync, _op)

    async def set_setting(self, key: str, value: str) -> None:
        def _op(conn: sqlite3.Connection) -> None:
            conn.execute(
                """
                INSERT INTO bridge_settings (key, value, updated_at)
                VALUES (?, ?, ?)
                ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at
                """,
                (key, value, utc_now_iso()),
            )
            conn.commit()

        await asyncio.to_thread(self._run_sync, _op)

    # --- Dispositivos individuales revocables y aprovisionamiento de un solo uso (Fase 9) ---

    async def create_device(
        self,
        *,
        device_id: str,
        name: str,
        token_hash: str,
        transport: str = "dual",
    ) -> dict[str, Any]:
        now = utc_now_iso()

        def _op(conn: sqlite3.Connection) -> dict[str, Any]:
            conn.execute(
                """
                INSERT INTO authorized_devices (id, name, token_hash, transport, created_at, last_seen_at, revoked_at)
                VALUES (?, ?, ?, ?, ?, NULL, NULL)
                """,
                (device_id, name, token_hash, transport, now),
            )
            conn.commit()
            return {
                "id": device_id,
                "name": name,
                "transport": transport,
                "created_at": now,
                "last_seen_at": None,
                "revoked_at": None,
                "active": True,
            }

        return await asyncio.to_thread(self._run_sync, _op)

    async def verify_device_token_hash(self, token_hash: str) -> dict[str, Any] | None:
        now = utc_now_iso()

        def _op(conn: sqlite3.Connection) -> dict[str, Any] | None:
            row = conn.execute(
                "SELECT * FROM authorized_devices WHERE token_hash = ?",
                (token_hash,),
            ).fetchone()
            if row is None or row["revoked_at"] is not None:
                return None
            conn.execute(
                "UPDATE authorized_devices SET last_seen_at = ? WHERE id = ?",
                (now, row["id"]),
            )
            conn.commit()
            return {
                "id": row["id"],
                "name": row["name"],
                "transport": row["transport"],
                "created_at": row["created_at"],
                "last_seen_at": now,
                "revoked_at": None,
                "active": True,
            }

        return await asyncio.to_thread(self._run_sync, _op)

    async def list_devices(self) -> list[dict[str, Any]]:
        def _op(conn: sqlite3.Connection) -> list[dict[str, Any]]:
            rows = conn.execute(
                "SELECT id, name, transport, created_at, last_seen_at, revoked_at FROM authorized_devices ORDER BY created_at DESC"
            ).fetchall()
            return [
                {
                    "id": r["id"],
                    "name": r["name"],
                    "transport": r["transport"],
                    "created_at": r["created_at"],
                    "last_seen_at": r["last_seen_at"],
                    "revoked_at": r["revoked_at"],
                    "active": r["revoked_at"] is None,
                }
                for r in rows
            ]

        return await asyncio.to_thread(self._run_sync, _op)

    async def revoke_device(self, device_id: str) -> dict[str, Any] | None:
        now = utc_now_iso()

        def _op(conn: sqlite3.Connection) -> dict[str, Any] | None:
            row = conn.execute("SELECT * FROM authorized_devices WHERE id = ?", (device_id,)).fetchone()
            if row is None:
                return None
            revoked_at = row["revoked_at"] or now
            conn.execute(
                "UPDATE authorized_devices SET revoked_at = ? WHERE id = ?",
                (revoked_at, device_id),
            )
            conn.commit()
            return {
                "id": row["id"],
                "name": row["name"],
                "transport": row["transport"],
                "created_at": row["created_at"],
                "last_seen_at": row["last_seen_at"],
                "revoked_at": revoked_at,
                "active": False,
            }

        return await asyncio.to_thread(self._run_sync, _op)

    async def create_provisioning_code(
        self,
        *,
        code_hash: str,
        device_name: str,
        allowed_transport: str,
        expires_at: str,
    ) -> dict[str, Any]:
        now = utc_now_iso()

        def _op(conn: sqlite3.Connection) -> dict[str, Any]:
            conn.execute(
                """
                INSERT INTO provisioning_codes (code_hash, device_name, allowed_transport, expires_at, used_at, created_at)
                VALUES (?, ?, ?, ?, NULL, ?)
                """,
                (code_hash, device_name, allowed_transport, expires_at, now),
            )
            conn.commit()
            return {
                "device_name": device_name,
                "allowed_transport": allowed_transport,
                "expires_at": expires_at,
                "created_at": now,
            }

        return await asyncio.to_thread(self._run_sync, _op)

    async def redeem_provisioning_code(self, code_hash: str) -> dict[str, Any] | None:
        now = utc_now_iso()

        def _op(conn: sqlite3.Connection) -> dict[str, Any] | None:
            row = conn.execute(
                "SELECT * FROM provisioning_codes WHERE code_hash = ?",
                (code_hash,),
            ).fetchone()
            if row is None or row["used_at"] is not None:
                return None
            if str(row["expires_at"]) < now:
                return None
            cur = conn.execute(
                "UPDATE provisioning_codes SET used_at = ? WHERE code_hash = ? AND used_at IS NULL",
                (now, code_hash),
            )
            conn.commit()
            if cur.rowcount != 1:
                return None
            return {
                "device_name": row["device_name"],
                "allowed_transport": row["allowed_transport"],
                "expires_at": row["expires_at"],
            }

        return await asyncio.to_thread(self._run_sync, _op)
