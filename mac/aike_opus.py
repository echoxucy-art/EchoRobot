"""Decode Opus packets with the codec's packet-loss recovery."""

import ctypes
from ctypes.util import find_library
from pathlib import Path


SAMPLE_RATE = 48000
MAX_PACKET_SAMPLES = SAMPLE_RATE * 120 // 1000
MIN_FRAME_SAMPLES = SAMPLE_RATE // 400


def load_opus():
    import av

    bundled = Path(av.__file__).parent / ".dylibs/libopus.0.dylib"
    for candidate in (bundled, find_library("opus"), "/opt/homebrew/lib/libopus.dylib",
                      "/usr/local/lib/libopus.dylib"):
        if not candidate:
            continue
        try:
            return ctypes.CDLL(str(candidate))
        except OSError:
            continue
    return None


class OpusLossDecoder:
    def __init__(self, library):
        self.library = library
        library.opus_decoder_create.argtypes = [ctypes.c_int32, ctypes.c_int, ctypes.POINTER(ctypes.c_int)]
        library.opus_decoder_create.restype = ctypes.c_void_p
        library.opus_decoder_destroy.argtypes = [ctypes.c_void_p]
        library.opus_decoder_destroy.restype = None
        library.opus_decode.argtypes = [
            ctypes.c_void_p, ctypes.c_char_p, ctypes.c_int32,
            ctypes.POINTER(ctypes.c_int16), ctypes.c_int, ctypes.c_int,
        ]
        library.opus_decode.restype = ctypes.c_int
        self.decoder = None
        self.samples = (ctypes.c_int16 * MAX_PACKET_SAMPLES)()
        self.source = None
        self.expected_pts = self.previous_sequence = None
        self.packet_samples = SAMPLE_RATE // 50
        self.recovered_samples = 0

    def close(self):
        if self.decoder:
            self.library.opus_decoder_destroy(self.decoder)
            self.decoder = None

    def decode(self, payload, pts, sequence, source):
        if self.decoder is None or source != self.source:
            self.close()
            error = ctypes.c_int()
            self.decoder = self.library.opus_decoder_create(SAMPLE_RATE, 1, ctypes.byref(error))
            if not self.decoder or error.value != 0:
                self.close()
                raise RuntimeError("Opus decoder unavailable")
            self.source = source
            self.expected_pts = self.previous_sequence = None
            self.packet_samples = SAMPLE_RATE // 50

        missing = 0 if self.expected_pts is None else pts - self.expected_pts
        skipped = 0 if self.previous_sequence is None else (sequence - self.previous_sequence - 1) & 0xffff
        if 0 < skipped < 0x8000 and 0 < missing <= MAX_PACKET_SAMPLES and missing % MIN_FRAME_SAMPLES == 0:
            position = self.expected_pts
            while missing:
                frame_size = min(missing, self.packet_samples)
                # Only the last missing frame can use the following packet's FEC.
                # libopus uses packet-loss concealment if that packet has no FEC.
                use_fec = frame_size == missing and frame_size == self.packet_samples
                pcm = self._decode(payload if use_fec else None, frame_size, use_fec)
                if len(pcm) != frame_size * 2:
                    pcm = bytes(frame_size * 2)
                yield position, pcm
                self.recovered_samples += frame_size
                position += frame_size
                missing -= frame_size

        pcm = self._decode(payload, MAX_PACKET_SAMPLES)
        if pcm:
            self.previous_sequence = sequence
            self.packet_samples = len(pcm) // 2
            self.expected_pts = pts + self.packet_samples
            yield pts, pcm

    def _decode(self, payload, frame_size, fec=False):
        count = self.library.opus_decode(
            self.decoder, payload, len(payload) if payload else 0, self.samples, frame_size, int(fec)
        )
        return ctypes.string_at(self.samples, count * 2) if count > 0 else b""
