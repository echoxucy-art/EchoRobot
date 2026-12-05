"""Read local Codex Desktop activity and run the voice panel's own Codex tasks."""

from contextlib import closing
import json
import os
from pathlib import Path
import shutil
import signal
import sqlite3
import subprocess
import tempfile
import threading
import time
import uuid


DESKTOP_CLI = Path("/Applications/ChatGPT.app/Contents/Resources/codex-cli/CodexCLI.app/Contents/MacOS/codex")


class CodexBusy(Exception):
    pass


def read_database(path):
    return closing(sqlite3.connect(path.as_uri() + "?mode=ro", uri=True, timeout=1))


def desktop_status(codex_home):
    recent = int(time.time()) - 3600
    try:
        with read_database(codex_home / "state_5.sqlite") as state:
            sessions = state.execute(
                """SELECT id, rollout_path FROM threads
                   WHERE archived = 0 AND source = 'vscode' AND updated_at >= ?""",
                (recent,),
            ).fetchall()
        running, uncertain = 0, 0
        with read_database(codex_home / "thread_history_1.sqlite") as history:
            for thread_id, rollout in sessions:
                row = history.execute(
                    """SELECT status FROM thread_turns WHERE thread_id = ?
                       ORDER BY rollout_ordinal DESC LIMIT 1""",
                    (thread_id,),
                ).fetchone()
                if row is None or row[0] == "inProgress":
                    # Older sessions have only the rollout. This also catches terminal
                    # events written just before the history projection catches up.
                    try:
                        with open(rollout, "rb") as log:
                            end = log.seek(0, os.SEEK_END)
                            log.seek(max(0, end - 512 * 1024))
                            tail = log.read().splitlines()
                        for line in reversed(tail):
                            if b'"task_started"' not in line and b'"task_complete"' not in line and b'"turn_aborted"' not in line:
                                continue
                            try:
                                event = json.loads(line)
                            except ValueError:
                                continue
                            kind = event.get("payload", {}).get("type") if event.get("type") == "event_msg" else None
                            if kind in ("task_started", "task_complete", "turn_aborted"):
                                row = ("inProgress" if kind == "task_started" else "completed",)
                                break
                        if row is None or (row[0] == "inProgress" and time.time() - os.stat(rollout).st_mtime > 900):
                            uncertain += 1
                            continue
                    except OSError:
                        uncertain += 1
                        continue
                running += row[0] == "inProgress"
        return {"state": "running" if running else "unknown" if uncertain else "idle", "running": running}
    except sqlite3.Error:
        return {"state": "unknown", "running": 0}


class CodexLink:
    def __init__(self, work_dir):
        self.work_dir = work_dir
        self.codex_home = Path(os.environ.get("CODEX_HOME", str(Path.home() / ".codex"))).expanduser().absolute()
        self.cli = os.environ.get("AIKE_CODEX_BIN") or (str(DESKTOP_CLI) if DESKTOP_CLI.is_file() else shutil.which("codex"))
        self.lock = threading.Lock()
        self.task = {}

    def status(self):
        with self.lock:
            task = dict(self.task)
        return {"desktop": desktop_status(self.codex_home), "task": task, "available": bool(self.cli)}

    def submit(self, text):
        if not self.cli:
            raise OSError("Codex CLI unavailable")
        with self.lock:
            if self.task.get("state") in ("starting", "running"):
                raise CodexBusy
            task_id = uuid.uuid4().hex
            self.task = {"id": task_id, "state": "starting"}
            threading.Thread(target=self.run, args=(task_id, text), daemon=True).start()
        return task_id

    def set_task(self, task_id, state, reply=""):
        with self.lock:
            self.task = {"id": task_id, "state": state, "reply": reply}

    def run(self, task_id, text):
        proc = None
        final = ""
        completed = False
        timed_out = threading.Event()

        def interrupt():
            timed_out.set()
            try:
                os.killpg(proc.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass

        try:
            self.work_dir.mkdir(mode=0o700, parents=True, exist_ok=True)
            command = [self.cli, "-a", "never", "exec", "--sandbox", "workspace-write",
                       "--skip-git-repo-check", "--cd", str(self.work_dir), "--json", "--ephemeral",
                       "-c", "sandbox_workspace_write.network_access=false",
                       "-c", "sandbox_workspace_write.writable_roots=[]", "-"]
            with tempfile.TemporaryFile() as prompt:
                prompt.write(text.encode("utf-8"))
                prompt.seek(0)
                proc = subprocess.Popen(command, cwd=self.work_dir, start_new_session=True, stdin=prompt,
                                        stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, encoding="utf-8")
                timeout = threading.Timer(15 * 60, interrupt)
                timeout.daemon = True
                timeout.start()
                try:
                    with proc.stdout:
                        for line in proc.stdout:
                            try:
                                event = json.loads(line)
                            except ValueError:
                                continue
                            kind = event.get("type")
                            if kind == "turn.started":
                                self.set_task(task_id, "running")
                            elif kind == "item.completed":
                                item = event.get("item", {})
                                if item.get("type") == "agent_message":
                                    final = item.get("text", "")[:4000]
                            elif kind == "turn.completed":
                                completed = True
                    success = proc.wait() == 0 and completed
                finally:
                    timeout.cancel()
                    if proc.poll() is None:
                        interrupt()
                        proc.wait()
        except (OSError, UnicodeError):
            success = False
        if success:
            self.set_task(task_id, "completed", final)
        elif timed_out.is_set():
            self.set_task(task_id, "failed", "等待 Codex 超时。")
        else:
            self.set_task(task_id, "failed", "Codex 未能完成这次任务，请在 Mac 上核对 Codex 登录和运行状态。")
