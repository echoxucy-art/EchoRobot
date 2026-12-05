"""Keep short Opus packet gaps from starving realtime voice playback."""
from array import array
import warnings


class RealtimeRtpBuffer:
    """Reorder complete audio packets until the missing packet's deadline."""

    def __init__(self, loop, release, wait=.045):
        self.loop = loop
        self.release = release
        self.wait = wait
        self.expected = None
        self.source = None
        self.pending = {}
        self.deadline = None

    def add(self, packet, retransmitted=False):
        sequence = packet.sequence_number
        if self.source != packet.ssrc:
            self.close()
            self.source = packet.ssrc
            self.expected = sequence
        ahead = (sequence - self.expected) & 0xffff
        if ahead < 0x8000:
            self.pending[sequence] = packet
            self._release_ready()
            if self.pending and self.deadline is None:
                self.deadline = self.loop.call_later(self.wait, self._skip)
        # This buffer hands packets to the decoder through release, including on timeout.
        return False, []

    def _release_ready(self):
        while self.expected in self.pending:
            self.release(self.pending.pop(self.expected))
            self.expected = (self.expected + 1) & 0xffff
        if not self.pending and self.deadline is not None:
            self.deadline.cancel()
            self.deadline = None

    def _skip(self):
        self.deadline = None
        # All packets already waiting have reached their playout deadline. Skip
        # every hole in this batch so consecutive losses do not stack up delays.
        ordered = sorted(self.pending, key=lambda seq: (seq - self.expected) & 0xffff)
        for sequence in ordered:
            self.release(self.pending.pop(sequence))
        self.expected = (ordered[-1] + 1) & 0xffff

    def close(self):
        if self.deadline is not None:
            self.deadline.cancel()
            self.deadline = None
        self.pending.clear()


def tune_realtime_receiver(receiver, loop):
    from aiortc import __version__
    from aiortc.jitterbuffer import JitterFrame

    # aiortc 1.17.2 exposes no audio reordering configuration. Keep this
    # integration local to the single voice receiver and reuse its decoder.
    prefix = "_RTCRtpReceiver__"
    attributes = ("jitter_buffer", "codecs", "decoder_queue", "timestamp_mapper")
    if __version__ != "1.17.2" or not all(hasattr(receiver, prefix + name) for name in attributes):
        warnings.warn("Using the standard audio jitter buffer on this aiortc version", RuntimeWarning)
        return None
    queue = receiver._RTCRtpReceiver__decoder_queue
    timestamps = receiver._RTCRtpReceiver__timestamp_mapper

    def release(packet):
        codec = receiver._RTCRtpReceiver__codecs.get(packet.payload_type)
        if codec is not None and packet._data:
            frame = JitterFrame(data=packet._data, timestamp=timestamps.map(packet.timestamp))
            queue.put((codec, frame))

    buffer = RealtimeRtpBuffer(loop, release)
    receiver._RTCRtpReceiver__jitter_buffer = buffer
    return buffer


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
