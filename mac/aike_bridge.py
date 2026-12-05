#!/usr/bin/env python3
"""Private LAN bridge for the Aike Android app. No speech recordings are retained."""

import argparse
import base64
import hmac
import html
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import ipaddress
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import subprocess
import tempfile
import threading
import urllib.parse
import urllib.request
import wave

from aike_codex import CodexBusy, CodexLink
from aike_native_voice import MAX_INPUT, NativeVoice
from hachi_dock import DockError, HachiDock

ACTIONS = {"hello", "smile", "photo", "rear", "sleep", "wake", "game", "face", "end"}
ALIASES = {
    "你好": "hello", "打个招呼": "hello", "笑一个": "smile", "笑一下": "smile", "拍张照": "photo",
    "拍照": "photo", "帮我拍照": "photo", "合影": "photo", "打开后摄": "rear", "打开后置摄像头": "rear",
    "打开后置相机": "rear", "切换到后置摄像头": "rear", "晚安": "sleep", "睡觉吧": "sleep",
    "醒一醒": "wake", "起床啦": "wake", "玩游戏": "game", "开始游戏": "game", "玩个游戏": "game",
    "返回脸部": "face", "返回表情": "face", "回到表情": "face", "关闭后摄": "face", "关闭相机": "face",
    "关闭摄像头": "face", "退出摄像头": "face", "退出后摄": "face", "关掉摄像头": "face",
    "结束对话": "end", "先聊到这里": "end", "不聊了": "end", "别听了": "end",
    "打开codex": "codex", "查看codex状态": "codex", "看看codex": "codex",
    "打开哈基米": "codex", "打开哈基米桌搭": "codex", "进入哈基米桌搭": "codex",
    "打开hajimi": "codex", "打开hachimodock": "codex", "打开哈吉米": "codex",
}
SIMPLIFY = str.maketrans("開啟後攝張遊戲愛個幫請轉來聲問樣麼裡與說", "开启后摄张游戏爱个帮请转来声问样么里与说")
SYSTEM = (
    '你是桌面机器人爱可。只输出 JSON 对象，字段 action 和 answer。合法 action 为 '
    'none、hello、smile、photo、rear、sleep、wake、game、face、end。'
    '动作分别是打招呼、笑、倒数合影、打开后摄、睡觉、醒来、反应游戏、返回表情页（关闭取景）、结束对话。'
    '仅在用户明确提出动作请求时选择它，且把 answer 设为空字符串。'
    '提问、解释、聊天或不确定的意图一律选择 none，用简体中文直接作答，最多 70 字。'
    '你无法驾驶车辆、控制舵机、访问网络实时信息或查看摄像头画面。不要假装做过这些事。'
)
ANSWER_SYSTEM = (
    "你是桌面小机器人爱可。用简体中文给出具体答案，通常一两句，最多 80 字。直接回答用户的问题。"
    "爱可可以用手机前摄倒数合影，点表情页底部的「后摄」可以取景。用原配遥控器驾驶车身。"
    "没有实时联网检索、相机图像或控制车辆的能力。"
)
QUESTION_MARKERS = ("为什么", "是什么", "怎么", "如何", "多少", "在哪里", "讲讲", "告诉我", "介绍一下", "什么意思")


def normalize(transcript):
    return re.sub(r"[\s，。！!？?、,.；;：:]+", "", transcript.translate(SIMPLIFY)).lower()


def route(transcript, chat, answer, has_history=False):
    utterance = normalize(transcript)
    for marker in ("爱可爱可", "爱可", "请你", "帮我", "请"):
        if utterance.startswith(marker):
            utterance = utterance[len(marker):]
    if utterance in ALIASES:
        return ALIASES[utterance], ""
    if not utterance:
        return "", "刚才没听清，可以再喊我一次。"
    if any(word in utterance for word in ("不要", "别拍", "别开")):
        return "", "好，我先保持当前状态。"
    command_words = re.search(r"打开|关掉|关闭|退出|回到|结束|返回|拍|玩", utterance)
    if any(word in utterance for word in QUESTION_MARKERS) or (
        has_history and not command_words and utterance.startswith(("那", "它", "还有"))
    ):
        return "", answer(transcript)
    reply = chat(transcript)
    action = reply.get("action")
    text = reply.get("answer")
    if not isinstance(action, str) or action not in ACTIONS:
        return "", text[:145] if isinstance(text, str) and text.strip() else answer(transcript)
    if action == "photo" and not re.search(r"拍.{0,7}(照|相|图片)|合影|来.{0,4}(一|张)张?照片", utterance):
        return "", "你是想让我拍张照片吗？"
    return action, ""


def decode_context(encoded):
    if not encoded or len(encoded) > 6400:
        return "", []
    try:
        data = json.loads(base64.b64decode(encoded, validate=True))
        if not isinstance(data, dict):
            return "", []
        page = {"FACE": "表情", "FRONT": "前摄取景", "REAR": "后摄取景", "GAME": "小游戏"}.get(data.get("page"), "")
        turns = data.get("turns", [])
        messages = []
        for exchange in turns[-3:] if isinstance(turns, list) else []:
            if not isinstance(exchange, dict):
                continue
            user, answer, action = exchange.get("user"), exchange.get("answer"), exchange.get("action")
            if not isinstance(user, str) or not user.strip():
                continue
            if not isinstance(answer, str) or not answer.strip():
                answer = {"rear": "已打开后摄。", "photo": "已进入合影模式。", "face": "已返回表情页。",
                          "game": "已打开小游戏。"}.get(action, "收到了。")
            messages.extend([{"role": "user", "content": user[:140]}, {"role": "assistant", "content": answer[:100]}])
        return page, messages
    except (UnicodeError, ValueError, TypeError):
        return "", []


class Bridge:
    def __init__(self, args, token):
        self.args = args
        self.token = token
        self.limit = threading.BoundedSemaphore(1)
        self.codex = CodexLink(args.token_file.parent / "codex-workspace")
        self.dock = HachiDock(workspace=args.token_file.parent / "codex-workspace")
        self.live = NativeVoice(self.dock.workspace, self.dock)
        self.address = args.address or f"http://{args.bind}:{args.port}"
        self.pair_path = "/a" + token[:8]

    def transcribe(self, wav, directory, codex=False):
        recording = directory / "clip.wav"
        recording.write_bytes(wav)
        with wave.open(str(recording)) as media:
            if (media.getnchannels(), media.getsampwidth(), media.getframerate()) != (1, 2, 16000):
                raise ValueError("Expected PCM mono 16 kHz")
        output = directory / "transcript"
        prompt = ("以下是用户对 Codex 的任务描述。请按原话转写成简体中文，保留英文术语和文件名。" if codex else
                  "以下是与桌面机器人爱可的普通话对话。请使用简体中文。常见词有后置摄像头、相机、合影、游戏、打开 Codex、打开哈基米。")
        subprocess.run([
            self.args.whisper_cli, "-m", str(self.args.whisper_model), "-f", str(recording),
            "-l", "zh", "-t", "4", "-np", "-nt", "-otxt", "-of", str(output), "--prompt",
            prompt,
        ], check=True, timeout=12, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        return output.with_suffix(".txt").read_text(encoding="utf-8").strip().translate(SIMPLIFY)[:300]

    def complete(self, instruction, transcript, structured, context):
        page, history = context
        if page:
            instruction += " 当前界面是" + page + "。"
        settings = {
            "model": self.args.chat_model,
            "messages": [{"role": "system", "content": instruction}, *history, {"role": "user", "content": transcript}],
            "temperature": 0.15, "max_tokens": 180,
        }
        if structured:
            settings["response_format"] = {"type": "json_object"}
        body = json.dumps(settings, ensure_ascii=False).encode()
        headers = {"Content-Type": "application/json"}
        if self.args.chat_key:
            headers["Authorization"] = "Bearer " + self.args.chat_key
        request = urllib.request.Request(self.args.chat_url, data=body, headers=headers)
        with urllib.request.urlopen(request, timeout=16) as response:
            completion = json.load(response)
        return completion["choices"][0]["message"]["content"]

    def chat(self, transcript, context):
        value = json.loads(self.complete(SYSTEM, transcript, True, context))
        if not isinstance(value, dict):
            raise ValueError("Language model did not return an object")
        return value

    def answer(self, transcript, context):
        text = self.complete(ANSWER_SYSTEM, transcript, False, context).strip()
        return text[:145] if text else "你可以再具体说一点吗？"

    def speak(self, answer, directory):
        aiff, mp3 = directory / "reply.aiff", directory / "reply.mp3"
        subprocess.run(["say", "-v", self.args.say_voice, "-r", "190", "-o", str(aiff)],
                       input=answer, text=True, check=True, timeout=7, capture_output=True)
        subprocess.run(["ffmpeg", "-nostdin", "-loglevel", "error", "-i", str(aiff), "-ac", "1", "-ar", "22050",
                        "-b:a", "48k", str(mp3)], check=True, timeout=6, capture_output=True)
        return base64.b64encode(mp3.read_bytes()).decode("ascii")

    def respond(self, voice, spoken_reply, context):
        with tempfile.TemporaryDirectory(prefix="aike-voice-") as temporary:
            directory = Path(temporary)
            transcript = self.transcribe(voice, directory)
            action, answer = route(transcript, lambda text: self.chat(text, context),
                                   lambda text: self.answer(text, context), bool(context[1]))
            reply = {"transcript": transcript, "action": action, "answer": answer}
            if spoken_reply and answer:
                try:
                    reply["audio"] = self.speak(answer, directory)
                except (OSError, subprocess.SubprocessError):
                    print("Spoken reply unavailable, delivered text", flush=True)
            return reply

    def pair_page(self):
        intent = "aike://pair?" + urllib.parse.urlencode({"url": self.address, "key": self.token})
        return f'''<!doctype html><html lang="zh-CN"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>爱可 Mini T</title>
<style>body{{margin:24px;background:#111716;color:#fbede0;font:16px/1.6 sans-serif}}a{{color:#ffc15f}}</style>
<h1>爱可 Mini T</h1>
<p>先<a href="{self.pair_path}/apk">下载 {html.escape(self.args.apk.stem.rsplit('-', 1)[-1])} 安装包</a>，安装后回到这一页。</p>
<p><a href="{html.escape(intent, quote=True)}">点这里配对爱可 AI</a>，在爱可里点「保存并启用」。</p>
<p>也可在爱可的「设置 AI 桥接」里填写</p>
<p>地址 {html.escape(self.address)}<br>配对密钥 {html.escape(self.token)}</p></html>'''.encode()


def handler(bridge):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, format, *args):
            return

        def write_body(self, body, content_type, status=200):
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(body)

        def write_json(self, body, status=200):
            self.write_body(json.dumps(body, ensure_ascii=False).encode(), "application/json; charset=utf-8", status)

        def require_pairing(self):
            supplied = self.headers.get("Authorization", "")
            if hmac.compare_digest(supplied.encode(), ("Bearer " + bridge.token).encode()):
                return True
            self.send_error(401)
            return False

        def do_GET(self):
            path, _, query = self.path.partition("?")
            if path == "/dock/live/events":
                if self.require_pairing():
                    self.live_events(urllib.parse.parse_qs(query).get("session", [""])[0])
            elif path in ("/dock/state", "/dock/sessions", "/dock/history", "/dock/agents", "/dock/voice-reply"):
                if self.require_pairing():
                    params = urllib.parse.parse_qs(query)
                    try:
                        agent = params.get("agent", ["codex"])[0]
                        selected = params.get("sessionId", [""])[0]
                        if path == "/dock/state":
                            self.write_json(bridge.dock.view(agent, selected))
                        elif path == "/dock/sessions":
                            _, sessions = bridge.dock.listed(agent, 100)
                            self.write_json({"sessions": list(sessions.values())})
                        elif path == "/dock/history":
                            self.write_json(bridge.dock.history_page(selected, params.get("before", [""])[0]))
                        elif path == "/dock/agents":
                            self.write_json({"agents": bridge.dock.agents()})
                        else:
                            self.dock_voice_reply(params)
                    except DockError as error:
                        self.write_json({"error": str(error)}, error.status)
            elif self.path == "/codex/status":
                if self.require_pairing():
                    self.write_json(bridge.codex.status())
            elif hmac.compare_digest(self.path.encode(), bridge.pair_path.encode()):
                self.write_body(bridge.pair_page(), "text/html; charset=utf-8")
            elif hmac.compare_digest(self.path.encode(), (bridge.pair_path + "/apk").encode()):
                name = bridge.args.apk.name
                self.send_response(200)
                self.send_header("Content-Type", "application/vnd.android.package-archive")
                self.send_header("Content-Disposition", f'attachment; filename="{name}"')
                self.send_header("Content-Length", str(bridge.args.apk.stat().st_size))
                self.end_headers()
                with bridge.args.apk.open("rb") as apk:
                    shutil.copyfileobj(apk, self.wfile, 128 * 1024)
            else:
                self.send_error(404)

        def do_POST(self):
            path, _, query = self.path.partition("?")
            if path in ("/dock/live/start", "/dock/live/audio", "/dock/live/vision", "/dock/live/frame",
                        "/dock/live/camera-off", "/dock/live/stop"):
                if self.require_pairing():
                    self.live_post(path, urllib.parse.parse_qs(query))
                return
            if self.path not in ("/voice", "/codex/transcribe", "/codex/send", "/dock/send"):
                self.send_error(404)
                return
            if not self.require_pairing():
                return
            try:
                length = int(self.headers.get("Content-Length", "0"))
            except ValueError:
                length = 0
            if self.path in ("/codex/send", "/dock/send"):
                self.connection.settimeout(8)
                self.submit_codex(length)
                return
            if not 44 < length <= 320 * 1024 or self.headers.get_content_type() != "audio/wav":
                self.send_error(400)
                return
            if not bridge.limit.acquire(blocking=False):
                self.send_error(503)
                return
            try:
                self.connection.settimeout(35)
                body = self.rfile.read(length)
                if self.path == "/codex/transcribe":
                    with tempfile.TemporaryDirectory(prefix="aike-codex-voice-") as directory:
                        transcript = bridge.transcribe(body, Path(directory), codex=True)
                    self.write_json({"transcript": transcript})
                    return
                reply = bridge.respond(body, self.headers.get("X-Aike-Speak") == "1",
                                       decode_context(self.headers.get("X-Aike-Context", "")))
                self.write_json(reply)
            except (OSError, ValueError, EOFError, wave.Error, KeyError, IndexError, subprocess.SubprocessError) as error:
                print("Bridge request failed: " + type(error).__name__, flush=True)
                self.send_error(502)
            finally:
                bridge.limit.release()

        def live_post(self, path, params):
            self.connection.settimeout(5)
            session = params.get("session", [""])[0]
            try:
                if path == "/dock/live/stop":
                    bridge.live.get(session).stop()
                    self.write_json({"ok": True})
                    return
                length = int(self.headers.get("Content-Length", "0"))
                if path in ("/dock/live/frame", "/dock/live/camera-off"):
                    self.live_scene(path, session, params.get("revision", [""])[0], length)
                    return
                if path == "/dock/live/start":
                    if not 0 < length <= 1024 or self.headers.get_content_type() != "application/json":
                        raise DockError("原生语音请求格式错误。", 400)
                    payload = json.loads(self.rfile.read(length))
                    thread_id = payload.get("threadId", "") if isinstance(payload, dict) else None
                    if not isinstance(thread_id, str):
                        raise DockError("没有选中可用的 Codex 会话。", 400)
                    self.write_json({"session": bridge.live.start(thread_id)}, 202)
                elif path == "/dock/live/vision":
                    live = bridge.live.get(session)
                    if not 0 < length <= 345 * 1024 or self.headers.get_content_type() != "application/json":
                        raise DockError("当前画面过大或格式有误。", 400)
                    payload = json.loads(self.rfile.read(length))
                    if not isinstance(payload, dict):
                        raise DockError("画面请求格式有误。", 400)
                    question, image = payload.get("question"), payload.get("jpeg")
                    if not isinstance(question, str) or not 0 < len(question.strip()) <= 400:
                        raise DockError("请输入一句简短的画面问题。", 400)
                    if not isinstance(image, str):
                        raise DockError("没有收到镜头画面。", 400)
                    decoded = base64.b64decode(image, validate=True)
                    if not 4 < len(decoded) <= 250 * 1024 or not decoded.startswith(b"\xff\xd8") or not decoded.endswith(b"\xff\xd9"):
                        raise DockError("需要一张有效的 JPEG 画面。", 400)
                    revision = params.get("revision", [None])[0]
                    if revision is not None and not re.fullmatch(r"[0-9]{1,10}", revision):
                        raise DockError("镜头会话编号无效。", 400)
                    live.look(question.strip(), decoded, None if revision is None else int(revision))
                    self.write_json({"ok": True}, 202)
                else:
                    live = bridge.live.get(session)
                    if not 0 < length <= MAX_INPUT or self.headers.get_content_type() != "application/octet-stream":
                        raise DockError("原生语音需要 PCM 音频帧。", 400)
                    audio = self.rfile.read(length)
                    if len(audio) != length:
                        raise DockError("收到的原生语音音频不完整。", 400)
                    live.append(audio)
                    self.write_body(b"", "application/octet-stream", 204)
            except DockError as error:
                self.write_json({"error": str(error)}, error.status)
            except ValueError:
                self.send_error(400)
            except OSError:
                self.close_connection = True

        def live_scene(self, path, session, revision, length):
            if not re.fullmatch(r"[0-9]{1,10}", revision):
                raise DockError("镜头会话编号无效。", 400)
            live = bridge.live.get(session)
            if path == "/dock/live/camera-off":
                live.scene.close(int(revision))
            else:
                if not live.ready.is_set() or live.stop_requested.is_set():
                    raise DockError("原生语音还没有准备好或已结束。", 409)
                if not 4 < length <= 250 * 1024 or self.headers.get_content_type() != "image/jpeg":
                    raise DockError("需要一张有效的 JPEG 画面。", 400)
                jpeg = self.rfile.read(length)
                if len(jpeg) != length or not jpeg.startswith(b"\xff\xd8") or not jpeg.endswith(b"\xff\xd9"):
                    raise DockError("收到的镜头画面不完整。", 400)
                live.scene.push(int(revision), jpeg)
            self.write_body(b"", "application/octet-stream", 204)

        def live_events(self, session):
            try:
                live = bridge.live.get(session)
                live.subscribe()
            except DockError as error:
                self.write_json({"error": str(error)}, error.status)
                return
            try:
                self.connection.settimeout(8)
                self.connection.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                self.close_connection = True
                self.send_response(200)
                self.send_header("Content-Type", "application/x-ndjson; charset=utf-8")
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                while event := live.next_event():
                    self.wfile.write(json.dumps(event, ensure_ascii=False).encode() + b"\n")
                    self.wfile.flush()
                    if event["kind"] == "closed":
                        break
            except OSError:
                pass
            finally:
                live.stop()

        def submit_codex(self, length):
            if not 0 < length <= 16 * 1024 or self.headers.get_content_type() != "application/json":
                self.send_error(400)
                return
            try:
                body = json.loads(self.rfile.read(length))
                text = body.get("text", "") if isinstance(body, dict) else ""
                if not isinstance(text, str) or not 0 < len(text.strip()) <= 4000 or "\x00" in text:
                    self.send_error(400)
                    return
                text = text.strip()
                text.encode("utf-8")
                if self.path == "/dock/send":
                    task_id = bridge.dock.submit(body.get("sessionId"), text)
                else:
                    task_id = bridge.codex.submit(text)
            except CodexBusy:
                self.write_json({"error": "爱可还有一条 Codex 任务正在运行。"}, 409)
            except DockError as error:
                self.write_json({"error": str(error), "busy": error.status == 409}, error.status)
            except ValueError:
                self.send_error(400)
            except OSError:
                self.send_error(503)
            else:
                self.write_json({"id": task_id}, 202)

        def dock_voice_reply(self, params):
            reply = bridge.dock.completed_reply(params.get("sessionId", [""])[0], params.get("turnId", [""])[0])
            if not reply:
                self.write_json({})
                return
            try:
                with tempfile.TemporaryDirectory(prefix="aike-dock-talk-") as directory:
                    # A long answer remains readable in full, with a short spoken excerpt.
                    spoken = reply[:180] + ("。其余内容在屏幕上。" if len(reply) > 180 else "")
                    self.write_json({"audio": bridge.speak(spoken, Path(directory))})
            except (OSError, subprocess.SubprocessError):
                raise DockError("暂时无法播报这条回复。") from None

    return Handler


def token_from(path):
    path.parent.mkdir(parents=True, exist_ok=True)
    if not path.exists():
        descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(descriptor, "w") as saved:
            saved.write(secrets.token_urlsafe(18) + "\n")
    token = path.read_text().strip()
    if not re.fullmatch(r"[A-Za-z0-9_-]{12,128}", token):
        raise ValueError("Invalid pairing key file")
    return token


def main():
    data = Path.home() / ".local/share/mini-t-aike"
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bind", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=18766)
    parser.add_argument("--address")
    parser.add_argument("--token-file", type=Path, default=data / "pair.key")
    parser.add_argument("--whisper-cli", default="whisper-cli")
    parser.add_argument("--whisper-model", type=Path, default=data / "models/ggml-small-q5_1.bin")
    parser.add_argument("--apk", type=Path, default=Path(__file__).with_name("Aike-Mini-T-1.15.apk"))
    parser.add_argument("--chat-url", default=os.environ.get("AIKE_CHAT_URL", "http://127.0.0.1:17660/v1/chat/completions"))
    parser.add_argument("--chat-model", default=os.environ.get("AIKE_CHAT_MODEL", "qwen2.5-1.5b-instruct"))
    parser.add_argument("--say-voice", default="Tingting")
    args = parser.parse_args()
    args.chat_key = os.environ.get("AIKE_CHAT_API_KEY", "")
    for filename in (args.whisper_model, args.apk):
        if not filename.is_file():
            parser.error(f"File missing: {filename}")
    bind = ipaddress.ip_address(args.bind)
    if not bind.is_private or bind.version != 4 or bind.is_unspecified:
        parser.error("Bind to a specific private IPv4 address")
    bridge = Bridge(args, token_from(args.token_file))
    with ThreadingHTTPServer((args.bind, args.port), handler(bridge)) as server:
        print(f"Aike installation and pairing page: {bridge.address}{bridge.pair_path}", flush=True)
        server.serve_forever()


if __name__ == "__main__":
    main()
