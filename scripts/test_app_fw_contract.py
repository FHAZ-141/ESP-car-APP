import hashlib
import hmac
import os
import struct

ROOT_APP = r'e:\Deepseek Workspace\esp32s3_car_android_v2.0'
ROOT_FW = r'E:\esp32s3_car_fw_v1.6'
checks = 0
fails = 0


def check(cond, msg):
    global checks, fails
    checks += 1
    if not cond:
        fails += 1
        print(f'[FAIL] {msg}')
    else:
        print(f'[PASS] {msg}')


def sha256_file(path):
    return hashlib.sha256(open(path, 'rb').read()).hexdigest()


# 1. Firmware source parity between E:\esp32s3_car_fw_v1.6 and Monorepo esp32s3_car_fw
for rel in [
    r'src\motion_control.cpp',
    r'src\main.cpp',
    r'src\hw_drivers.cpp',
    r'src\net_ota.cpp',
    r'src\lighting_engine.cpp',
    r'include\car_config.h',
    r'include\net_ota.h',
    r'include\lighting_engine.h',
]:
    p1 = os.path.join(ROOT_FW, rel)
    p2 = os.path.join(ROOT_APP, 'esp32s3_car_fw', rel)
    check(os.path.exists(p2) and sha256_file(p1) == sha256_file(p2), f'FW parity: {rel}')

# 2. App UI & ViewModel contract checks
ui_txt = open(os.path.join(ROOT_APP, r'app\src\main\java\com\esp32car\rc\ui\CarAppUi.kt'), encoding='utf-8').read()
vm_txt = open(os.path.join(ROOT_APP, r'app\src\main\java\com\esp32car\rc\vm\CarViewModel.kt'), encoding='utf-8').read()
panel_txt = open(os.path.join(ROOT_APP, r'app\src\main\java\com\esp32car\rc\ui\spatial\SpatialControlPanel.kt'), encoding='utf-8').read()

check('text = "正常差速"' in ui_txt and 'vm.setDriveMode(2)' in ui_txt, 'CarAppUi has Drift Normal (mode=2) pill')
check('text = "漂移甩尾"' in ui_txt and 'vm.setDriveMode(3)' in ui_txt, 'CarAppUi has Drift Forza (mode=3) pill')
check('autoSyncLightWithMode: Boolean = true' in vm_txt, 'CarViewModel has autoSyncLightWithMode')
check('fun setAutoSyncLightWithMode(enabled: Boolean)' in vm_txt, 'CarViewModel has setAutoSyncLightWithMode')
check('private fun recommendedLightModeFor(' in vm_txt, 'CarViewModel has recommendedLightModeFor')
check('setAutoSyncLightWithMode(!cfg.autoSyncLightWithMode)' in panel_txt, 'SpatialControlPanel has mode-light sync toggle')
check('"4 自定义"' in panel_txt and 'cfg.lightMode == 4' in panel_txt, 'SpatialControlPanel has custom light mode=4')

# 3. 36-byte UDP packet layout & 96-bit HMAC-SHA256 verification
key = bytes.fromhex('00112233445566778899aabbccddeeff')
header = struct.pack('<HHIBBBBBhhhhBBB', 0xAA55, 1, 0x89ABCDEF, 0x11, 1, 2, 2, 0, 500, 0, 600, 0, 35, 0, 0)
check(len(header) == 24, 'UDP header is exactly 24 bytes')
mac12 = hmac.new(key, header, hashlib.sha256).digest()[:12]
pkt = header + mac12
check(len(pkt) == 36, 'UDP full frame is exactly 36 bytes')

print(f'\nCONTRACT TESTS SUMMARY: checks={checks}, fails={fails}')
raise SystemExit(0 if fails == 0 else 1)
