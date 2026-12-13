> 本文已损坏，权威信息见 开发规范.md。

# ESP32-S3 4WD RC Car — 原生 Kotlin/Compose 安卓控车终端 (v1.5.0)

面向 **realme GT6 (横屏)** 与 **OnePlus Pad 2 Pro (7:5)** 优化的专用控车 App，严格对齐 `v2.3_esp32s3_software_architecture_spec.md`、v3.4 实车接线基准与 v1.5 车端固件（含 App 手动风扇调速与左轮镜像极性校准）。

## 核心功能
- **50 Hz UDP 下发 / 10 Hz 遥测上行 + 96 位 HMAC-SHA256 控车**：固定 **36 字节**小端帧（24B 帧头 + 12B 截断 HMAC-SHA256），携带 `FLAG_CTRL_LEASE` 控制租约位，防伪造、防重放、防失权误控。
- **物理手柄死手保护**：支持 Xbox / Switch Pro / 飞智等蓝牙/USB 手柄；监听 `InputDeviceRemoved`、应用后台/失焦及 **2.5 秒冻结输入死手看门狗**，一旦失权立即清零并触发车端硬锁，绝不自动恢复驱动（必须人工归零并点击单次解锁）。
- **双胎双主题 HUD**：麦轮全向（蓝）与漂移胎（赛博红）一键切换，含 2 线风扇占空比/档位显示（无虚标 RPM）、估算偏航/侧滑角、INA226 `±8.19A` 饱和预警与传感器离线状态。
- **双源更新与强制 SHA-256 校验**：
  - **源 A**：GitHub Releases + 可编辑镜像前缀（默认 `https://ghfast.top/`，首次使用需填写你的真实仓库 `manifest.json` 地址）。
  - **源 B**：天选 5 Pro 局域网直连（在产物目录运行 `python -m http.server 8080`）。
  - 严格要求合法 64 位 SHA-256（APK 与车端 `.bin` 均不可跳过），车端固件额外执行 ECDSA P-256 验签。

## Monorepo 建仓与发版说明
1. 将两份压缩包并列解压至同一个 GitHub 仓库根目录，并把 `.github/workflows/release.yml` 移动到仓库根目录：
   ```text
   your-repo/
   ├── .github/workflows/release.yml
   ├── esp32s3_car_fw/
   └── esp32s3_car_android/
   ```
2. 首次正式发版生成固定签名密钥（避免后续覆盖安装签名冲突）：
   ```bash
   keytool -genkey -v -keystore esp32s3_car_android/app/esp32car_release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias esp32car
   ```
3. 在 GitHub Secrets 配置 `ANDROID_KEYSTORE_B64`、`ANDROID_KEYSTORE_PASS`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASS`、`OTA_ECDSA_PRIV_PEM`、`CAR_AP_SSID`、`CAR_AP_PASS`、`CAR_PAIR_PIN`，推送 `v1.2.0` Tag 即可自动构建带 Bootloader 回滚保护的签名固件与 APK。

## �����淶���ض���

���иĶ����������� [�����淶.md](�����淶.md)���ύǰ�� `scripts/check_repo_rules.py` �� `scripts/test_app_fw_contract.py`�����Լо��� `scripts/gen_midi_fixtures.py` ���ɣ���ֹ��д��������������

