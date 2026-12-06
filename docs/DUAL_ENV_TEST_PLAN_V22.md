# ESP32-S3 v2.2.0 固件 × App v2.2 双环境真实联调实施方案（交付 `ibx_dsh`）

## 1. 目标与边界
在 `ibx_dsh`（Debian Linux, `g++ 14.2.0`, `Python 3.13.5`, `cryptography 43.0.0`）上的独立目录 `/data/home/workspace/dual_env_test_v22/` 构建**真实双环境（非静态正则/理论检查）**：
- **禁止修改**工作区任何现有 `.cpp` / `.h` / `.kt` 文件；所有测试产物只写在 `/data/home/workspace/dual_env_test_v22/` 内。
- **禁止读取**任何 `.env` / 密钥 / 凭据文件；OTA ECDSA P-256 测试密钥在测试运行期内存临时生成（ephemeral keypair）。

## 2. 双环境架构设计

### 2.1 环境 A：真实编译的 C++17 固件核心 + 实时多协议服务端
1. **原生编译**：使用 `g++ -std=c++17 -O2 -shared -fPIC -Wall -Wextra -I<fw>/include` 将以下真实源码编译为 `libfw_v22.so`：
   - `<fw>/src/motion_control.cpp`
   - `<fw>/src/lighting_engine.cpp`
   - `fw_c_bridge.cpp`（薄 C ABI 包装，导出 `fw_reset`、`fw_on_udp_packet`、`fw_step_control`、`fw_snapshot`、`fw_set_torque_bias`、`fw_zero_headless`、`fw_lighting_compute`、`fw_lighting_reset`）。
2. **真实本地网络服务（纯 Python stdlib + `cryptography`，无第三方 pip 依赖）**：
   - **WS 服务端（RFC-6455 TCP 套接字，`127.0.0.1:<ephemeral>`）**：完整复现 `net_ota.cpp` 认证/限流/抢占/20Hz 遥测推送与全部 11 条指令（`auth`, `set_light`, `set_matrix`, `set_torque_bias`, `headless_zero`, `buzzer`, `buzzer_seq`, `set_fan`, `gyro_cal`, `set_cred`, `req_ota`）。
   - **UDP 服务端（真实 `AF_INET/SOCK_DGRAM`，`127.0.0.1:<ephemeral>`）**：接收真实 36 字节小端帧，校验 `0xAA55`、`sessionId`、16 位回绕序号与 96-bit HMAC-SHA256，通过 `ctypes` 喂入 `libfw_v22.so` 并按 100Hz 驱动 `fw_step_control` 与 50Hz 驱动 `fw_lighting_compute`。
   - **HTTP OTA 服务端（`http.server`，`127.0.0.1:<ephemeral>`）**：实现 `POST /api/ota` multipart 接收，校验一次性 `X-OTA-Token`、锁车门禁、`X-FW-VersionCode >= minVer`、SHA-256 与真实 ECDSA P-256 DER 签名。

### 2.2 环境 B：App v2.2 客户端协议镜像与错误判定测试器
严格按 `esp32s3_car_android_v2.2_prototype` 中 `CarNetworkClient.kt`、`UdpDriveCodec.kt`、`CarProtocolConfig.kt` 的真实编码与状态处理逻辑，通过真实本地 Socket 向环境 A 发起联调，逐项断言：
1. **鉴权与会话错误矩阵**：
   - 正确 PIN → `auth_ok`（32 hex key + sessionId + `fwCode=220`）
   - 错误 PIN × 4 → `BAD_PIN`；第 5 次 → `LOCKED_OUT`
   - 第二客户端无 `force` → `SESSION_BUSY`；锁车态 `force=true` → 抢占成功且旧客户端收到 `SESSION_TAKEN_OVER`；`ARMED` 态 `force=true` → 拒绝 `SESSION_BUSY`
   - 未认证发送 `set_light` → 收到 `UNAUTHORIZED`
2. **历史高发 Bug 专项回归（真实 C++ 状态机 + 真实 UDP 帧）**：
   - **Q1 解锁后误报通信超时**：`LOCKED -> ARMED` 上升沿解锁（四轴全 0 + `FLAG_CTRL_LEASE=1`），校验 `q1On=true` 且连续步进无 `FAULT_UDP_TIMEOUT`；非零油门解锁被拒。
   - **两级断连看门狗**：停发 UDP `220ms` → `STATE_SOFT_BRAKE`；恢复发帧 → 回到 `STATE_ARMED`；停发 `1550ms` → `STATE_FAULT_LATCHED` + `FAULT_UDP_TIMEOUT`。
   - **租约丢失与急停**：`FLAG_CTRL_LEASE=0` → `FAULT_LEASE_LOST`；`FLAG_ESTOP=1` → `FAULT_ESTOP`；均切断 `q1On=false` 且必须重新零位上升沿才可恢复。
   - **翻滚与传感器降级**：`tiltDeg=56°` → `FAULT_ROLLOVER`；`imuOk=false` → 60% 限速且关闭无头；`inaOk=false` → 50% 限速；`vbat=9.8V` → `FAULT_LOW_VBAT` 但 `q1On` 保持不断。
   - **坏包安全**：篡改 36B 帧任一字节 / 错误 `sessionId` / 重放旧 `seq` → 全部丢弃不影响控制；跨 `65530 -> 5` 回绕正常接收。
3. **v2.2 五项新扩展协议实测（端到端 WS + UDP + C++ 物理输出）**：
   - `set_matrix`：开启 4×18 像素图案 → 校验 `libfw_v22.so` 输出尾灯 72 颗像素精准命中且低于 L3 转向 / L4 刹车 / L7 故障层；关闭后恢复 L0。
   - `set_torque_bias`：下发 `frontPct=30` → 校验 C++ `targetRpm` 前轮缩至 `60%`、后轮保持 `100%`；`frontPct=0` 纯后驱前轮为 `0`。
   - `headless_zero`：车头偏航 `90°` 时下发回正 → 校验无头模式推前进方向对齐新零点。
   - `buzzer_seq`：下发多音符序列及超 128 音符边界截断 → 返回 `ack`。
   - `macroCtrl (1..8)`：依次触发 8 个宏动作，验证 C++ `activeMacroId` 与轮速输出，并验证**任意摇杆输入 / 手刹 / 急停**立即中止宏（`activeMacroId == 0`）。
4. **灯效长时稳定性 & 亮度曲线（真实 C++ `lightingComputeFrame`）**：
   - 8 套模式（`0..7`）连续运行 100,000 帧（等效 50Hz 下 > 33 分钟），验证 0 NaN/卡死、相位持续推进、亮度 `0..255` 单调映射、`10.2V/10.6V` 欠压回差与 L0–L7 优先级严格无混用。
5. **HTTP OTA 真实上传与错误拦截**：
   - `ARMED` 态 `req_ota` → `ota_err: MUST_LOCK_Q1_FIRST`；
   - `LOCKED` 态 `req_ota` → 拿到一次性 `ota_token`；
   - 分别测试：错误 Token、重复使用已消费 Token、篡改 SHA-256、篡改 ECDSA 签名、低版本回滚（`fwCode < minVer`）均返回 4xx 拒绝；合法 ECDSA P-256 签名包返回 `200 OK`！
6. **App v2.2 客户端错误响应盲区审查**：
   - 结合 `CarNetworkClient.kt` 实际解析逻辑，列出哪些车端返回（如 `ota_err`、`err`、`ack`）当前 App v2.2 原型尚未消费，给出具体改进清单。
