"""App <-> Firmware 契约测试（v2.3.0 / 批次 5 修订）

历史版本把 ROOT_APP 指向 `e:\\Deepseek Workspace\\esp32s3_car_android_v2.0`、
ROOT_FW_WS 指向 `e:\\Deepseek Workspace\\esp32s3_car_fw_v1.6`，并在三棵树之间做
逐字节 parity。现在唯一工作树是 `E:\\esp32s3_car_fw_v1.6`（App + 固件同仓），
旧路径既不存在也在改造中，因此本版：
  1. 只以单仓为根做存在性 / 冲突副本检查；
  2. 保留全部 App<->FW 协议契约检查；
  3. 新增批次 5 的灯效持久化边界契约：
     - 切换驾驶模式（MainActivity 的 onSelectMode 回调）不得发出会写 NVS 的 set_light；
     - 灯效页必须保留"安全覆盖中·设定保留"的只读提示；
     - 文档不得再写 "LOCKED 仍保留 L0 预览"、mode 必须是 0..11。

用法：python scripts/test_app_fw_contract.py
退出码 0 = 全通过；1 = 有失败项（会逐条列出）。
"""

import os
import re
import sys

# 仓库根 = 本脚本所在 scripts/ 的上一级（Windows 本地与 GitHub Actions 的 Linux runner 通用）
ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))

# 脚本内大量使用 r'app\src\main' 这类 Windows 风格相对路径；在 Linux runner 上
# 反斜杠不是分隔符，会导致文件找不到。统一在 join 结果上做斜杠归一。
_join_raw = os.path.join


def _join(*parts):
    return _join_raw(*parts).replace('\\', '/')


os.path.join = _join

ROOT_FW = os.path.join(ROOT, 'esp32s3_car_fw')
APP_MAIN = os.path.join(ROOT, r'app\src\main')
KT = os.path.join(APP_MAIN, r'java\com\esp32s3\car')

failures = []


def check(cond, msg):
    if cond:
        print('[PASS] %s' % msg)
    else:
        print('[FAIL] %s' % msg)
        failures.append(msg)


def read(path):
    with open(path, encoding='utf-8') as f:
        return f.read()


def strip_comments(src):
    """去掉 // 行注释与 /* */ 块注释，避免注释里的字样造成误判。"""
    out = []
    i, n = 0, len(src)
    while i < n:
        if src.startswith('//', i):
            j = src.find('\n', i)
            i = n if j < 0 else j
        elif src.startswith('/*', i):
            j = src.find('*/', i + 2)
            i = n if j < 0 else j + 2
        else:
            out.append(src[i])
            i += 1
    return ''.join(out)


def extract_block(src, marker):
    """从 marker 处开始，按花括号配平截取一个 {} 块（含花括号）。找不到返回 ''。"""
    i = src.find(marker)
    if i < 0:
        return ''
    j = src.find('{', i)
    if j < 0:
        return ''
    depth = 0
    for k in range(j, len(src)):
        ch = src[k]
        if ch == '{':
            depth += 1
        elif ch == '}':
            depth -= 1
            if depth == 0:
                return src[j:k + 1]
    return ''


# ---------------------------------------------------------------- 1. 单仓完整性
fw_files = [
    r'include\car_config.h', r'include\car_protocol.h', r'include\car_state.h',
    r'include\hw_drivers.h', r'include\lighting_engine.h', r'include\lighting_matrix.h',
    r'include\macro_controller.h', r'include\net_ota.h', r'include\udp_crypto.h',
    r'src\main.cpp', r'src\hw_drivers.cpp', r'src\motion_control.cpp',
    r'src\macro_controller.cpp', r'src\udp_crypto.cpp', r'src\lighting_engine.cpp',
    r'src\lighting_matrix.cpp', r'src\net_ota.cpp',
]
conflicts = []
for rel in fw_files:
    p = os.path.join(ROOT_FW, rel)
    check(os.path.exists(p), 'FW file exists: %s' % rel)
    d = os.path.dirname(p)
    for name in os.listdir(d):
        if '.conflict' in name.lower():
            conflicts.append(os.path.join(d, name))
check(not conflicts, 'FW tree has no *.conflict* leftovers %s' % (conflicts or ''))

# ---------------------------------------------------------------- 2. App 文件
required_app_files = [
    os.path.join(APP_MAIN, 'AndroidManifest.xml'),
    os.path.join(APP_MAIN, r'res\mipmap-anydpi-v26\ic_launcher.xml'),
    os.path.join(APP_MAIN, r'res\mipmap-xxxhdpi\ic_launcher.png'),
    os.path.join(APP_MAIN, r'res\xml\file_paths.xml'),
    os.path.join(KT, 'MainActivity.kt'),
    os.path.join(KT, r'protocol\CarProtocolConfig.kt'),
    os.path.join(KT, r'protocol\CarNetworkClient.kt'),
    os.path.join(KT, r'protocol\UdpDriveCodec.kt'),
    os.path.join(KT, r'protocol\MatrixPresets.kt'),
    os.path.join(KT, r'protocol\AppUpdateManager.kt'),
    os.path.join(KT, r'input\GamepadController.kt'),
    os.path.join(KT, r'ui\CockpitTheme.kt'),
    os.path.join(KT, r'ui\CockpitScreen.kt'),
    os.path.join(KT, r'ui\CockpitDrawer.kt'),
    os.path.join(KT, r'ui\UnlockGate.kt'),
]
for f in required_app_files:
    check(os.path.exists(f), 'App file exists: %s' % os.path.relpath(f, ROOT))

net_kt = read(os.path.join(KT, r'protocol\CarNetworkClient.kt'))
cfg_kt = read(os.path.join(KT, r'protocol\CarProtocolConfig.kt'))
main_kt = read(os.path.join(KT, 'MainActivity.kt'))
screen_kt = read(os.path.join(KT, r'ui\CockpitScreen.kt'))
drawer_kt = read(os.path.join(KT, r'ui\CockpitDrawer.kt'))
gate_kt = read(os.path.join(KT, r'ui\UnlockGate.kt'))
manifest_xml = read(os.path.join(APP_MAIN, 'AndroidManifest.xml'))
net_cpp = read(os.path.join(ROOT_FW, r'src\net_ota.cpp'))

# ---------------------------------------------------------------- 3. 协议契约
for cmd in ['set_light', 'set_matrix', 'set_torque_bias', 'headless_zero', 'buzzer',
            'buzzer_seq', 'set_fan', 'gyro_cal', 'set_cred', 'req_ota',
            'unlock_progress', 'set_mode_light']:
    check((('"%s"' % cmd) in net_kt) and (('"%s"' % cmd) in net_cpp),
          'WS command parity: %s' % cmd)

check('TARGET_UI_FPS = 120f' in cfg_kt and 'requestHighRefreshRate120Hz' in main_kt,
      '120fps refresh lock configured')
check('withFrameNanos' in screen_kt and 'TELEMETRY_SMOOTH_RATE' in screen_kt,
      '120fps VSYNC telemetry interpolation')
check('android:icon="@mipmap/ic_launcher"' in manifest_xml,
      'App icon wired in AndroidManifest.xml')
check('BatteryHudPill' in screen_kt and 'HandbrakeHoldButton' in screen_kt,
      '4-bar battery icon & drift handbrake present')
check('TriZoneLedPreview' in drawer_kt and 'onMatrixToggleCell' in drawer_kt,
      'Tri-zone LED preview & 4x18 hand-draw matrix present')
check('onUpdateCredentials' in drawer_kt and 'onPlayBuzzerSeq' in drawer_kt,
      'set_cred & custom buzzer_seq UI present')

# ---------------------------------------------------------------- 4. 批次 5：灯效持久化边界
mode_block = extract_block(main_kt, 'onSelectMode = {')
check(bool(mode_block), 'MainActivity.onSelectMode callback located')
if mode_block:
    mode_code = strip_comments(mode_block)
    # 批次 8：允许调用会话主题助手（内部 persist=false），但绝不允许在切模式时持久化
    check('persist = true' not in mode_code,
          'onSelectMode must never send persist = true')
    check('markUiCfgDirty' not in mode_code,
          'onSelectMode must not mark UI cfg dirty')
    if 'sendLight(' in mode_code:
        check('persist = false' in mode_code,
              'in-onSelectMode sendLight must be session-only (persist = false)')

# B-003 A+C：灯效的唯一来源是车端「模式绑定灯效」，App 切模式不下发灯效、只回读 cfg
check('SESSION_LIGHT_THEME_ENABLED' not in main_kt,
      'app no longer carries a session light theme (car owns lighting)')
check('applySessionLightingFor' not in main_kt,
      'app never pushes a light effect when the drive mode changes')
check('fun syncLightFromCar' in main_kt and 'network.requestConfig()' in main_kt,
      'app re-reads car cfg after a drive-mode switch')
check('fun applyRecommendedLighting' in main_kt and 'onApplyRecommendedLighting' in drawer_kt,
      'explicit "apply recommended lighting" button wired end to end')
check('fun saveLightingAsDefault' in main_kt and 'onSaveLightingAsDefault' in drawer_kt,
      'explicit "save as default" button wired end to end')
check('persist = true' in main_kt and 'put("persist"' in net_kt,
      'explicit persistence path uses persist = true and is serialized')

check('安全覆盖中' in drawer_kt,
      'Lighting tab keeps the read-only "安全覆盖中·设定保留" hint')
check('safetyState = telemetry.safetyState' in drawer_kt,
      'Lighting tab receives safetyState for the override hint')

# 锁车/故障覆盖的灯语常量：固件侧必须仍是 45 上限 + 2Hz 故障闪，没有被"优化"掉
le_cpp = read(os.path.join(ROOT_FW, r'src\lighting_engine.cpp'))
check('LOCK_AMBIENT_MAX_BRIGHT' in le_cpp and '45' in le_cpp,
      'Firmware keeps L5b brightness cap (45)')
check('applyFaultStrobe' in le_cpp and '2.0f' in le_cpp,
      'Firmware keeps L7 2Hz fault strobe')
check('applyHandbrakeOverlay' in le_cpp and 'brakeRaw' in le_cpp,
      'Firmware has L4b real brake / handbrake overlay (批次 7)')

# 解锁门闩：遥测过期不得短按解锁（批次 2 契约，防止回退）
check('WAIT_TELEMETRY' in gate_kt and 'UNLOCK_LONG_PRESS_MS' in gate_kt,
      'UnlockGate keeps WAIT_TELEMETRY branch and the unified long-press constant')

# 文档不得再写已被推翻的说法
doc = read(os.path.join(ROOT, r'docs\CAR_INTERFACE_AND_FEATURES.md'))
check('LOCKED 仍保留 L0 预览' not in doc,
      'Doc no longer claims LOCKED keeps L0 preview')
check('`0..11`' in doc or '0..11' in doc, 'Doc states set_light.mode is 0..11')
check('L4b' in doc, 'Doc documents L4b real brake/handbrake layer')

# 批次 9：set_light.persist 三态（会话主题不写 NVS）+ 版本门控
fw_net = read(os.path.join(ROOT_FW, r'src\net_ota.cpp'))
fw_cfg = read(os.path.join(ROOT_FW, r'include\car_config.h'))
check('lightPersistRequested' in fw_net and 'lightCfgToSave' in fw_net,
      'firmware set_light honours persist via light_persist helpers')
check('lightSession' in fw_net,
      'firmware exposes read-only lightSession flag in cfg json')
check(os.path.exists(os.path.join(ROOT_FW, r'include\light_persist.h')),
      'firmware keeps host-testable light_persist.h')
# 版本号改成正则从 car_config.h 读取，避免每次升版都要改测试（v2.3.2-rc3 起）
_fw_code_m = re.search(r'#define\s+FW_VERSION_CODE\s+(\d+)U', fw_cfg)
_fw_str_m = re.search(r'#define\s+FW_VERSION_STR\s+"([^"]+)"', fw_cfg)
check(_fw_code_m is not None and int(_fw_code_m.group(1)) >= 232,
      'firmware version code advanced past 231 (rc2 fixes and later)')
check(_fw_str_m is not None and _fw_str_m.group(1).startswith(('2.3.', '3.')),
      'firmware version string follows 2.3.x/3.x alongside the code')
check('netOtaApplyModeLight' in fw_net and 'mode-bind apply' in fw_net,
      'firmware still owns mode-bind light application (App defers to it)')
check('persist' in doc, 'Doc documents set_light.persist contract')

# 批次 10：出包口径（正式包 + 版本兜底 + CI 最低码）
app_gradle = strip_comments(read(os.path.join(ROOT, r'app\build.gradle.kts')))
check('applicationId = "com.esp32s3.car"' in app_gradle,
      'app ships as the official package com.esp32s3.car (not the experimental com.esp32car.rc)')
check(('?: %s' % (_fw_code_m.group(1) if _fw_code_m else '')) in app_gradle
      and ('"%s"' % (_fw_str_m.group(1) if _fw_str_m else '')) in app_gradle,
      'app versionCode/versionName fallbacks track firmware code/string')
rel_yml = read(os.path.join(ROOT, r'.github\workflows\release.yml'))
_floor_m = re.search(r"PUBLISHED_FW_CODE_FLOOR:\s*'(\d+)'", rel_yml)
_min_m = re.search(r'FW_MIN_CODE=(\d+)', rel_yml)
_floor_v = int(_floor_m.group(1)) if _floor_m else -1
_min_v = int(_min_m.group(1)) if _min_m else -1
fw_code = int(_fw_code_m.group(1)) if _fw_code_m else 0
check(_floor_m is not None and _min_m is not None
      and 0 < _floor_v <= _min_v <= fw_code,
      'release 0 < floor(%d) <= min_code(%d) <= fw_code(%d)（动态断言，不许硬编码旧值）'
      % (_floor_v, _min_v, fw_code))
check('test_app_fw_contract.py' in rel_yml,
      'release workflow runs this contract gate before building')

# 批次 11（v2.3.1）：全解锁长按 + 车灯进度 + 模式灯效双端绑定
check('UNLOCK_LONG_PRESS_MS' in gate_kt and 'LONG_PRESS' in gate_kt,
      'v2.3.1: every unlock path is long-press only')
check('UnlockGate.SHORT' not in screen_kt and 'UnlockGate.SHORT' not in main_kt,
      'v2.3.1: no short-press unlock branch left (SHORT enum removed)')
check('sendUnlockProgress' in net_kt and 'unlock_progress' in net_cpp,
      'unlock progress streamed from app to firmware')
check('onUnlockProgress' in screen_kt and 'onUnlockProgress' in main_kt,
      'unlock progress wired screen -> activity -> network')
check('lightingSetUnlockProgress' in le_cpp and 'UNLOCK_PROGRESS_HOLD_SEC' in le_cpp,
      'firmware renders unlock progress on the underglow bars')
check('UNDERGLOW_FLIP_RIGHT' in le_cpp,
      'firmware has an explicit right underglow flip switch (排线方向差异)')
check('sendModeLightBinds' in net_kt and 'set_mode_light' in net_cpp,
      'mode -> light binding command wired end to end')
check('md_light' in net_cpp and 'modeLight' in net_cpp,
      'firmware persists mode->light bindings in NVS and echoes them in cfg')
check('netOtaNoteActiveMode' in net_cpp and 'netOtaNoteActiveMode' in read(os.path.join(ROOT_FW, r'src\main.cpp')),
      'firmware auto-applies the bound light when drive mode changes')
check('modeLightBinds' in drawer_kt and 'onBindModeLight' in drawer_kt,
      'drawer exposes per-mode light binding UI')
check('mode_light_binds' in main_kt and 'SharedPreferences' in main_kt,
      'app keeps its own copy of the bindings (dual-side save)')

# 批次 12（v2.3.1）：歌曲导入（简谱 / MIDI）+ 流式蜂鸣器
audio_dir = os.path.join(KT, 'audio')
midi_kt = read(os.path.join(audio_dir, 'MidiParser.kt'))
textp_kt = read(os.path.join(audio_dir, 'BuzzerTextParser.kt'))
preview_kt = read(os.path.join(audio_dir, 'BuzzerPreview.kt'))
fw_hw = read(os.path.join(ROOT_FW, r'src\hw_drivers.cpp'))
fw_hw_h = read(os.path.join(ROOT_FW, r'include\hw_drivers.h'))
fw_main = read(os.path.join(ROOT_FW, r'src\main.cpp'))
check('BUZZER_STREAM_CAP' in fw_cfg and 'BUZZER_STREAM_APPEND' in fw_cfg,
      'firmware defines buzzer stream buffer / batch limits')
check('buzzer_stream_begin' in net_cpp and 'buzzer_stream_append' in net_cpp
      and 'buzzer_stream_end' in net_cpp and 'buzzer_stream_abort' in net_cpp
      and 'buzzer_stream_flush' in net_cpp,
      'firmware implements all six buzzer_stream_* commands')
check('hwBuzzerStreamAppend' in fw_hw and 'hwBuzzerStreamCredit' in fw_hw,
      'firmware stream ring buffer tracks credit/played')
check('hwBuzzerEmergencySilence' in fw_hw_h and 'hwBuzzerEmergencySilence' in fw_main,
      'firmware silences the buzzer immediately on ESTOP')
check('\\"code\\":8' in net_cpp,
      'firmware answers unknown WS commands with err code 8 (app feature detection)')
# 2026-12-10 评审修正（antigravity bot 4 条「必须改」）
check('streamAccepted' in net_cpp,
      'firmware tracks accepted note count so replayed append(off) is idempotent')
check('buzzer_stream_begin\\",\\"code\\":5' in net_cpp,
      'firmware rejects a second begin while a stream is live (err 5)')
check('arr.size() > BUZZER_STREAM_APPEND' in net_cpp,
      'firmware rejects an oversized append batch instead of silently truncating it')
# 2026-12-10 第二轮评审修正：三条会话失效路径都必须收敛到 abortBuzzerStreamInternal()
check('void abortBuzzerStreamInternal()' in net_cpp,
      'firmware funnels every session-invalidating path through abortBuzzerStreamInternal()')
check(net_cpp.count('abortBuzzerStreamInternal();') >= 4,
      'firmware aborts the buzzer stream on WS disconnect, takeover and MAC flood')
check('if (num == sessionClientNum && num != SESSION_CLIENT_NONE) {' in net_cpp,
      'firmware abort on disconnect no longer requires sessionActive (MAC flood clears it first)')
check('SESSION_CLIENT_NONE' in net_cpp and 'sessionClientNum = SESSION_CLIENT_NONE;' in net_cpp,
      'firmware uses a sentinel owner id so a reused slot cannot look like the old owner')
check('takeoverPending' in net_cpp,
      'firmware only aborts a live stream for a takeover after the PIN has been verified')
check('clearBuzzerStreamError' in net_kt and 'network.clearBuzzerStreamError()' in main_kt,
      'app clears the sticky err flag so the code-9 resume path is reachable')
check('it.sid == sid' in main_kt and 'val sid: Long = 0L' in net_kt,
      'app matches an append ack to its own stream id, not a late ack from the previous song')
check('(rc == -5) ? 9 : 4' in net_cpp,
      'firmware maps an out-of-order append to err code 9 so the app can resend instead of aborting')
check('\\"accepted\\":%lu' in net_cpp,
      'firmware returns accepted count so the app can resume exactly where the car stopped')
check('lastAckCmd' in net_kt and 'lastAckCmd = ackCmd' in net_kt,
      'app tags every stream ack with its source command')
check('it.lastAckCmd == "buzzer_stream_append"' in main_kt,
      'app only accepts an append ack from buzzer_stream_append itself')
check('lastErrCode == 5' in main_kt,
      'app retries begin after a code 5 instead of downgrading to buzzer_seq')
check('ack.lastErrCode == 9' in main_kt,
      'app resends from the car-side accepted offset on code 9')
check('ackSeq' in net_kt and 'lastDup' in net_kt,
      'app counts stream acks so a replay is detected without off-based guessing')
check('for (attempt in 0 until 2)' in main_kt,
      'app replays the same append(off) once before aborting')
check('每批 `≤64` 音' in open(os.path.join(ROOT, 'docs', '蜂鸣器-歌曲导入方案-v2.md'),
                            encoding='utf-8').read(),
      'doc states the per-batch cap as 64 notes (no <=128 contradiction)')
check('buzzerStreamBegin' in net_kt and 'buzzerStreamAppend' in net_kt
      and 'BuzzerStreamState' in net_kt,
      'app sends buzzer_stream_* and tracks credit/played acks')
check('MidiParser' in main_kt and 'selectMelody' in main_kt and 'BuzzerPreview' in main_kt,
      'app imports .mid, picks a melody track and previews it locally')
check('BuzzerTextParser' in drawer_kt and 'parseText' in drawer_kt,
      'drawer parses jianpu / f:ms / json song text')
check('AudioTrack' in preview_kt and 'isPlaying' in preview_kt,
      'local preview synthesises square wave via AudioTrack')
check('data class BuzzerNote' in midi_kt and 'data class TrackInfo' in midi_kt,
      'audio package owns the single BuzzerNote model + MIDI track summary')

# 批次 13（v2.3.1）：车端歌单 NVS（buzzer_song_*）
song_h = read(os.path.join(ROOT_FW, 'include/song_store.h'))
song_cpp = read(os.path.join(ROOT_FW, 'src/song_store.cpp'))
check('SONG_STORE_MAX_SONGS = 6' in song_h and 'SONG_STORE_MAX_NOTES = 240' in song_h,
      'song store exposes 6 slots x 240 notes (single NVS blob <= 1024 B)')
check("'S'" in song_cpp and "'C'" in song_cpp and 'crc16(' in song_cpp,
      'song blob carries SC magic + CRC16 over the note bytes')
check('hwBuzzerStreamBegin' in song_cpp and 'hwBuzzerStreamAppend' in song_cpp
      and 'hwBuzzerStreamEnd' in song_cpp,
      'song playback reuses the streaming ring (non-blocking, ESTOP-safe)')
for cmd in ('buzzer_song_save', 'buzzer_song_play', 'buzzer_song_list', 'buzzer_song_delete'):
    check('"%s"' % cmd in net_cpp, 'firmware handles %s' % cmd)
check('sendSongSave' in net_kt and 'sendSongPlay' in net_kt and 'sendSongList' in net_kt
      and 'SongListState' in net_kt,
      'app exposes buzzer_song_* senders and parses the song list ack')
check('onSongSave' in drawer_kt and '车端歌单' in drawer_kt,
      'drawer renders the car-side song list (save/play/delete/refresh)')
check('songStoreSave' in net_cpp and 'songStorePlay' in net_cpp,
      'net_ota wires the song store API')

# v2.3.2-rc7：每灯效三色（App 面板 <-> 固件 set_light_pal <-> NVS）
check('"set_light_pal"' in net_cpp, 'firmware handles set_light_pal')
check('lightingSetModePalette' in net_cpp and 'lm_col' in net_cpp,
      'firmware persists per-mode palette (lm_col blob)')
check('fun sendLightPalette(' in net_kt, 'app exposes sendLightPalette')
check('onModePalette' in drawer_kt, 'drawer renders the per-effect palette panel')

# v2.3.2：三个音数上限各管一段，且解析侧不静默截断
parser_kt = read(os.path.join(APP_MAIN, r'java\com\esp32s3\car\audio\BuzzerTextParser.kt'))
check('const val MAX_SONG_NOTES = 5000' in parser_kt,
      'parser exposes a single 5000-note App-side cap for all three input formats')
check('private fun checkLimit(' in parser_kt
      and parser_kt.count('checkLimit(') >= 4,
      'jianpu / csv / json all share one checkLimit instead of per-format truncation')
check('.take(' not in parser_kt,
      'parser never silently take(n)-truncates; over-cap input is rejected instead')
check('MAX_SONG_NOTES = 240' in net_kt,
      'app keeps the 240-note car-side song cap separate from the parser cap')
check('共 ${notes.size} 音' in drawer_kt and '车端单首上限' in drawer_kt,
      'drawer tells the user how many notes were sent vs how many they imported')
check('isFeedbackError' in drawer_kt,
      'drawer renders save/parse failures in the error colour, not green')
check('pendingSongTotal' in drawer_kt and '车端只存前' in drawer_kt,
      'ack overwrite keeps the imported-vs-stored note count comparison')

if failures:
    print('\nFAILED (%d checks):' % len(failures))
    for f in failures:
        print(' -', f)
    sys.exit(1)
print('\nALL CONTRACT CHECKS PASSED!')
