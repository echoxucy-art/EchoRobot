"""Keep short Opus packet gaps from starving realtime voice playback."""
from array import array
from fractions import Fraction
import warnings

from aike_opus import OpusLossDecoder, SAMPLE_RATE, load_opus

class RealtimeRtpBuffer:
    """Reorder complete audio packets until the missing packet's deadline."""

    def __init__(self, loop, release, wait=.080, decoder=None):
        self.loop = loop
        self.release = release
        self.wait = wait
        self.expected = None
        self.source = None
        self.pending = {}
        self.deadline = None
        self.decoder = decoder

    def add(self, packet, retransmitted=False):
        sequence = packet.sequence_number
        if self.source != packet.ssrc:
            self._clear_pending()
            self.source = packet.ssrc
            self.expected = sequence
        ahead = (sequence - self.expected) & 0xffff
        if ahead < 0x8000:
            self.pending.setdefault(sequence, (packet, self.loop.time()))
            self._release_ready()
        # This buffer hands packets to the decoder through release, including on timeout.
        return False, []

    def _release_ready(self):
        while self.expected in self.pending:
            packet, _ = self.pending.pop(self.expected)
            self.release(packet)
            self.expected = (self.expected + 1) & 0xffff
        if self.deadline is not None:
            self.deadline.cancel()
            self.deadline = None
        if self.pending:
            _, arrived = self.pending[self._next_available()]
            self.deadline = self.loop.call_at(arrived + self.wait, self._skip)

    def _skip(self):
        self.deadline = None
        # The next missing segment gets its own deadline measured from arrival.
        self.expected = self._next_available()
        self._release_ready()

    def _next_available(self):
        return min(self.pending, key=lambda seq: (seq - self.expected) & 0xffff)

    def close(self):
        self._clear_pending()
        if self.decoder is not None:
            self.decoder.close()

    def _clear_pending(self):
        if self.deadline is not None:
            self.deadline.cancel()
            self.deadline = None
        self.pending.clear()


def tune_realtime_receiver(receiver, loop):
    from aiortc import __version__
    from aiortc.jitterbuffer import JitterFrame
    from av import AudioFrame

    # aiortc 1.17.2 exposes no audio reordering configuration. Keep this
    # integration local to the single voice receiver and reuse its decoder.
    prefix = "_RTCRtpReceiver__"
    attributes = ("jitter_buffer", "codecs", "decoder_queue", "timestamp_mapper")
    if __version__ != "1.17.2" or not all(hasattr(receiver, prefix + name) for name in attributes):
        warnings.warn("Using the standard audio jitter buffer on this aiortc version", RuntimeWarning)
        return None
    queue = receiver._RTCRtpReceiver__decoder_queue
    timestamps = receiver._RTCRtpReceiver__timestamp_mapper
    library = load_opus()
    decoder = OpusLossDecoder(library) if library is not None else None

    def release(packet):
        nonlocal decoder
        codec = receiver._RTCRtpReceiver__codecs.get(packet.payload_type)
        if codec is None or not packet._data:
            return
        pts = timestamps.map(packet.timestamp)
        track = receiver.track
        if decoder is not None and codec.name.lower() == "opus" and track is not None:
            try:
                for position, pcm in decoder.decode(packet._data, pts, packet.sequence_number, packet.ssrc):
                    frame = AudioFrame(format="s16", layout="mono", samples=len(pcm) // 2)
                    frame.planes[0].update(pcm)
                    frame.pts = position
                    frame.sample_rate = SAMPLE_RATE
                    frame.time_base = Fraction(1, SAMPLE_RATE)
                    track._queue.put_nowait(frame)
                return
            except RuntimeError:
                decoder.close()
                decoder = None
                warnings.warn("Opus recovery unavailable; using the standard decoder", RuntimeWarning)
        queue.put((codec, JitterFrame(data=packet._data, timestamp=pts)))

    buffer = RealtimeRtpBuffer(loop, release, decoder=decoder)
    receiver._RTCRtpReceiver__jitter_buffer = buffer
    return buffer


def offer_opus_recovery(offer):
    from aiortc import RTCSessionDescription
    from aiortc.rtcrtpparameters import RTCRtcpFeedback
    from aiortc.sdp import SessionDescription

    description = SessionDescription.parse(offer.sdp)
    for media in description.media:
        for codec in media.rtp.codecs:
            if codec.name.lower() == "opus":
                codec.parameters["useinbandfec"] = 1
                if not any(f.type == "nack" and not f.parameter for f in codec.rtcpFeedback):
                    codec.rtcpFeedback.append(RTCRtcpFeedback(type="nack"))
    return RTCSessionDescription(sdp=str(description), type=offer.type)


def enable_opus_retransmission(receiver, answer):
    from aiortc import __version__
    from aiortc.rtcrtpreceiver import NackGenerator
    from aiortc.sdp import SessionDescription

    if __version__ != "1.17.2" or not hasattr(receiver, "_RTCRtpReceiver__nack_generator"):
        return False
    description = SessionDescription.parse(answer.sdp)
    if any(f.type == "nack" and not f.parameter
           for media in description.media
           for codec in media.rtp.codecs if codec.name.lower() == "opus"
           for f in codec.rtcpFeedback):
        receiver._RTCRtpReceiver__nack_generator = NackGenerator()
        return True
    return False


class PcmConcealment:
    """Fill missing sample time using a fading piece of the preceding waveform."""

    def __init__(self, rate):
        self.rate = rate
        self.next_sample = None
        self.tail = array("h")

    def fill(self, first_sample, pcm):
        samples = array("h")
        samples.frombytes(pcm)
        missing = 0 if first_sample is None or self.next_sample is None else first_sample - self.next_sample
        self.next_sample = None if first_sample is None else first_sample + len(samples)
        if 0 < missing <= self.rate * 120 // 1000 and self.tail:
            pcm = self._conceal(missing, samples)
        self.tail = samples[-self.rate // 40:]
        return pcm

    def _conceal(self, missing, samples):
        # Choose a repeat length that best matches the last few milliseconds.
        # Use a short, coarse comparison to keep the receive loop responsive.
        tail = self.tail
        window = min(self.rate // 250, len(tail) // 3)
        shortest = max(1, min(self.rate // 400, len(tail) - window))
        longest = min(self.rate // 80, len(tail) - window)
        period = shortest
        best_error = float("inf")
        for candidate in range(shortest, longest + 1, 3):
            error = sum((tail[i] - tail[i - candidate]) ** 2 for i in range(-window, 0, 4))
            if error < best_error:
                best_error = error
                period = candidate
        waveform = tail[-period:]
        fade = self.rate * 35 // 1000
        ramp = min(self.rate // 250, len(samples))
        padded = array("h")
        # Ease into the substitute waveform to avoid a click at the splice.
        for i in range(missing):
            gain = max(0, fade - i) / fade
            sample = waveform[i % period]
            if i < ramp:
                sample = (tail[-1] * (ramp - i) + sample * i) / ramp
            padded.append(int(sample * gain))
        for i in range(ramp):
            phase = i / ramp
            gain = max(0, fade - missing - i) / fade
            samples[i] = int(waveform[(missing + i) % period] * gain * (1 - phase) + samples[i] * phase)
        return padded.tobytes() + samples.tobytes()
