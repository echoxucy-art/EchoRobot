#!/usr/bin/env python3
"""Copy the pinned Mandarin acoustic model and synthesize the public build's audio clips."""

import gzip
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path


PHRASES = {
    "hello": "你好",
    "smile": "笑一个",
    "photo": "拍张照",
    "rear": "打开后摄",
    "sleep": "晚安",
    "wake": "醒一醒",
    "game": "玩游戏",
}
REPLIES = {
    "hello": "嗨，我是爱可。",
    "smile": "嘿嘿！",
    "photo": "拍好啦！",
    "sleep": "晚安，明天见。",
    "wake": "我醒啦！",
}
PRONUNCIATIONS = {("hello", 0): "n i2", ("smile", 1): "ii i2", ("wake", 1): "ii i5"}


def synthesize(text, temp, destination, speed):
    subprocess.run(["espeak-ng", "-v", "cmn", "-s", str(speed), "-w", str(temp), text], check=True)
    subprocess.run([
        "ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-y", "-i", str(temp),
        "-ar", "22050", "-ac", "1", "-af", "highpass=f=120,volume=1.2", "-b:a", "56k", str(destination),
    ], check=True)


def build(model, assets, decoder_license):
    speech = assets / "speech"
    speech.mkdir(parents=True, exist_ok=True)
    shutil.copytree(model / "acoustic_model", speech / "acoustic", dirs_exist_ok=True)
    characters = set("".join(PHRASES.values()))
    pronunciations = {}
    with gzip.open(model / "base_dictionary.txt.gz", "rt", encoding="utf-8") as dictionary:
        for line in dictionary:
            word, _, phones = line.strip().partition(" ")
            if word in characters:
                pronunciations[word] = phones
    with (speech / "words.dict").open("w", encoding="ascii") as dictionary:
        for keyword, phrase in PHRASES.items():
            phones = " ".join(PRONUNCIATIONS.get((keyword, i), pronunciations[word]) for i, word in enumerate(phrase))
            dictionary.write(f"{keyword} {phones}\n")
    limits = {"hello": "1e-24", "smile": "1e-22", "photo": "1e-22", "rear": "1e-26", "sleep": "1e-23",
              "wake": "1e-30", "game": "1e-28"}
    (speech / "commands.kws").write_text(
        "".join(f"{keyword} /{limits[keyword]}/\n" for keyword in PHRASES), encoding="ascii",
    )
    (speech / "recheck.kws").write_text("rear /1e-24/\nwake /1e-30/\ngame /1e-28/\n", encoding="ascii")
    notices = assets / "licenses"
    notices.mkdir(exist_ok=True)
    shutil.copyfile(model / "LICENSE", notices / "mandarin.txt")
    shutil.copyfile(model / "SOURCE", notices / "mandarin-source.txt")
    shutil.copyfile(decoder_license, notices / "pocketsphinx.txt")
    audio = assets / "audio"
    audio.mkdir(exist_ok=True)
    raw = Path(__file__).resolve().parent / "res" / "raw"
    raw.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as temporary:
        temp = Path(temporary) / "clip.wav"
        for key, text in REPLIES.items():
            synthesize(text, temp, audio / f"{key}.mp3", 153)
        synthesize("你好，我在。", temp, raw / "codex_wake.mp3", 153)
        synthesize("你好，我是爱可。这是一段用来检查音量和播放效果的普通话测试。", temp,
                   raw / "dock_voice_test.mp3", 153)


if __name__ == "__main__":
    build(*(Path(argument) for argument in sys.argv[1:4]))
