"""Read visible Codex messages without acquiring a conversation's writer lock."""

import json
import sqlite3
from pathlib import Path

from aike_codex import read_database


PAGE_SIZE = 24
IGNORED_INPUT_PREFIXES = ("# AGENTS.md instructions", "<environment_context>", "<permissions instructions>")


class HistoryUnavailable(Exception):
    pass


class DockHistory:
    def __init__(self, codex_home=None):
        self.root = codex_home or Path.home() / ".codex"

    def thread(self, session_id):
        with read_database(self.root / "state_5.sqlite") as conn:
            return conn.execute(
                """SELECT id, COALESCE(NULLIF(name,''), NULLIF(title,''), 'Codex 会话'),
                          COALESCE(updated_at_ms, updated_at*1000), rollout_path, history_mode
                   FROM threads WHERE id=? AND archived=0
                   AND source IN ('vscode','cli','exec','appServer')
                   AND COALESCE(NULLIF(thread_source,''),'user')='user'""", (session_id,),
            ).fetchone()

    def page(self, session_id, before):
        try:
            thread = self.thread(session_id)
            if thread is None:
                raise HistoryUnavailable("这条会话没有可读取的本机记录。")
            if thread[4] == "legacy":
                return self.legacy_page(Path(thread[3]), before)
            with read_database(self.root / "thread_history_1.sqlite") as conn:
                rows = conn.execute(
                    """SELECT rollout_ordinal, created_at_ms, item_json FROM thread_items
                       WHERE thread_id=? AND rollout_ordinal<COALESCE(?,9223372036854775807)
                       AND item_type IN ('userMessage','agentMessage')
                       ORDER BY rollout_ordinal DESC LIMIT ?""",
                    (session_id, before, PAGE_SIZE + 1),
                ).fetchall()
            messages = []
            for ordinal, timestamp, encoded in rows[:PAGE_SIZE]:
                message = visible_item(json.loads(encoded))
                if message:
                    role, text = message
                    messages.append({"id": str(ordinal), "role": role, "text": text[:4000], "at": timestamp})
            return {"messages": messages, "before": rows[PAGE_SIZE - 1][0] if len(rows) > PAGE_SIZE else None}
        except (OSError, sqlite3.Error, ValueError) as error:
            raise HistoryUnavailable("暂时读不到这条 Codex 会话的历史。") from error

    def legacy_page(self, file, before):
        path = file.resolve()
        if (self.root / "sessions").resolve() not in path.parents:
            raise HistoryUnavailable("本机找不到该会话的历史。")
        with path.open("rb") as stream:
            end = min(stream.seek(0, 2), before) if before is not None else stream.seek(0, 2)
            start = max(0, end - 1024 * 1024)
            stream.seek(start)
            if start:
                stream.readline(max(0, end - start))
            start = stream.tell()
            data = stream.read(max(0, end - start))
        messages = []
        offset = end
        for line in reversed(data.splitlines(keepends=True)):
            offset -= len(line)
            try:
                event = json.loads(line)
            except ValueError:
                continue
            payload = event.get("payload", {})
            kind = payload.get("type") if event.get("type") == "event_msg" else None
            if kind not in ("user_message", "agent_message"):
                continue
            item = {"type": "userMessage", "content": [{"type": "text", "text": payload.get("message", "")}]}
            if kind == "agent_message":
                item = {"type": "agentMessage", "phase": payload.get("phase"), "text": payload.get("message")}
            message = visible_item(item)
            if message:
                messages.append({"id": str(offset), "role": message[0], "text": message[1][:4000]})
            if len(messages) == PAGE_SIZE:
                break
        return {"messages": messages, "before": offset if offset > 0 else None}


def visible_item(item):
    if item.get("type") == "userMessage":
        text = "\n".join(part["text"] for part in item.get("content", [])
                         if part.get("type") == "text" and isinstance(part.get("text"), str)).strip()
        return ("user", text) if text and not text.startswith(IGNORED_INPUT_PREFIXES) else None
    if item.get("type") == "agentMessage" and item.get("phase") in (None, "commentary", "final", "final_answer"):
        text = item.get("text")
        if isinstance(text, str) and text.strip():
            return "assistant", text.strip()
    return None
