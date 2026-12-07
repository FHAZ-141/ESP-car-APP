import os
import re
import sys

ROOT_APP = r'e:\Deepseek Workspace\esp32s3_car_android_v2.0'
ROOT_FW_REPO = os.path.join(ROOT_APP, 'esp32s3_car_fw')
ROOT_FW_E = r'E:\esp32s3_car_fw_v1.6'
ROOT_FW_WS = r'e:\Deepseek Workspace\esp32s3_car_fw_v1.6'

failures = []

def check(cond, msg):
    if cond:
        print(f'[PASS] {msg}')
    else:
        print(f'[FAIL] {msg}')
        failures.append(msg)

# 1. Firmware 3-way parity check (repo == E:\ == workspace)
fw_files = [
    r'include\car_config.h', r'include\car_protocol.h', r'include\car_state.h',
    r'include\hw_drivers.h', r'include\lighting_engine.h', r'include\lighting_matrix.h',
    r'include\macro_controller.h', r'include\net_ota.h', r'include\udp_crypto.h',
    r'src\main.cpp', r'src\hw_drivers.cpp', r'src\motion_control.cpp',
    r'src\macro_controller.cpp', r'src\udp_crypto.cpp', r'src\lighting_engine.cpp',
    r'src\lighting_matrix.cpp', r'src\net_ota.cpp',
]
for rel in fw_files:
    p_repo = os.path.join(ROOT_FW_REPO, rel)
    p_e = os.path.join(ROOT_FW_E, rel)
    p_ws = os.path.join(ROOT_FW_WS, rel)
    ok = os.path.exists(p_repo) and os.path.exists(p_e) and os.path.exists(p_ws)
    if ok:
        b1 = open(p_repo, 'rb').read()
        b2 = open(p_e, 'rb').read()
        b3 = open(p_ws, 'rb').read()
        ok = (b1 == b2 == b3)
    check(ok, f'FW 3-way parity: {rel}')

# 2. App v2.2 Kotlin sources & manifest/icon presence
app_base = os.path.join(ROOT_APP, r'app\src\main')
kt_base = os.path.join(app_base, r'java\com\esp32s3\car')
required_app_files = [
    os.path.join(app_base, 'AndroidManifest.xml'),
    os.path.join(app_base, r'res\mipmap-anydpi-v26\ic_launcher.xml'),
    os.path.join(app_base, r'res\mipmap-xxxhdpi\ic_launcher.png'),
    os.path.join(app_base, r'res\xml\file_paths.xml'),
    os.path.join(kt_base, 'MainActivity.kt'),
    os.path.join(kt_base, r'protocol\CarProtocolConfig.kt'),
    os.path.join(kt_base, r'protocol\CarNetworkClient.kt'),
    os.path.join(kt_base, r'protocol\UdpDriveCodec.kt'),
    os.path.join(kt_base, r'protocol\MatrixPresets.kt'),
    os.path.join(kt_base, r'protocol\AppUpdateManager.kt'),
    os.path.join(kt_base, r'input\GamepadController.kt'),
    os.path.join(kt_base, r'ui\CockpitTheme.kt'),
    os.path.join(kt_base, r'ui\CockpitScreen.kt'),
    os.path.join(kt_base, r'ui\CockpitDrawer.kt'),
]
for f in required_app_files:
    check(os.path.exists(f), f'App file exists: {os.path.relpath(f, ROOT_APP)}')

# 3. Protocol contract checks across App <-> FW
net_kt = open(os.path.join(kt_base, r'protocol\CarNetworkClient.kt'), encoding='utf-8').read()
cfg_kt = open(os.path.join(kt_base, r'protocol\CarProtocolConfig.kt'), encoding='utf-8').read()
main_kt = open(os.path.join(kt_base, 'MainActivity.kt'), encoding='utf-8').read()
screen_kt = open(os.path.join(kt_base, r'ui\CockpitScreen.kt'), encoding='utf-8').read()
drawer_kt = open(os.path.join(kt_base, r'ui\CockpitDrawer.kt'), encoding='utf-8').read()
manifest_xml = open(os.path.join(app_base, 'AndroidManifest.xml'), encoding='utf-8').read()
net_cpp = open(os.path.join(ROOT_FW_REPO, r'src\net_ota.cpp'), encoding='utf-8').read()

for cmd in ['set_light', 'set_matrix', 'set_torque_bias', 'headless_zero', 'buzzer', 'buzzer_seq', 'set_fan', 'gyro_cal', 'set_cred', 'req_ota']:
    check((f'"{cmd}"' in net_kt) and (f'"{cmd}"' in net_cpp), f'WS command parity: {cmd}')

check('TARGET_UI_FPS = 120f' in cfg_kt and 'requestHighRefreshRate120Hz' in main_kt, '120fps refresh lock configured')
check('withFrameNanos' in screen_kt and 'TELEMETRY_SMOOTH_RATE' in screen_kt, '120fps VSYNC telemetry interpolation')
check('android:icon="@mipmap/ic_launcher"' in manifest_xml, 'App icon wired in AndroidManifest.xml')
check('BatteryHudPill' in screen_kt and 'HandbrakeHoldButton' in screen_kt, '4-bar battery icon & drift handbrake present')
check('TriZoneLedPreview' in drawer_kt and 'onMatrixToggleCell' in drawer_kt, 'Tri-zone LED preview & 4x18 hand-draw matrix present')
check('onUpdateCredentials' in drawer_kt and 'onPlayBuzzerSeq' in drawer_kt, 'set_cred & custom buzzer_seq UI present')

if failures:
    print(f'\nFAILED ({len(failures)} checks):')
    for f in failures:
        print(' -', f)
    sys.exit(1)
print('\nALL CONTRACT CHECKS PASSED!')
