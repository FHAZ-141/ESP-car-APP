#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""仓库规则检查（对应 开发规范.md §7 错误手册）。

每条规则都能机器验证，跑法：
    python scripts/check_repo_rules.py          # 人类可读
    python scripts/check_repo_rules.py --quiet  # 只输出 FAIL 行与总结（CI 用）

退出码：0 全过；1 有失败。
新规则编号与 §7 表格保持一致。
"""
from __future__ import annotations

import importlib.util
import re
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent

APP_TEST_DIRS = [REPO / "app" / "src" / "test", REPO / "app" / "src" / "androidTest"]
APP_MAIN = REPO / "app" / "src" / "main" / "java"
FW_SRC = REPO / "esp32s3_car_fw" / "src"

results: list[tuple[bool, str, str]] = []


def ok(rule: str, msg: str) -> None:
    results.append((True, rule, msg))


def bad(rule: str, msg: str) -> None:
    results.append((False, rule, msg))


def kotlin_files() -> list[Path]:
    out: list[Path] = []
    for d in APP_TEST_DIRS:
        if d.exists():
            out += [p for p in d.rglob("*.kt") if p.is_file()]
    return out


def read(p: Path) -> str:
    return p.read_text(encoding="utf-8", errors="replace")


def rel(p: Path) -> str:
    try:
        return str(p.relative_to(REPO)).replace("\\", "/")
    except ValueError:
        return str(p)


# ---------------------------------------------------------------- R1
def rule_r1_no_long_byte_literals() -> None:
    """测试代码禁止手写长二进制字面量（夹具必须是资源文件）。"""
    offenders = []
    for p in kotlin_files():
        src = read(p)
        for m in re.finditer(r"byteArrayOf\(", src):
            i = m.end()
            depth = 1
            while i < len(src) and depth:
                if src[i] == "(":
                    depth += 1
                elif src[i] == ")":
                    depth -= 1
                i += 1
            body = src[m.end(): i - 1]
            if body.count(",") + 1 > 16:
                line = src[: m.start()].count("\n") + 1
                offenders.append(f"{rel(p)}:{line}（{body.count(',') + 1} 个元素）")
    if offenders:
        bad("R1", "测试里出现长 byteArrayOf 字面量，请改用 resources/fixtures 文件：" + "; ".join(offenders[:5]))
    else:
        ok("R1", "测试代码无长二进制字面量")


# ---------------------------------------------------------------- R2
BANNED_TEST_TOKENS = ["MThd", "MTrk", "fun vlq", "buildManyNoteMidi"]


def strip_kotlin_noise(src: str) -> str:
    """去掉注释与字符串字面量，避免把「注释里提到 MTrk」误判为自建 SMF。"""
    src = re.sub(r"/\*.*?\*/", " ", src, flags=re.S)
    src = re.sub(r"//[^\n]*", " ", src)
    src = re.sub(r'"(?:\\.|[^"\\])*"', '""', src)
    src = re.sub(r"'(?:\\.|[^'\\])*'", "''", src)
    return src


def rule_r2_no_handmade_smf() -> None:
    """测试代码禁止自己拼 SMF / 实现 VLQ。"""
    offenders = []
    for p in kotlin_files():
        src = strip_kotlin_noise(read(p))
        for tok in BANNED_TEST_TOKENS:
            if tok in src:
                offenders.append(f"{rel(p)} 含 `{tok}`")
    if offenders:
        bad("R2", "测试代码不得自建 MIDI 结构，请用 fixtures：" + "; ".join(sorted(set(offenders))))
    else:
        ok("R2", "测试代码未自建 MIDI 结构")


# ---------------------------------------------------------------- R3
def rule_r3_fixtures_match_generator() -> None:
    """夹具必须与生成脚本产物、FIXTURES.sha256 完全一致。"""
    gen = REPO / "scripts" / "gen_midi_fixtures.py"
    if not gen.exists():
        bad("R3", "缺少 scripts/gen_midi_fixtures.py")
        return
    spec = importlib.util.spec_from_file_location("gen_midi_fixtures", gen)
    mod = importlib.util.module_from_spec(spec)  # type: ignore[arg-type]
    spec.loader.exec_module(mod)  # type: ignore[union-attr]
    fixture_dir = REPO / "app" / "src" / "test" / "resources" / "fixtures"
    stale = []
    for name, data in mod.FIXTURES.items():
        p = fixture_dir / name
        if not p.exists():
            stale.append(f"{name} 缺失")
        elif p.read_bytes() != data:
            stale.append(f"{name} 与脚本产物不一致")
    sha_file = fixture_dir / "FIXTURES.sha256"
    if not sha_file.exists() or sha_file.read_text(encoding="utf-8") != mod.render_sha_file():
        stale.append("FIXTURES.sha256 过期")
    if stale:
        bad("R3", "夹具校验失败（跑 python scripts/gen_midi_fixtures.py）：" + "; ".join(stale))
    else:
        ok("R3", f"夹具与生成脚本一致（{len(mod.FIXTURES)} 个文件）")


# ---------------------------------------------------------------- R4
def rule_r4_version_consistency() -> None:
    """固件版本与 App fallback 必须一致（契约测试的快速版）。"""
    hdr = REPO / "esp32s3_car_fw" / "include" / "car_config.h"
    gradle = REPO / "app" / "build.gradle.kts"
    if not hdr.exists() or not gradle.exists():
        bad("R4", "找不到版本定义文件")
        return
    h = read(hdr)
    m_ver = re.search(r'FW_VERSION_STR\s+"([^"]+)"', h)
    m_code = re.search(r"FW_VERSION_CODE\s+(\d+)", h)
    g = read(gradle)
    m_gver = re.search(r'versionName\s*=\s*System\.getenv\([^)]*\)\s*\?:\s*"([^"]+)"', g)
    m_gcode = re.search(r"versionCode\s*=\s*System\.getenv\([^)]*\)\s*\??\s*\.toIntOrNull\(\)\s*\?:\s*(\d+)", g)
    if not (m_ver and m_code):
        bad("R4", "car_config.h 里没找到 FW_VERSION_STR/FW_VERSION_CODE")
        return
    if not (m_gver and m_gcode):
        bad("R4", "App versionName/versionCode 兜底正则未命中，禁止视为通过")
        return
    problems = []
    if m_gver.group(1) != m_ver.group(1):
        problems.append(f"版本 固件={m_ver.group(1)} App={m_gver.group(1)}")
    if m_gcode.group(1) != m_code.group(1):
        problems.append(f"编码 固件={m_code.group(1)} App={m_gcode.group(1)}")
    if problems:
        bad("R4", "版本不一致：" + "; ".join(problems))
    else:
        ok("R4", f"版本一致 {m_ver.group(1)} / code {m_code.group(1)}")


# ---------------------------------------------------------------- R5
def rule_r5_no_arraydeque_to_byte_array() -> None:
    """ArrayDeque/Iterable 没有 toByteArray()，这类误用在 CI 才报，先静态拦住。"""
    pat = re.compile(r"ArrayDeque<[^>]*>\s*\(\s*\)\s*\.\s*toByteArray|ArrayDeque<[^>]*>\s*\(\s*\)\s*\.\s*toIntArray")
    offenders = []
    for base in (APP_MAIN, REPO / "app" / "src" / "test"):
        if base.exists():
            for p in base.rglob("*.kt"):
                src = read(p)
                for m in pat.finditer(src):
                    offenders.append(f"{rel(p)}:{src[: m.start()].count(chr(10)) + 1}")
    if offenders:
        bad("R5", "`ArrayDeque().toByteArray()` 不存在：" + ", ".join(offenders[:5]))
    else:
        ok("R5", "无 ArrayDeque.toByteArray 误用")


# ---------------------------------------------------------------- R6
def rule_r6_no_128_truncation() -> None:
    """歌曲路径禁止 take(128) 静默截断（B-002）；确需降级须标 `// R6-ALLOW`。"""
    offenders = []
    targets = [APP_MAIN / "com" / "esp32s3" / "car" / "audio",
               APP_MAIN / "com" / "esp32s3" / "car" / "MainActivity.kt"]
    files: list[Path] = []
    for t in targets:
        if t.is_dir():
            files += list(t.rglob("*.kt"))
        elif t.exists():
            files.append(t)
    for p in files:
        lines = read(p).splitlines()
        for i, line in enumerate(lines):
            if re.search(r"\.take\(\s*128\s*\)", line):
                window = "\n".join(lines[max(0, i - 2): i + 1])
                if "R6-ALLOW" not in window:
                    offenders.append(f"{rel(p)}:{i + 1}")
    if offenders:
        bad("R6", "歌曲路径出现 take(128) 静默截断：" + ", ".join(offenders))
    else:
        ok("R6", "歌曲路径无 take(128) 静默截断")


# ---------------------------------------------------------------- R7
CRITICAL_IO = re.compile(r"\b(printf|Serial\.(print|println|printf|write)|ESP_LOG[IWEDV])\b")


def rule_r7_no_io_in_critical_section() -> None:
    """临界区内禁止 IO（B-004：临界区 printf → abort）。逐行跟踪 enter/exit 深度。"""
    offenders = []
    if FW_SRC.exists():
        for p in FW_SRC.glob("*.cpp"):
            depth = 0
            in_block_comment = False
            for i, raw in enumerate(read(p).splitlines(), start=1):
                line = raw
                if in_block_comment:
                    end = line.find("*/")
                    if end == -1:
                        continue
                    line = line[end + 2:]
                    in_block_comment = False
                while "/*" in line:
                    start = line.find("/*")
                    end = line.find("*/", start + 2)
                    if end == -1:
                        line = line[:start]
                        in_block_comment = True
                        break
                    line = line[:start] + " " + line[end + 2:]
                line = re.sub(r"//.*", "", line)
                if re.search(r"\bportENTER_CRITICAL\s*\(", line):
                    depth += 1
                    continue
                if re.search(r"\bportEXIT_CRITICAL\s*\(", line):
                    depth = max(0, depth - 1)
                    continue
                if depth > 0:
                    m = CRITICAL_IO.search(line)
                    if m:
                        offenders.append(f"{rel(p)}:{i} `{m.group(1)}`")
    if offenders:
        bad("R7", "临界区内出现 IO 调用：" + "; ".join(offenders[:5]))
    else:
        ok("R7", "临界区内无 IO 调用")


# 历史泄露口令的探测串：运行期拼装，避免本文件自身命中 R8
LEAKED_AP_NEEDLE = "DevOnly" + "#2026"

PLACEHOLDER_SECRETS = {
    "changeme-8",
    "your-wifi-password",
    "000000",
}


def rule_r8_no_plaintext_credentials() -> None:
    """凭据不得以真实字面量出现在仓库（只允许占位符，真实值走 secrets.h / CI Secrets）。"""
    offenders: list[str] = []
    pat = re.compile(r'#define\s+(DEFAULT_AP_PASS|DEFAULT_PAIR_PIN)\s+"([^"]*)"')
    fw = REPO / "esp32s3_car_fw"
    targets = [fw / "include" / "car_config.h"]
    if (fw / "include").exists():
        targets += [p for p in (fw / "include").glob("*.h") if p.name in
                    {"secrets.h", "secrets.example.h", "car_secrets.h"}]
    for p in targets:
        if not p.exists() or p.name in {"secrets.example.h", "secrets.h", "car_secrets.h"}:
            continue
        for i, line in enumerate(read(p).splitlines(), 1):
            m = pat.search(line)
            if m and m.group(2) not in PLACEHOLDER_SECRETS:
                offenders.append(f"{rel(p)}:{i} {m.group(1)}")
    # 历史泄露的口令特征串不得再出现（占位符与 <REDACTED-ROTATE-ME> 除外）
    scan = [REPO / "docs", REPO / "app" / "src", fw / "include", fw / "src"]
    for d in scan:
        if not d.exists():
            continue
        for p in d.rglob("*"):
            if not p.is_file() or p.suffix not in {".md", ".h", ".cpp", ".kt"}:
                continue
            if p.name in {"secrets.h", "car_secrets.h"}:
                continue
            txt = read(p)
            if LEAKED_AP_NEEDLE in txt:
                offenders.append(rel(p))
    for p in REPO.glob("*.md"):
        if p.is_file() and LEAKED_AP_NEEDLE in read(p):
            offenders.append(rel(p))
    if offenders:
        bad("R8", "出现疑似明文凭据（应改为 secrets.h / CI Secrets）：" + "; ".join(offenders[:5]))
    else:
        ok("R8", "无明文凭据（只允许占位符）")


def rule_r9_palette_nvs_gate() -> None:
    """每灯效三色（lm_col）必须走独立落盘闸门。

    rc7~rc41 的坑：lm_col 与其它 uiCfg 共用 dirty 标志，「预览」（persist=false）
    只改 RAM 的草稿会被之后任意一次落盘顺带写进 NVS —— 用户没点保存，重启后
    却是预览色（rev-merge-app P1-1）。修复把三色落盘权收到 light_pal_persist::Gate。
    """
    noc = REPO / "esp32s3_car_fw" / "src" / "net_ota.cpp"
    hdr = REPO / "esp32s3_car_fw" / "include" / "light_pal_persist.h"
    problems: list[str] = []
    if not hdr.exists():
        problems.append("缺少 include/light_pal_persist.h")
    if not noc.exists():
        problems.append("缺少 src/net_ota.cpp")
    else:
        lines = read(noc).splitlines()
        gate = [i for i, l in enumerate(lines) if "light_pal_persist::takeDirty(s_palGate)" in l]
        put = [i for i, l in enumerate(lines) if 'putBytes("lm_col"' in l]
        mark = [i for i, l in enumerate(lines) if "light_pal_persist::markDirty(s_palGate)" in l]
        if not gate:
            problems.append("saveUiCfgToNvs 未用 takeDirty(s_palGate) 守 lm_col")
        if not put:
            problems.append("找不到 lm_col 写入点")
        elif gate and min(put) < min(gate):
            problems.append("lm_col 写入出现在闸门之前（会被无条件落盘）")
        if not mark:
            problems.append("set_light_pal(persist=true) 未 markDirty(s_palGate)")
        elif gate and min(mark) < min(gate):
            problems.append("markDirty 出现在闸门定义之前（疑似放错文件/放错位置）")
    if problems:
        bad("R9", "灯效三色落盘闸门失效：" + "；".join(problems))
    else:
        ok("R9", "lm_col 由独立闸门守卫（预览不落盘）")


RULES = [
    rule_r1_no_long_byte_literals,
    rule_r2_no_handmade_smf,
    rule_r3_fixtures_match_generator,
    rule_r4_version_consistency,
    rule_r5_no_arraydeque_to_byte_array,
    rule_r6_no_128_truncation,
    rule_r7_no_io_in_critical_section,
    rule_r8_no_plaintext_credentials,
    rule_r9_palette_nvs_gate,
]


def main(argv: list[str]) -> int:
    quiet = "--quiet" in argv
    for rule in RULES:
        try:
            rule()
        except Exception as exc:  # 规则自身出错也要报，不能静默通过
            bad(rule.__name__, f"规则执行异常：{exc!r}")
    failed = [r for r in results if not r[0]]
    if not quiet:
        for good, rule, msg in results:
            print(f"{'PASS' if good else 'FAIL'}  {rule:22s} {msg}")
    else:
        for _, rule, msg in failed:
            print(f"FAIL  {rule:22s} {msg}")
    print(f"\n{len(results) - len(failed)}/{len(results)} 规则通过")
    if failed:
        print("规则失败。修完再推 CI（见 开发规范.md §2）")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
