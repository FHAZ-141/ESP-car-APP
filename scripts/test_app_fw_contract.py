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
     - 文档不得再写 "LOCKED 仍保留 L0 预览"、mode 必须是 0..7。

用法：python scripts/test_app_fw_contract.py
退出码 0 = 全通过；1 = 有失败项（会逐条列出）。
"""

import os
import re
import sys

ROOT = r'E:\esp32s3_car_fw_v1.6'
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
            'buzzer_seq', 'set_fan', 'gyro_cal', 'set_cred', 'req_ota']:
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

# 批次 8：会话主题受开关保护（现役固件忽略 persist 会写 NVS），显式按钮才 persist=true
check('SESSION_LIGHT_THEME_ENABLED' in main_kt,
      'MainActivity keeps SESSION_LIGHT_THEME_ENABLED gate')
check('applySessionLightingFor' in main_kt and 'persist = false' in main_kt,
      'session lighting helper sends persist = false')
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
check('WAIT_TELEMETRY' in gate_kt and '0x0001' in gate_kt,
      'UnlockGate keeps WAIT_TELEMETRY branch and FAULT_ESTOP bit')

# 文档不得再写已被推翻的说法
doc = read(os.path.join(ROOT, r'docs\CAR_INTERFACE_AND_FEATURES.md'))
check('LOCKED 仍保留 L0 预览' not in doc,
      'Doc no longer claims LOCKED keeps L0 preview')
check('`0..7`' in doc or '0..7' in doc, 'Doc states set_light.mode is 0..7')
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
check('FW_VERSION_CODE 230U' in fw_cfg,
      'firmware version code bumped to 230 (persist support / v2.3.0)')
check('SESSION_LIGHT_THEME_MIN_FW_CODE' in main_kt,
      'app gates session theme on firmware version code')
check('persist' in doc, 'Doc documents set_light.persist contract')

# 批次 10：出包口径（正式包 + 版本兜底 + CI 最低码）
app_gradle = strip_comments(read(os.path.join(ROOT, r'app\build.gradle.kts')))
check('applicationId = "com.esp32s3.car"' in app_gradle,
      'app ships as the official package com.esp32s3.car (not the experimental com.esp32car.rc)')
check('?: 230' in app_gradle and '"2.3.0"' in app_gradle,
      'app versionCode/versionName fallbacks track firmware 230 / 2.3.0')
rel_yml = read(os.path.join(ROOT, r'.github\workflows\release.yml'))
check('FW_MIN_CODE=230' in rel_yml,
      'release workflow minimum firmware code raised to 230')

if failures:
    print('\nFAILED (%d checks):' % len(failures))
    for f in failures:
        print(' -', f)
    sys.exit(1)
print('\nALL CONTRACT CHECKS PASSED!')
