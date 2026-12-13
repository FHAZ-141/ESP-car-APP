#pragma once
#include <stdint.h>

// Single source of truth for the firmware version (platformio.ini does not
// override these; host builds see the same values). Keep STR and CODE in sync
// when releasing: v2.3.0 adds set_light.persist (session theme), L4b real
// brake/handbrake lighting, MCPWM buzzer and the dome/comet/night-flame redraw.
// The Android app gates session-theme sending on FW_VERSION_CODE >= 230.
#ifndef FW_VERSION_STR
#define FW_VERSION_STR "2.3.2-rc41"
#endif
#ifndef FW_VERSION_CODE
#define FW_VERSION_CODE 264U
#endif
#define DEVICE_MODEL_STR "ESP32S3_4WD_RC"

// Per-device credentials (copy include/car_secrets.h.example -> include/car_secrets.h; gitignored!)
#if defined(__has_include)
#  if __has_include("car_secrets.h")
#    include "car_secrets.h"
#  endif
#endif

#if defined(PRODUCTION_BUILD) && !defined(CAR_SECRETS_PROVIDED)
#  error "PRODUCTION_BUILD requires per-device credentials in include/car_secrets.h (do not ship default credentials)"
#endif

// ================= 1. Verified GPIO Pinout (Zero Conflict, Avoids GPIO 26-37) =================
// Motor Drivers: 2x MD-AT8236 V1.0 (VCC strictly 3.3V!)
constexpr int PIN_M1_IN1 = 6;   // FL (D1 AIN1)
constexpr int PIN_M1_IN2 = 7;   // FL (D1 AIN2)
constexpr int PIN_M2_IN1 = 15;  // FR (D1 BIN1)
constexpr int PIN_M2_IN2 = 16;  // FR (D1 BIN2)
constexpr int PIN_M3_IN1 = 17;  // RL (D2 AIN1)
constexpr int PIN_M3_IN2 = 18;  // RL (D2 AIN2)
constexpr int PIN_M4_IN1 = 8;   // RR (D2 BIN1)
constexpr int PIN_M4_IN2 = 9;   // RR (D2 BIN2)

// Encoders: 4x Hall AB (PCNT 4x Quadrature Hardware Counters: CH0 + CH1)
constexpr int PIN_ENC_M1_A = 10;
constexpr int PIN_ENC_M1_B = 11;
constexpr int PIN_ENC_M2_A = 13;
constexpr int PIN_ENC_M2_B = 14;
constexpr int PIN_ENC_M3_A = 1;
constexpr int PIN_ENC_M3_B = 2;
constexpr int PIN_ENC_M4_A = 4;
constexpr int PIN_ENC_M4_B = 5;   // v3.4 wiring (bench-verified): paired with GPIO 4 on right J1

// Power Master Switch, Thermal Fan, Lighting, Audio, Sensors
constexpr int PIN_Q1_PWR_EN  = 21; // v2.9 wiring: HW-959 #1 LR7843 (Requires external 10k pulldown!)
constexpr int PIN_I2C_SDA    = 42; // Shared I2C: GY-521 (0x68) + INA226 (0x40)
constexpr int PIN_I2C_SCL    = 47;
constexpr int PIN_LED_DATA   = 39; // WS2812B 120 LEDs via 330 Ohm resistor
constexpr int PIN_BUZZER     = 40; // Low-level passive buzzer (HIGH = off)
constexpr int PIN_DS18B20    = 38; // v2.9 wiring: 1-Wire temperature sensor (4.7k pullup to 3.3V)
constexpr int PIN_FAN_PWM    = 12; // v2.9 wiring: HW-959 #2 LR7843 -> 3010 5V Fan (2-wire, no FG)
constexpr int PIN_SERVO_P2   = 41; // Phase 2 DS3218 steering servo (reserved)

// ================= 2. Hardware & Safety Constants =================
constexpr uint8_t  I2C_ADDR_MPU6050 = 0x68;
// [D-007] MPU6050 贴装方向使 Z 轴（偏航）读数与「逆时针为正」相反。
// 在固件采样处统一翻转，yawRate / yawEst / TSM / headless 一并变正确；
// App 侧 Car3DViewport 因此回退为 -deltaYaw（Compose rotate 顺时针为正）。
constexpr float IMU_GZ_SIGN = -1.0f;
constexpr uint8_t  I2C_ADDR_INA226  = 0x40;
constexpr float    INA226_SHUNT_OHM = 0.010f; // R010 -> ±8.19A measurement range
constexpr float    INA226_SAT_AMP   = 8.05f;  // Saturation warning threshold
constexpr float    VBAT_LOW_WARN_V  = 9.90f;  // 3S software warning (3S BMS handles single-cell cutoff)
constexpr float    ROLLOVER_DEG     = 55.0f;  // Auto-cutoff tilt threshold
constexpr uint32_t ROLLOVER_DEBOUNCE_MS = 300; // [待实车标定] Sustained >55 deg confirmation (200-400ms) before FAULT_ROLLOVER

constexpr uint16_t LED_TOTAL_COUNT  = 120;    // 0..15 front DRL, 16..47 underglow, 48..119 rear 4x18
constexpr uint8_t  LIGHT_MODE_COUNT = 12;     // v2.3.2-rc8+: 灯效 0..11（net_ota 的 modeLightBind[8] 是驾驶模式数量，不随之扩容）
constexpr uint16_t LED_MAX_MA       = 1500;   // FastLED software power limit (paired with 1.85A FU2 PPTC)
constexpr uint8_t  MATRIX_ROWS      = 4;
constexpr uint8_t  MATRIX_COLS      = 18;
constexpr uint16_t BUZZER_MAX_SEQ   = 512;    // v2.3.2 一次性 seq 容量（原 128：长曲会被静默截断）
// v2.3.1 buzzer_stream: ring buffer for streamed songs (docs/蜂鸣器-歌曲导入方案-v2.md §4.2)
constexpr uint16_t BUZZER_STREAM_CAP    = 256; // ring capacity in notes (256 x 4 B = 1 KB)
constexpr uint16_t BUZZER_STREAM_LOW    = 96;  // credit refill threshold (~300 ms of audio)
constexpr uint16_t BUZZER_STREAM_START  = 32;  // auto-start once this many notes are buffered
constexpr uint16_t BUZZER_STREAM_APPEND = 64;  // max notes accepted per append batch

constexpr uint32_t UDP_SOFT_BRAKE_MS = 200;   // Network jitter level 1 -> smooth ramp-down
constexpr uint32_t UDP_HARD_LOCK_MS  = 1500;  // Network loss level 2 -> latch Q1 OFF
constexpr uint32_t HANDBRAKE_LOCK_MS = 160;   // Legacy short-pulse constant (retained for compatibility)
constexpr uint32_t HANDBRAKE_MAX_HOLD_MS = 5000; // Continuous rear dynamic-brake hold thermal guard (ms)

constexpr float    FAN_TEMP_OFF_C   = 42.0f;
constexpr float    FAN_TEMP_MID_C   = 45.0f;
constexpr float    FAN_TEMP_FULL_C  = 55.0f;
constexpr uint8_t  FAN_DUTY_MID_PCT = 55;

// Nominal motor/wheel specs (PCNT 4x quadrature: 11PPR * 4 * 18.8 = 827.2 -> 828; verify on bench)
constexpr float    WHEEL_MEC_DIAM_M         = 0.068f;
constexpr float    WHEEL_DRIFT_DIAM_M       = 0.065f;
constexpr float    MOTOR_MAX_RPM_NOM        = 407.0f;
constexpr float    ENC_PPR_NOM              = 828.0f;
// Street mode (MODE_DRIFT_STREET): 仿舵机公路循迹（虚拟阿克曼前馈 + 专属 IMU 偏航闭环）
// 底盘几何已按实车卷尺实测更新（2026-12-13：轴距 12.5 cm、左右轮中心距 16.5 cm）；
// 其余闭环与动态参数仍标注 [待实车标定]，首次上车请按《DSH_EXECUTION_GUIDE.md》先抬空轮子核验符号再调参。
constexpr float    STREET_WHEELBASE_M           = 0.125f; // [实车已测] 前后轴距 L = 12.5 cm
constexpr float    STREET_TRACK_WIDTH_M         = 0.165f; // [实车已测] 左右轮中心距 W = 16.5 cm
constexpr float    STREET_MAX_STEER_DEG         = 32.0f;  // [待实车标定] 虚拟前轮最大转角（L=0.125m 下理论最小半径约 20cm）
constexpr float    STREET_STEER_DEADBAND        = 0.015f; // [待实车标定] Street 转向中位死区（防轻微漂移）
constexpr float    STREET_STEER_EXPO            = 0.30f;  // [待实车标定] 转向柔和指数混合：(1-e)*s + e*s^3
constexpr float    STREET_SERVO_RATE            = 8.0f;   // [待实车标定] 虚拟舵机满行程爬坡速率 (1/s，8.0 ≈ 125ms 满舵)
constexpr float    STREET_COAST_RETAIN          = 0.80f;  // [待实车标定] 带速收油滑行打舵时的纵向转速保留系数
constexpr float    STREET_YAW_GAIN              = 1.6f;   // [待实车标定] 阿克曼差速前馈增益（与闭环协同，防过冲）
constexpr float    STREET_MAX_YAW_DPS           = 240.0f; // [待实车标定] 虚拟自行车期望横摆角速度硬限 (deg/s)
constexpr float    STREET_YAW_KP                = 0.85f;  // [待实车标定][首选旋钮] Street 专属偏航角速度闭环 Kp (RPM/(deg/s))
constexpr float    STREET_YAW_KI                = 2.20f;  // [待实车标定] Street 偏航积分增益，消除 PVC 硬胎稳态推头
constexpr float    STREET_YAW_KD                = 0.025f; // [待实车标定] Street 偏航微分阻尼（输出限幅 ±35 RPM 防抖）
constexpr float    STREET_YAW_INTEG_MAX         = 25.0f;  // [待实车标定] Street 偏航积分限幅 (deg，约 ±55 RPM 上限)
constexpr float    STREET_MAX_DIFF_FRAC         = 0.95f;  // [待实车标定] 差速上限占纵向参考转速比例（放宽至 0.95 保留内轮不反转）
constexpr float    STREET_REAR_DIFF_RATIO       = 1.00f;  // [待实车标定] 前后轴对称差速（消除原 1.12 带来的多余甩尾）
constexpr float    STREET_HIGH_SPEED_FADE_START = 0.50f;  // [待实车标定] 高速转角衰减起点 speedFrac
constexpr float    STREET_HIGH_SPEED_FADE_AMT   = 0.40f;  // [待实车标定] 极速段虚拟转角最大衰减 40%（同时作用于前馈与闭环目标）
constexpr float    STREET_TSM_GAIN_SCALE        = 0.0f;   // 保持与漂移 TSM 滑块解耦；Street 使用上方独立 STREET_YAW_* 闭环

// Normal Drift (MODE_DRIFT_NORMAL): 主力自动漂移（吸收原 Forza 后驱超速思路，改用前轴动态卸载避开 gearCap 削平）
constexpr float    DRIFT_FRONT_UNLOAD_MAX       = 0.22f;  // [待实车标定] 满舵时前轴纵向基准降幅 22%（1..4 挡全程有效，不被 gearCap 吃掉）
constexpr float    DRIFT_STEER_DIFF_SCALE       = 0.42f;  // [待实车标定] 基础差速转向权限（×maxRpm）
constexpr float    DRIFT_FRONT_STEER_RATIO      = 0.65f;  // [待实车标定] 前轴差速系数（拉住车头循弧）
constexpr float    DRIFT_REAR_STEER_RATIO       = 1.15f;  // [待实车标定] 后轴差速系数（主动甩尾起漂）

// AVCS Heading-Hold Drift (复用 MODE_DRIFT_FORZA=3 槽位): 航向锁角漂移（松舵锁死当前车头朝向）
constexpr float    AVCS_STEER_DEADBAND          = 0.03f;  // [待实车标定] 低于此舵量进入「航向锁死」段
constexpr float    AVCS_HOLD_DEADBAND_DEG       = 0.8f;   // [待实车标定] 锁角死区 (deg)，抑制静止/直行微幅高频蜂鸣
constexpr float    AVCS_MAX_YAW_RATE_DPS        = 240.0f; // [待实车标定] 满舵目标航向变化率基准 (deg/s)
constexpr float    AVCS_SPEED_YAW_REDUCE_DPS    = 80.0f;  // [待实车标定] 极速段航向变化率衰减量 (240 -> 160 deg/s)
constexpr float    AVCS_MAX_HEADING_ERR_DEG     = 45.0f;  // [安全护栏] 目标航向相对实测航向最大超前角（防顶墙积分暴走）
constexpr float    AVCS_HEADING_KP              = 3.20f;  // [待实车标定][首选旋钮] 航向角比例刚度 (RPM/deg)
constexpr float    AVCS_RATE_KD                 = 0.65f;  // [待实车标定] 横摆角速度阻尼 (RPM/(deg/s))，无微分噪声
constexpr float    AVCS_MAX_DIFF_RPM            = 175.0f; // [待实车标定] AVCS 闭环差速修正上限 (RPM)
constexpr float    AVCS_STEER_DIFF_SCALE        = 0.38f;  // [待实车标定] 主动打舵时的前馈差速系数（IMU 离线时自动退化为此项）
constexpr float    AVCS_FRONT_UNLOAD_MAX        = 0.25f;  // [待实车标定] 打舵/锁角纠偏时前轴纵向最大卸载 25%
constexpr float    AVCS_FRONT_STEER_RATIO       = 0.70f;  // [待实车标定] AVCS 前轴差速系数
constexpr float    AVCS_REAR_STEER_RATIO        = 1.15f;  // [待实车标定] AVCS 后轴差速系数

// Low-speed encoder closed-loop & stiction breakaway parameters (Core1 100Hz PID):
// 1 = gearScale 作为 |tgt| 上限帽（低档低油门也有足够目标转速）；0 = 传统线性缩放 thr*maxRpm*gearScale
#define GEAR_SCALE_AS_CAP 1
constexpr float    MOTOR_COAST_RPM_THRESH       = 5.0f;   // |tgt| < 5 RPM -> BRIDGE_COAST
constexpr float    MOTOR_STICTION_RPM_ENGAGE    = 6.0f;   // [待实车标定] |tgt| >= 6 RPM 激活闭环与破静摩擦辅助（高于 COAST 门限无冲突）
// v2.3.2 评审修正：8 RPM 高于单计数分辨率（828PPR、10ms 一拍，1 个计数 = 7.25 RPM），
// 于是"轮子明明转了一下、但只转出 1 个计数"仍被判成没起转，kick 与 PWM_MIN 继续压着，
// 表现出来就是"轻微碰一下就顶不动"。阈值降到 2.0 后，看到任意一个计数就交回 PID。
constexpr float    MOTOR_STICTION_MEAS_THRESH   = 2.0f;   // [待实车标定] |meas| < 2 RPM 判定尚未起转（约等于 1 个计数/120ms）
constexpr float    MOTOR_STICTION_PWM_MIN       = 58.0f;  // [待实车标定] 破静摩擦最小驱动 PWM (约 22.7%，v2.3.1 由 42 上调：42 时低油门仍顶不动)
// v2.3.2 评审修正：kick 原为 95/45ms（37% 占空打 45ms），对静止起步是"窜一下"。
// 降到 75/25ms（29% 占空打 25ms）——足够顶穿 AT8236 + 减速箱的静摩擦，又不至于轻推就弹。
constexpr float    MOTOR_KICK_PWM               = 75.0f;  // [待实车标定] 斜坡前段 kick 脉冲占空（约 29%，先顶过静摩擦再回落 PWM_MIN）
constexpr uint32_t MOTOR_KICK_MS                = 25;     // [待实车标定] kick 脉冲时长
constexpr uint32_t MOTOR_STICTION_RAMP_MS       = 120;    // [待实车标定] 破静摩擦软斜坡时长 (v2.3.1 由 75 上调，配合更高 PWM_MIN 减少阶跃猛冲)
// v2.3.1 摇杆油门整形：真机反馈「推少了不动、用力一点就窜」= 线性映射在低端落在
// 电机死区之下。对 |x| 做指数 <1 的整形并给 3% 死区，低行程即可跨过破静摩擦、
// 同时不改变满行程极速。
constexpr float    STICK_SHAPING_EXP            = 0.75f;  // 指数整形：x^0.75（1.0 = 线性）
constexpr float    STICK_DEADBAND               = 0.012f; // 1.2% 死区（v2.3.1 从 0.03 回退：0.03 让"推少了不动"更明显；App 侧另有 8% 摇杆死区）
constexpr float    MOTOR_LOW_SPEED_KI_SCALE     = 1.35f;  // [待实车标定] 低速段(|tgt|<60 RPM)有效 Ki 倍率（受 pidInteg_ ±180 限幅保护）
// 失步检测的武装门槛必须与破静摩擦的闭环门槛对齐（都取 MOTOR_STICTION_RPM_ENGAGE = 6 RPM）。
// 旧值 25 RPM 会在 约 6..25 RPM 之间留下空洞：tgt 落在这一档时既不清计时也不计时，
// 轮子卡住时看不到失步，只能一直顶着 PWM。现在 6 RPM 起就纳入监测。
constexpr float    ENCODER_FAULT_TGT_RPM        = MOTOR_STICTION_RPM_ENGAGE; // [待实车标定] 触发编码器失步检测的最小目标转速（与闭环门槛对齐，堵 6..25 RPM 空洞）
constexpr float    ENCODER_FAULT_MEAS_RPM       = 2.0f;   // [待实车标定] 编码器零反馈判定阈值
// 超时取 550ms：破静摩擦软斜坡要 75ms 才把最小驱动拉满，实车起转还需要一段机械延迟。
// 保留 75ms 斜坡期内不误判的余量（计时包含斜坡），又不会让真实卡死等太久。
constexpr uint32_t ENCODER_FAULT_TIMEOUT_MS     = 550;    // [待实车标定] 500-600ms 无编码器反馈即单轮 COAST + 清积分（> MOTOR_STICTION_RAMP_MS 并留机械起转余量）

// v2.3.1 失步锁存自动重试：锁存后 PWM 归零，编码器不可能自己恢复，如果只等摇杆回中，
// 轮子会一直死着（真机反馈「轻推卡死、加大油门也不动」）。改为冷却后自动重试，连续
// 失败 N 次才保持锁存并把 FAULT_ENCODER_STALL 报给 App；摇杆回中立即清空计数。
constexpr uint32_t ENCODER_RETRY_COOLDOWN_MS    = 600;    // 每次重试前的冷却时间
constexpr uint8_t  ENCODER_RETRY_MAX            = 2;      // 连续重试上限（之后长退避一次，再不行就硬锁存等摇杆回中）
constexpr uint32_t ENCODER_RETRY_RESTART_MS     = 2000;   // 用尽重试后的长退避时间，之后直接硬锁存（不再驱动）

// 凭据来源（按优先级，二者都不入库）：
//   1) include/car_secrets.h —— CI 发版流水线从 GitHub Secrets 生成；
//   2) include/secrets.h     —— 本机私密配置（见 secrets.example.h，已被 .gitignore 忽略）。
// 都缺失时退回下面的占位默认值：能编译、能组网，但**不可用于真实使用**。
#if defined(__has_include)
#  if __has_include("car_secrets.h")
#    include "car_secrets.h"
#  elif __has_include("secrets.h")
#    include "secrets.h"
#  endif
#endif
#ifndef DEFAULT_AP_SSID
#define DEFAULT_AP_SSID  "ESP32-RC-Car-DEV"
#endif
#ifndef DEFAULT_AP_PASS
#define DEFAULT_AP_PASS  "changeme-8"   // 占位：未配置 secrets.h 时的临时口令，禁止对外使用
#endif
// v2.3.2 现场诊断：SoftAP 原来写死信道 6，而实验环境 2437MHz 上挤着 6+ 个
// imnu-wlan 热点（-66..-78dBm）。同信道干扰让 AP 的速率控制掉到 1Mbps，
// 平板侧测得 AP→平板 Rx Link speed = 1Mbps、RTT 均值 478ms（App 关闭时仅 21ms），
// 直接表现为遥测过期/UDP 超时/反复重连。改到 11 信道（现场 -79dBm，最干净）。
#ifndef DEFAULT_AP_CHANNEL
#define DEFAULT_AP_CHANNEL 11
#endif

#ifndef DEFAULT_PAIR_PIN
#define DEFAULT_PAIR_PIN "000000"   // 占位：真实配对 PIN 同样来自 car_secrets.h / secrets.h
#endif
constexpr uint16_t UDP_CTRL_PORT = 4210;
constexpr uint16_t WS_TEL_PORT   = 81;
constexpr uint16_t HTTP_OTA_PORT = 80;
