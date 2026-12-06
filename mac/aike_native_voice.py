"""Relay the paired phone's PCM audio to Codex's ChatGPT-authenticated WebRTC mode."""
import asyncio
import base64
from collections import deque
from fractions import Fraction
import importlib.util
import json
import os
from pathlib import Path
import queue
import re
import signal
import subprocess
import threading
import time
import uuid

from aike_codex import DESKTOP_CLI
from aike_dock_vision import DockVision, LiveScene, scene_changed, scene_signature
from aike_voice_audio import PcmConcealment, enable_opus_retransmission, offer_opus_recovery, tune_realtime_receiver
from hachi_dock import DockError


INPUT_RATE = 16000
OUTPUT_RATE = 24000
FRAME_BYTES = 640
OUTPUT_INTERVAL = 0.040
OUTPUT_START_DELAY = 0.320
OPUS_RETRANSMISSION_WAIT = 0.350
OUTPUT_RECOVERY_START_DELAY = 0.520
OUTPUT_PACER_IDLE = 1.0
OUTPUT_BATCH = OUTPUT_RATE * 2 * 40 // 1000
OUTPUT_QUEUE_LIMIT = OUTPUT_BATCH * 50
MAX_INPUT = FRAME_BYTES * 10
THREAD_ID = re.compile(r"[a-f0-9-]{36}")
VOICE_PROMPT = (
    "你通过手机桌搭爱可与用户实时语音对话。默认用简洁自然的普通话。"
    "可以讨论当前 Codex 会话，在用户明确要求时才交给 Codex 执行任务。"
    "用户问眼前画面或要求你看一眼时，手机应用负责取帧，结果会由应用播报。"
    "对这种问题只简短说‘我看看’，不要评价相机状态、猜测画面或要求用户重复提问。"
    "实时镜头观察是背景资料，不要主动播报，也不要把几秒前的观察说成正在发生。"
)


def display_error(value):
    message = str(value).lower()
    if "active writer" in message:
        return "这条会话在 Mac 上打开了。请在桌搭新建一条原生语音会话。"
    if "access denied" in message or "unauthorized" in message or "403" in message:
        return "当前 Codex 登录未能开通这次原生语音。请在 Mac 上确认 Codex Voice 可用。"
    if "usage limit" in message or "quota" in message or "429" in message:
        return "Codex 原生语音已达到用量限制。"
    if "no rollout" in message or "not found for thread" in message:
        return "Mac 上没有找到这条 Codex 会话。"
    return "Codex 原生语音未能连接，请检查 Mac 上的登录和网络后重试。"


class NativeVoice:
    def __init__(self, workspace, dock):
        self.workspace = workspace
        self.dock = dock
        self.lock = threading.Lock()
        self.active = None

    def start(self, thread_id):
        if not DESKTOP_CLI.is_file() or importlib.util.find_spec("aiortc") is None:
            raise DockError("Mac 桥还没有安装原生语音运行环境。")
        if thread_id and (not THREAD_ID.fullmatch(thread_id) or not self.dock.lookup_local(thread_id)):
            raise DockError("请选择一条已有的 Codex 会话，或新建原生语音会话。", 400)
        with self.lock:
            if self.active is not None and not self.active.ended.is_set():
                raise DockError("爱可已经连着一条原生语音，请先结束那次对话。", 409)
            context = []
            if thread_id:
                try:
                    recent = self.dock.history_page(thread_id, "")["messages"][:6]
                    context = [{"role": row["role"], "text": row["text"][:600]} for row in reversed(recent)]
                except DockError:
                    # Codex can still resume the thread and delegate with its full history.
                    pass
            live = VoiceSession(self.workspace, thread_id, context)
            self.active = live
            live.start()
            return live.id

    def get(self, session_id):
        with self.lock:
            if self.active is None or self.active.id != session_id:
                raise DockError("这次原生语音已结束。", 404)
            return self.active


class VoiceSession:
    def __init__(self, workspace, requested_thread, context=None):
        self.id = uuid.uuid4().hex
        self.workspace = workspace
        self.thread_id = requested_thread
        self.context = context or []
        self.stop_requested = threading.Event()
        self.ended = threading.Event()
        self.ready = threading.Event()
        self.frames = queue.Queue(maxsize=32)
        self.camera_frame = queue.Queue(maxsize=1)
        self.scene = LiveScene()
        self.scene_report = None
        self.vision_requested = False
        self.condition = threading.Condition()
        self.events = deque()
        self.audio_epoch = 0
        self.output_start_delay = OUTPUT_START_DELAY
        self.listening = False
        self.last_input = time.monotonic()
        self.stage = "initializing"
        self.thread = threading.Thread(target=self.run, daemon=True, name="aike-codex-voice")

    def start(self):
        self.thread.start()

    def stop(self):
        self.stop_requested.set()

    def append(self, pcm):
        if not self.ready.is_set() or self.stop_requested.is_set() or self.ended.is_set():
            raise DockError("Codex 原生语音还没有准备好或已结束。", 409)
        if not pcm or len(pcm) > MAX_INPUT or len(pcm) % FRAME_BYTES:
            raise DockError("原生语音需要 16 kHz 的 PCM 音频帧。", 400)
        self.last_input = time.monotonic()
        try:
            self.frames.put_nowait(pcm)
        except queue.Full:
            # A late packet should not replay a previous sentence.
            try:
                self.frames.get_nowait()
            except queue.Empty:
                pass
            try:
                self.frames.put_nowait(pcm)
            except queue.Full:
                pass

    def subscribe(self):
        with self.condition:
            if self.listening:
                raise DockError("原生语音已经由另一台设备接收。", 409)
            self.listening = True

    def look(self, question, image, revision):
        if not self.ready.is_set() or self.stop_requested.is_set():
            raise DockError("请先开启 Codex 语音。", 409)
        if revision is not None and not self.scene.accepts(revision):
            raise DockError("这次镜头已经关闭或切换。", 409)
        try:
            self.camera_frame.put_nowait((question, image, revision))
        except queue.Full:
            raise DockError("爱可正在看上一帧，请稍等。", 409) from None

    def emit(self, kind, *, audio_epoch=None, **data):
        with self.condition:
            if audio_epoch is not None and audio_epoch != self.audio_epoch:
                return
            if len(self.events) >= 96:
                for index, item in enumerate(self.events):
                    if item["kind"] == "audio":
                        del self.events[index]
                        break
                else:
                    self.events.popleft()
            self.events.append({"kind": kind, **data})
            self.condition.notify_all()

    def drain(self, reason):
        with self.condition:
            self.audio_epoch += 1
            self.events = deque(item for item in self.events if item["kind"] != "audio")
            self.events.append({"kind": "flush", "reason": reason})
            self.condition.notify_all()

    def next_event(self):
        with self.condition:
            if not self.events and not self.ended.is_set():
                self.condition.wait(timeout=2)
            if self.events:
                return self.events.popleft()
            return None if self.ended.is_set() else {"kind": "ping"}

    def run(self):
        try:
            asyncio.run(self.webrtc())
        except Exception as error:
            if not self.stop_requested.is_set():
                print(f"Native Codex voice stopped during {self.stage}: {type(error).__name__}", flush=True)
                self.emit("error", text=display_error(error))
        finally:
            self.stop_requested.set()
            self.scene.close()
            self.scene_report = None
            try:
                self.camera_frame.get_nowait()
            except queue.Empty:
                pass
            self.emit("closed")
            self.ended.set()

    async def webrtc(self):
        from aiortc import RTCPeerConnection, RTCSessionDescription

        self.workspace.mkdir(mode=0o700, parents=True, exist_ok=True)
        pc = RTCPeerConnection()
        mic = pcm_track(self.frames)
        loop = asyncio.get_running_loop()
        receiver = pc.addTransceiver(mic, direction="sendrecv").receiver
        channel = pc.createDataChannel("oai-events")
        answer = loop.create_future()
        connected = asyncio.Event()
        native_started = asyncio.Event()
        tasks = set()
        media_error = []
        partial = {}
        speaking = False
        interrupted = False
        shutting_down = False

        def fail(error):
            if not media_error:
                media_error.append(RuntimeError(str(error)))
            for event in (connected, native_started):
                event.set()
            if not answer.done():
                answer.set_exception(media_error[0])

        @pc.on("connectionstatechange")
        def connection_changed():
            if pc.connectionState == "connected":
                connected.set()
            elif pc.connectionState == "failed":
                fail("WebRTC media connection failed")

        @pc.on("track")
        def track_ready(track):
            if track.kind == "audio":
                task = asyncio.create_task(self.receive_audio(track))
                tasks.add(task)
                task.add_done_callback(tasks.discard)

        @channel.on("message")
        def data_message(message):
            nonlocal speaking, interrupted
            try:
                item = json.loads(message)
            except (ValueError, TypeError):
                return
            kind = item.get("type", "")
            if kind in {"turn.created", "response.created"}:
                if not speaking:
                    speaking = True
                    interrupted = False
                    self.emit("phase", value="speaking")
            elif kind in {"turn.done", "response.done"}:
                speaking = False
                self.emit("phase", value="listening")
            elif kind in {"input_audio_buffer.speech_started", "input_audio.started", "input_transcript.added",
                          "session.input_audio.speech_started"}:
                # VAD can hear the phone's speaker. Wait for the server to actually
                # cancel its output before discarding audio already on its way.
                if not speaking:
                    self.emit("phase", value="thinking" if kind == "input_transcript.added" else "hearing")
            elif kind in {"turn.interrupted", "turn.cancelled", "output_audio_buffer.cleared"}:
                speaking = False
                if not interrupted:
                    interrupted = True
                    self.drain(kind)
                    self.emit("phase", value="listening")

        def notification(method, params):
            vision.notify(method, params)
            observer.notify(method, params)
            if method == "thread/realtime/sdp" and not answer.done():
                answer.set_result(params["sdp"])
            elif method == "thread/realtime/started":
                native_started.set()
            elif method == "thread/realtime/error":
                fail(params.get("message", "Codex realtime failed"))
            elif method == "thread/realtime/closed" and not shutting_down and not self.stop_requested.is_set():
                fail(params.get("reason") or "Codex realtime closed")
            elif method in {"thread/realtime/transcript/delta", "thread/realtime/transcript/done"}:
                role = params.get("role")
                if role not in {"user", "assistant"}:
                    return
                if method.endswith("/done"):
                    text = params.get("text") or partial.get(role, "")
                    partial.pop(role, None)
                else:
                    text = (partial.get(role, "") + (params.get("delta") or ""))[-600:]
                    partial[role] = text
                if text:
                    self.emit("transcript", role=role, text=text[-600:], final=method.endswith("/done"))

        app = AppServer(self.workspace, notification)
        vision = DockVision(app)
        observer = DockVision(app)
        camera_task = None
        scene_task = None
        rtp_buffer = None
        try:
            rtp_buffer = tune_realtime_receiver(receiver, loop)
            self.stage = "app-server startup"
            self.emit("startup", value="codex")
            await app.start()
            self.stage = "opening Codex conversation"
            if self.thread_id:
                await app.request("thread/resume", {"threadId": self.thread_id, "excludeTurns": True})
            else:
                started = await app.request("thread/start", {
                    "cwd": str(self.workspace), "approvalPolicy": "never", "sandbox": "workspace-write",
                    "threadSource": "user",
                })
                self.thread_id = started["thread"]["id"]
            if self.stop_requested.is_set():
                return
            self.stage = "gathering local WebRTC candidates"
            self.emit("startup", value="audio")
            offer = await pc.createOffer()
            await pc.setLocalDescription(offer_opus_recovery(offer) if rtp_buffer is not None else offer)
            self.stage = "asking Codex to start realtime"
            await app.request("thread/realtime/start", {
                "threadId": self.thread_id,
                "outputModality": "audio",
                "version": "v3",
                "transport": {"type": "webrtc", "sdp": pc.localDescription.sdp},
                # The detached Mac job can stall while Codex gathers automatic workspace context.
                "includeStartupContext": False,
                "initialItems": self.context,
                "prompt": VOICE_PROMPT,
            })
            self.stage = "waiting for Codex SDP answer"
            answer_sdp = await asyncio.wait_for(answer, 28)
            remote = RTCSessionDescription(sdp=answer_sdp, type="answer")
            if rtp_buffer is not None and enable_opus_retransmission(receiver, remote):
                rtp_buffer.wait = OPUS_RETRANSMISSION_WAIT
                self.output_start_delay = OUTPUT_RECOVERY_START_DELAY
            await pc.setRemoteDescription(remote)
            self.stage = "connecting WebRTC media"
            await asyncio.wait_for(connected.wait(), 15)
            self.stage = "waiting for Codex realtime readiness"
            await asyncio.wait_for(native_started.wait(), 10)
            if media_error:
                raise media_error[0]
            if self.stop_requested.is_set():
                return
            self.last_input = time.monotonic()
            self.ready.set()
            self.stage = "streaming media"
            self.emit("ready", threadId=self.thread_id)
            camera_task = asyncio.create_task(self.watch_camera(vision))
            scene_task = asyncio.create_task(self.watch_scene(observer))
            while not self.stop_requested.is_set() and time.monotonic() - self.last_input < 15:
                if media_error:
                    raise media_error[0]
                if not app.running():
                    raise RuntimeError("Codex App Server stopped")
                await asyncio.sleep(.15)
        finally:
            shutting_down = True
            media_tasks = [task for task in (camera_task, scene_task) if task is not None]
            for task in media_tasks:
                task.cancel()
            await asyncio.gather(*media_tasks, return_exceptions=True)
            if self.thread_id and app.running():
                try:
                    await app.request("thread/realtime/stop", {"threadId": self.thread_id}, timeout=3)
                except (OSError, RuntimeError, asyncio.TimeoutError):
                    pass
            await pc.close()
            if rtp_buffer is not None:
                rtp_buffer.close()
            for task in tasks:
                task.cancel()
            await app.close()
            if answer.done() and not answer.cancelled():
                answer.exception()

    async def watch_camera(self, vision):
        while not self.stop_requested.is_set():
            try:
                question, image, requested_revision = self.camera_frame.get_nowait()
            except queue.Empty:
                await asyncio.sleep(.12)
                continue
            if requested_revision is not None and not self.scene.accepts(requested_revision):
                continue
            event_camera = {} if requested_revision is None else {"revision": requested_revision}
            try:
                self.vision_requested = True
                revision, active, recent = self.scene.recent()
                same_view = active and (requested_revision is None or requested_revision == revision)
                images = [recent[0][1], image] if same_view and len(recent) >= 2 else [image]
                prior = self.scene_report
                if same_view and prior is not None and prior[0] == revision and time.monotonic() - prior[1] < 20:
                    question += "\n更早的观察，供理解提问所指，当前情况以最后一张图为准：" + json.dumps(prior[2], ensure_ascii=False)
                reply = await vision.describe(question, images)
                if not reply:
                    raise RuntimeError("Codex vision returned no text")
                if self.stop_requested.is_set():
                    return
                if requested_revision is not None and not self.scene.accepts(requested_revision):
                    continue
                self.emit("vision", state="speaking", text=reply, **event_camera)
                await vision.app.request("thread/realtime/appendSpeech", {
                    "threadId": self.thread_id, "text": reply,
                }, timeout=8)
                self.emit("vision", state="complete", text=reply, **event_camera)
                await vision.app.request("thread/realtime/appendText", {
                    "threadId": self.thread_id, "role": "assistant", "text": "刚才的镜头观察：" + reply,
                }, timeout=8)
            except (OSError, RuntimeError, asyncio.TimeoutError) as error:
                if not self.stop_requested.is_set() and (
                        requested_revision is None or self.scene.accepts(requested_revision)):
                    print("Codex camera request failed: " + type(error).__name__, flush=True)
                    self.emit("vision", state="error", text="这次画面没读出来，请再说一次「看一眼」。", **event_camera)
            finally:
                self.vision_requested = False

    async def watch_scene(self, observer):
        revision = -1
        previous = None
        next_review = 0
        seen_at = 0
        while not self.stop_requested.is_set():
            await asyncio.sleep(.35)
            current, active, frames = self.scene.recent()
            if current != revision:
                self.scene_report = None
                revision, previous, seen_at = current, None, 0
            if not frames or self.vision_requested or time.monotonic() < next_review:
                continue
            observed_at, frame = frames[-1]
            if observed_at == seen_at:
                continue
            seen_at = observed_at
            signature = await asyncio.to_thread(scene_signature, frame)
            if signature is None or not scene_changed(previous, signature):
                continue
            next_review = time.monotonic() + 10
            try:
                text = await observer.describe("用一句简短普通话记录最新一帧中明确可见的人或物，供正在进行的语音对话参考。", [frame])
                current, active, _ = self.scene.recent()
                if (not text or not active or current != revision or self.vision_requested
                        or time.monotonic() - observed_at > 12 or self.stop_requested.is_set()):
                    continue
                # An unsolicited realtime text item can start a spoken reply.
                # Keep idle camera observations separate until a visual question.
                self.scene_report = (revision, observed_at, text)
                previous = signature
                self.emit("scene", revision=revision, text=text)
            except (OSError, RuntimeError, asyncio.TimeoutError) as error:
                if not self.stop_requested.is_set():
                    print("Codex scene refresh failed: " + type(error).__name__, flush=True)

    async def receive_audio(self, track):
        from aiortc.mediastreams import MediaStreamError
        from av import AudioResampler

        resampler = AudioResampler(format="s16", layout="mono", rate=OUTPUT_RATE)
        conceal = PcmConcealment(OUTPUT_RATE)
        loop = asyncio.get_running_loop()
        batch = bytearray()
        send_timer = None
        last_packet_at = None
        epoch = self.audio_epoch

        def send_batch(due):
            nonlocal send_timer
            send_timer = None
            if epoch != self.audio_epoch or self.stop_requested.is_set():
                batch.clear()
                return
            pcm = bytes(batch[:OUTPUT_BATCH])
            del batch[:OUTPUT_BATCH]
            if pcm and self.ready.is_set():
                self.emit("audio", audio_epoch=epoch, pcm=base64.b64encode(pcm).decode("ascii"),
                          sentAtMs=time.monotonic_ns() // 1_000_000)
            now = loop.time()
            # Retain the current clock through a short empty queue. Only a new
            # burst after sustained idle needs the initial retransmission reserve.
            if pcm or (last_packet_at is not None and now - last_packet_at < OUTPUT_PACER_IDLE):
                # Keep the audio clock independent of delay in individual timer callbacks.
                next_due = max(due + OUTPUT_INTERVAL, now)
                send_timer = loop.call_at(next_due, send_batch, next_due)

        try:
            while not self.stop_requested.is_set():
                received = await track.recv()
                if epoch != self.audio_epoch:
                    if send_timer is not None:
                        send_timer.cancel()
                        send_timer = None
                    batch.clear()
                    epoch = self.audio_epoch
                    last_packet_at = None
                    resampler = AudioResampler(format="s16", layout="mono", rate=OUTPUT_RATE)
                    conceal = PcmConcealment(OUTPUT_RATE)
                for frame in resampler.resample(received):
                    first_sample = None if frame.pts is None else round(frame.pts * frame.time_base * OUTPUT_RATE)
                    pcm = conceal.fill(first_sample, bytes(frame.planes[0])[:frame.samples * 2])
                    if self.ready.is_set():
                        batch.extend(pcm)
                        last_packet_at = loop.time()
                if len(batch) > OUTPUT_QUEUE_LIMIT:
                    del batch[:len(batch) - OUTPUT_QUEUE_LIMIT]
                if batch and send_timer is None:
                    due = loop.time() + self.output_start_delay
                    send_timer = loop.call_at(due, send_batch, due)
        except MediaStreamError:
            while batch and epoch == self.audio_epoch and not self.stop_requested.is_set():
                await asyncio.sleep(OUTPUT_INTERVAL)
        finally:
            if send_timer is not None:
                send_timer.cancel()


def pcm_track(frames):
    from aiortc import MediaStreamTrack
    from av import AudioFrame

    class PhoneMicrophone(MediaStreamTrack):
        kind = "audio"

        def __init__(self):
            super().__init__()
            self.position = 0
            self.clock = None
            self.pending = b""

        async def recv(self):
            loop = asyncio.get_running_loop()
            now = loop.time()
            if self.clock is None:
                self.clock = now
            target = self.clock + self.position / INPUT_RATE
            if now - target > .12:
                self.clock = now - self.position / INPUT_RATE
                target = now
            await asyncio.sleep(max(0, target - now))
            if not self.pending:
                try:
                    self.pending = frames.get_nowait()
                except queue.Empty:
                    pass
            data, self.pending = self.pending[:FRAME_BYTES], self.pending[FRAME_BYTES:]
            frame = AudioFrame(format="s16", layout="mono", samples=FRAME_BYTES // 2)
            frame.planes[0].update(data.ljust(FRAME_BYTES, b"\0"))
            frame.pts = self.position
            frame.sample_rate = INPUT_RATE
            frame.time_base = Fraction(1, INPUT_RATE)
            self.position += frame.samples
            return frame

    return PhoneMicrophone()


class AppServer:
    def __init__(self, workspace, notification):
        self.workspace = workspace
        self.notification = notification
        self.child = None
        self.reader = None
        self.pending = {}
        self.next_id = 0

    async def start(self):
        self.child = await asyncio.create_subprocess_exec(
            str(DESKTOP_CLI), "app-server", "--listen", "stdio://", cwd=self.workspace,
            stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE, stderr=subprocess.DEVNULL,
            start_new_session=True, limit=4 * 1024 * 1024,
        )
        self.reader = asyncio.create_task(self.read())
        await self.request("initialize", {"clientInfo": {"name": "aike_dock_voice", "version": "1.14"},
                                          "capabilities": {"experimentalApi": True}})
        await self.write({"method": "initialized"})

    def running(self):
        return self.child is not None and self.child.returncode is None

    async def write(self, frame):
        if not self.running():
            raise RuntimeError("Codex App Server closed")
        self.child.stdin.write(json.dumps(frame, ensure_ascii=False).encode() + b"\n")
        await self.child.stdin.drain()

    async def request(self, method, params, timeout=18):
        self.next_id += 1
        request_id = self.next_id
        future = self.pending[request_id] = asyncio.get_running_loop().create_future()
        try:
            await self.write({"id": request_id, "method": method, "params": params})
            return await asyncio.wait_for(future, timeout)
        finally:
            self.pending.pop(request_id, None)

    async def read(self):
        try:
            while line := await self.child.stdout.readline():
                frame = json.loads(line)
                ident = frame.get("id")
                if ident is not None and "method" not in frame:
                    future = self.pending.get(ident)
                    if future is not None and not future.done():
                        if "error" in frame:
                            future.set_exception(RuntimeError(frame["error"].get("message", "")))
                        else:
                            future.set_result(frame.get("result", {}))
                elif ident is not None:
                    # A phone voice session cannot grant workspace or tool approvals.
                    await self.write({"id": ident, "error": {"code": -32601, "message": "Interactive approval unavailable"}})
                else:
                    self.notification(frame.get("method", ""), frame.get("params", {}))
        finally:
            for future in self.pending.values():
                if not future.done():
                    future.set_exception(RuntimeError("Codex App Server closed"))

    async def close(self):
        if self.running():
            try:
                os.killpg(self.child.pid, signal.SIGTERM)
            except ProcessLookupError:
                pass
            try:
                await asyncio.wait_for(self.child.wait(), 4)
            except asyncio.TimeoutError:
                os.killpg(self.child.pid, signal.SIGKILL)
                await self.child.wait()
        if self.reader is not None:
            await asyncio.gather(self.reader, return_exceptions=True)
