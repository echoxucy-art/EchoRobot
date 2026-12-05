"""Narrow relay from the paired Aike phone to HachimoDock's local Agent Bus."""

import http.client
import json
import os
from pathlib import Path
import re
import sqlite3
import stat
import threading
import time
import urllib.parse
import uuid

from dock_history import DockHistory, HistoryUnavailable

ACTIVE = {"working", "thinking", "tool_running", "speaking", "waiting_user"}
SESSION_ID = re.compile(r"[a-zA-Z0-9_:-]{1,128}")
AGENTS = {"codex", "claude-code", "openclaw", "mimocode", "workbuddy", "deepseek-harness"}
GENERIC_TITLES = {"Codex 会话", "未命名会话"}


class DockError(Exception):
    def __init__(self, message, status=503):
        super().__init__(message)
        self.status = status


def compact(value, size):
    return value.strip()[:size] if isinstance(value, str) else ""


def session_info(row):
    session_id = row.get("id", "")
    if not isinstance(session_id, str) or not SESSION_ID.fullmatch(session_id):
        return None
    state = row.get("state") or "idle"
    titles = [compact(row.get(key), 100) for key in ("displayTitle", "name", "summary")]
    title = next((value for value in titles if value and value not in GENERIC_TITLES), "未命名会话")
    return {
        "id": session_id,
        "title": title,
        "state": state,
        "updatedAt": row.get("statusUpdatedAt") or row.get("lastModified") or 0,
        # The bus already projects Codex commentary and tool labels into display text.
        "content": compact(row.get("displayContent"), 1200),
    }


class HachiDock:
    def __init__(self, descriptor=None, workspace=None):
        self.descriptor = descriptor or Path.home() / ".claw-pet/bridge-runtime/client.json"
        self.workspace = workspace or Path.home() / ".local/share/mini-t-aike/codex-workspace"
        self.history = DockHistory()
        self.lock = threading.Lock()
        self.caches = {}
        self.turns = {}

    def connection(self, role, timeout):
        folder = self.descriptor.parent.lstat()
        if not stat.S_ISDIR(folder.st_mode) or folder.st_uid != os.getuid() or folder.st_mode & 0o077:
            raise DockError("哈基米本机接口的目录权限需要检查。")
        fd = os.open(self.descriptor, os.O_RDONLY | os.O_NOFOLLOW)
        with os.fdopen(fd, "rb") as saved:
            info = os.fstat(saved.fileno())
            if not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077 or info.st_size > 4096:
                raise DockError("哈基米本机接口的文件权限需要检查。")
            descriptor = json.load(saved)
        port = descriptor.get("busPort")
        token = descriptor.get("tokens", {}).get(role, "")
        if descriptor.get("version") != 1 or type(port) is not int or not 0 < port <= 65535 or not re.fullmatch(r"[a-f0-9]{64}", token):
            raise DockError("哈基米的本机接口尚未就绪。")
        return http.client.HTTPConnection("127.0.0.1", port, timeout=timeout), {"Authorization": "Bearer " + token}

    def get(self, path, params=None):
        connection = None
        try:
            connection, headers = self.connection("read", 3)
            url = path + ("?" + urllib.parse.urlencode(params) if params else "")
            connection.request("GET", url, headers=headers)
            with connection.getresponse() as response:
                if response.status != 200:
                    raise DockError("Mac 上的哈基米接口未就绪。")
                result = json.loads(response.read(1024 * 1024))
                if not result.get("ok"):
                    raise DockError("Mac 上的哈基米没有返回会话。")
                return result
        except (OSError, ValueError, http.client.HTTPException):
            raise DockError("连不上 Mac 上的哈基米，请确认桌面客户端正在运行。") from None
        finally:
            if connection is not None:
                connection.close()
    def agents(self):
        adapters = self.get("/agent/status").get("adapters", [])
        if isinstance(adapters, dict):
            adapters = list(adapters.values())
        return sorted({row.get("agentId", row.get("id")) for row in adapters
                       if row.get("ready") and row.get("agentId", row.get("id")) in AGENTS} | {"codex"})

    def listed(self, agent, limit=18):
        if agent not in AGENTS:
            raise DockError("请选择可跟随的助手。", 400)
        result = self.get("/agent/sessions", {"agentId": agent, "limit": limit})
        rows = [session_info(row) for row in result.get("sessions", [])]
        return result, {row["id"]: row for row in rows if row is not None}

    def view(self, agent, selected=""):
        if agent not in AGENTS:
            raise DockError("请选择可跟随的助手。", 400)
        with self.lock:
            saved = self.caches.get(agent)
            if not saved:
                saved = {"sessions": {}, "cursor": None, "stream": "", "refreshed": float("-inf"), "polled": float("-inf")}
                self.caches[agent] = saved
            now = time.monotonic()
            if now - saved["polled"] >= 0.65:
                params = {"agentId": agent, "limit": 100}
                if saved["cursor"] is not None:
                    params.update(cursor=saved["cursor"], streamId=saved["stream"])
                events = self.get("/agent/session-events", params)
                if events.get("reset") or now - saved["refreshed"] >= 4:
                    result, saved["sessions"] = self.listed(agent)
                    saved["refreshed"] = now
                    saved["ready"] = result.get("ready", False)
                for event in events.get("events", []):
                    update = session_info(event.get("session", {}))
                    if not update:
                        continue
                    old = saved["sessions"].get(update["id"], {})
                    if old.get("updatedAt", 0) > update["updatedAt"]:
                        continue
                    if update["title"] == "未命名会话" and old.get("title"):
                        update["title"] = old["title"]
                    saved["sessions"][update["id"]] = update
                saved.update(cursor=events.get("cursor"), stream=events.get("streamId"), polled=now)
            sessions = sorted(saved["sessions"].values(),
                              key=lambda row: (row["state"] in ACTIVE, row["updatedAt"]), reverse=True)
            turns = {key: dict(turn) for key, turn in self.turns.items()} if agent == "codex" else {}
            visible = sessions[:18]
            if (agent == "codex" and selected != "new" and SESSION_ID.fullmatch(selected)
                    and not any(row["id"] == selected for row in visible)):
                pinned = self.lookup_local(selected)
                if pinned:
                    visible.append(pinned)
            return {"agent": agent, "ready": saved.get("ready", False), "sessions": visible, "turns": turns}

    def lookup_local(self, session_id):
        try:
            match = self.history.thread(session_id)
        except sqlite3.Error:
            return None
        if match:
            return {"id": match[0], "title": compact(match[1], 100) or "Codex 会话",
                    "updatedAt": match[2], "state": "idle", "content": ""}
        return None

    def history_page(self, session_id, cursor):
        if not SESSION_ID.fullmatch(session_id) or session_id == "new" or (cursor and not re.fullmatch(r"[0-9]{1,18}", cursor)):
            raise DockError("请选择一条已有的 Codex 会话。", 400)
        try:
            return self.history.page(session_id, int(cursor) if cursor else None)
        except HistoryUnavailable as error:
            raise DockError(str(error), 404) from None

    def submit(self, session_id, text):
        if not isinstance(session_id, str) or not SESSION_ID.fullmatch(session_id) or session_id.lower() == "auto":
            raise DockError("请先选中一条 Codex 会话。", 400)
        with self.lock:
            if any(turn["state"] in {"starting", "running"} for turn in self.turns.values()):
                raise DockError("爱可正在等待上一条追问的结果。", 409)
            new = session_id == "new"
            info, sessions = self.listed("codex", 100 if not new else 18)
            target = sessions.get(session_id) or (self.lookup_local(session_id) if not new else None)
            if not new and not target:
                raise DockError("这条会话已不在哈基米的会话列表里。", 404)
            if target and target["state"] in ACTIVE:
                raise DockError("这条会话还在运行，等当前一轮结束后再说。", 409)
            if not info.get("ready"):
                raise DockError("哈基米当前无法向 Codex 发送消息。")
            turn_id = uuid.uuid4().hex
            self.remember_turn(session_id, {"id": turn_id, "state": "starting", "text": "",
                                           "updatedAt": int(time.time() * 1000)})
            threading.Thread(target=self.run, args=(session_id, text), daemon=True).start()
        return turn_id

    def remember_turn(self, session_id, turn):
        self.turns.pop(session_id, None)
        self.turns[session_id] = turn
        if len(self.turns) > 12:
            self.turns.pop(next(iter(self.turns)))

    def set_turn(self, session_id, state, text, resolved=None, reason=""):
        with self.lock:
            turn = self.turns[session_id]
            turn.update(state=state, text=text[:4500], reason=reason, updatedAt=int(time.time() * 1000))
            if resolved and resolved != session_id:
                turn["sessionId"] = resolved
                self.remember_turn(resolved, turn)

    def completed_reply(self, session_id, turn_id):
        with self.lock:
            turn = self.turns.get(session_id, {})
            if turn.get("id") != turn_id or turn.get("state") != "completed":
                raise DockError("这条追问的语音回复尚未就绪。", 404)
            return turn.get("text", "").strip()

    def run(self, session_id, text):
        connection = None
        ready = False
        answer = ""
        new = session_id == "new"
        try:
            connection, headers = self.connection("control", 25)
            headers["Content-Type"] = "application/json"
            args = {"agentId": "codex", "sessionId": session_id, "text": text}
            if new:
                self.workspace.mkdir(mode=0o700, parents=True, exist_ok=True)
                args["metadata"] = {"cwd": str(self.workspace)}
            payload = json.dumps(args).encode()
            connection.request("POST", "/agent/inject", body=payload, headers=headers)
            started = time.monotonic()
            with connection.getresponse() as stream:
                if stream.status != 200:
                    raise DockError("哈基米未接受这条追问。")
                event, data = "", []
                while time.monotonic() - started < 900:
                    line = stream.readline(65536)
                    if not line:
                        break
                    if line.startswith(b"event:"):
                        event = line[6:].decode().strip()
                    elif line.startswith(b"data:"):
                        data.append(line[5:].decode().strip())
                    elif not line.strip() and data:
                        body = json.loads("\n".join(data))
                        data = []
                        if event == "ready":
                            expected = (new and body.get("opened")) or (
                                not new and body.get("sessionId") == session_id and not body.get("opened"))
                            if not expected:
                                raise DockError("哈基米返回的会话与选中的会话不一致。")
                            ready = True
                            self.set_turn(session_id, "running", answer)
                        elif event == "token" and ready:
                            answer = (answer + body.get("text", ""))[:4500]
                            self.set_turn(session_id, "running", answer)
                        elif event == "error":
                            message, reason = explain_error(body)
                            self.set_turn(session_id, "failed", message, reason=reason)
                            return
                        elif event == "done" and ready and body.get("stopReason") == "end_turn":
                            resolved = body.get("sessionId", "")
                            if (new and SESSION_ID.fullmatch(resolved) and resolved not in {"new", "auto"}) or resolved == session_id:
                                self.set_turn(session_id, "completed", answer, resolved)
                                return
                raise DockError("这条追问的结果未确认。请先核对 Mac 上的会话。")
        except DockError as error:
            self.set_turn(session_id, "failed", str(error))
        except (OSError, ValueError, http.client.HTTPException):
            self.set_turn(session_id, "failed", "连接中断，提交结果未确认。请先核对 Mac 上的会话。")
        finally:
            if connection is not None:
                connection.close()


def explain_error(body):
    code = body.get("code", "")
    message = str(body.get("message", "")).lower()
    if "already has an active writer" in message or "writer lock" in message:
        return "这条会话由 Mac 上的 Codex 持有写入权。可以看历史，发送请回 Mac，或在手机上新增会话。", "writer_locked"
    if code == "AGENT_UNSUPPORTED_MODEL" or "modelprovidermismatch" in message:
        return "Mac 的会话使用了哈基米当前无法续接的模型。请在 Mac 上检查模型设置。", "model_unavailable"
    if "no rollout found" in message:
        return "Mac 找不到这条会话的本机记录。请选择另一条会话。", "missing_session"
    if "rate limit" in message or "usage limit" in message:
        return "Codex 当前触发了用量限制，请在 Mac 上查看额度。", "quota"
    if "permission denied" in message or "operation not permitted" in message:
        return "Mac 拒绝了哈基米访问这条会话的工作目录。", "permission"
    return "哈基米未能继续这条 Codex 会话，请在 Mac 上查看。", "upstream"
