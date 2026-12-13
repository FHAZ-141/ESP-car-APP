#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成 App 单测用的 MIDI 夹具（唯一真源）。

规范依据：仓库根 `开发规范.md` §5「测试夹具」
  - 二进制夹具（.mid/.bin/…)必须**提交到** app/src/test/resources/fixtures/
  - 夹具只能由本脚本生成，且本脚本提交在 scripts/ 下
  - 测试代码不得手写二进制字面量、不得在测试里自己拼 SMF
  - 任何夹具改动都要跑本脚本 + 更新 FIXTURES.sha256

用法：
  python scripts/gen_midi_fixtures.py          # 重新生成并打印 sha256
  python scripts/gen_midi_fixtures.py --check  # 只校验（CI 用），不一致则退出码 1
"""
from __future__ import annotations

import hashlib
import struct
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
OUT_DIR = REPO / "app" / "src" / "test" / "resources" / "fixtures"
SHA_FILE = OUT_DIR / "FIXTURES.sha256"

DIVISION = 480          # ticks per quarter note
TEMPO_US = 500_000      # 120 BPM


def vlq(n: int) -> bytes:
    """MIDI variable-length quantity."""
    out = [n & 0x7F]
    n >>= 7
    while n:
        out.insert(0, (n & 0x7F) | 0x80)
        n >>= 7
    return bytes(out)


def ticks(ms: int) -> int:
    return round(ms * 1000.0 * DIVISION / TEMPO_US)


def note_track(name: str, notes: list[tuple[int, int]]) -> bytes:
    """一条音符轨：轨名 meta → (note on, note off)… → end-of-track。"""
    nb = name.encode("ascii")
    body = vlq(0) + b"\xFF\x03" + vlq(len(nb)) + nb          # track name meta
    for pitch, ms in notes:
        body += vlq(0) + bytes([0x90, pitch, 100]) + vlq(ticks(ms)) + bytes([0x80, pitch, 0])
    body += vlq(0) + b"\xFF\x2F\x00"
    return b"MTrk" + struct.pack(">I", len(body)) + body


def empty_track(name: str = "tempo") -> bytes:
    nb = name.encode("ascii")
    body = vlq(0) + b"\xFF\x03" + vlq(len(nb)) + nb + vlq(0) + b"\xFF\x2F\x00"
    return b"MTrk" + struct.pack(">I", len(body)) + body


def smf(tracks: list[bytes]) -> bytes:
    header = b"MThd" + struct.pack(">IHHH", 6, 1, len(tracks), DIVISION)
    return header + b"".join(tracks)


def build_five_tracks() -> bytes:
    """5 轨：空 tempo 轨在**最前**（B-001 的错位触发条件）+ 4 条可辨识音符轨。"""
    return smf([
        empty_track("tempo"),
        note_track("A-long", [(69, 1500), (76, 300)]),   # 440Hz 长音 + 659Hz
        note_track("B-two", [(69, 150), (72, 150)]),     # 440 + 523
        note_track("C-one", [(55, 1200)]),               # 196Hz
        note_track("D-three", [(81, 150), (79, 150), (76, 150)]),  # 880/784/659
    ])


def build_many_notes(n: int = 300) -> bytes:
    """1 空轨 + 1 条 n 音轨，每音 120ms（=115 tick，单字节 delta）。"""
    return smf([empty_track("tempo"), note_track("many%d" % n, [(60 + i % 12, 120) for i in range(n)])])


FIXTURES = {
    "five_tracks.mid": build_five_tracks(),
    "many300.mid": build_many_notes(300),
}


def sha256_of(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def render_sha_file() -> str:
    lines = [f"{sha256_of(v)}  {k}" for k, v in sorted(FIXTURES.items())]
    return "\n".join(lines) + "\n"


def main(argv: list[str]) -> int:
    check = "--check" in argv
    OUT_DIR.mkdir(parents=True, exist_ok=True)

    if check:
        bad = 0
        for name, data in FIXTURES.items():
            p = OUT_DIR / name
            if not p.exists():
                print(f"MISSING {name}")
                bad += 1
                continue
            if p.read_bytes() != data:
                print(f"STALE   {name}（与脚本产物不一致，请重跑 gen_midi_fixtures.py）")
                bad += 1
        if not SHA_FILE.exists() or SHA_FILE.read_text(encoding="utf-8") != render_sha_file():
            print("STALE   FIXTURES.sha256")
            bad += 1
        if bad:
            return 1
        print("fixtures OK")
        return 0

    for name, data in FIXTURES.items():
        (OUT_DIR / name).write_bytes(data)
        print(f"wrote {name:16s} {len(data):5d} B  sha256={sha256_of(data)[:16]}…")
    SHA_FILE.write_text(render_sha_file(), encoding="utf-8")
    print(f"wrote FIXTURES.sha256")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
