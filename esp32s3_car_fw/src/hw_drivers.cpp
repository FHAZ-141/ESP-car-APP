#include "hw_drivers.h"
#include "car_config.h"
#include "imu_zupt.h"
#include <Arduino.h>
#include <Wire.h>
#include "driver/pcnt.h"
#include "driver/mcpwm_prelude.h" // v2.3.0: buzzer tone generator (MCPWM group 0)
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"

namespace {
constexpr int MOTOR_PINS[4][2] = {
  {PIN_M1_IN1, PIN_M1_IN2},
  {PIN_M2_IN1, PIN_M2_IN2},
  {PIN_M3_IN1, PIN_M3_IN2},
  {PIN_M4_IN1, PIN_M4_IN2}
};
constexpr int ENC_PINS[4][2] = {
  {PIN_ENC_M1_A, PIN_ENC_M1_B},
  {PIN_ENC_M2_A, PIN_ENC_M2_B},
  {PIN_ENC_M3_A, PIN_ENC_M3_B},
  {PIN_ENC_M4_A, PIN_ENC_M4_B}
};
constexpr pcnt_unit_t PCNT_UNITS[4] = {
  PCNT_UNIT_0, PCNT_UNIT_1, PCNT_UNIT_2, PCNT_UNIT_3
};

int32_t encAccum[4] = {0, 0, 0, 0};
// [T-015] 由 main 循环每拍同步：true=LOCKED。bench 自检据此拒绝在 ARMED 下阻塞采样。
static bool gVehicleLocked = true;
bool    imuPresent  = false;
bool    inaPresent  = false;
float   gyroZBiasDps = 0.0f;
static car::ImuZuptState gZuptState;  // 零偏估计与静止归零（imu_zupt.h）
float   yawRateFilt  = 0.0f;
float   yawEstAccum  = 0.0f;
float   refGx        = 0.0f;
float   refGy        = 0.0f;
float   refGz        = 1.0f;
float   accFiltX     = 0.0f;
float   accFiltY     = 0.0f;
float   accFiltZ     = 1.0f;

SemaphoreHandle_t i2cMutex = nullptr;
volatile bool imuCalRequested = false;

// ---- Fan soft PWM: 50 Hz (20 ms) with 1 % (200 us) steps, fully esp_timer driven ----
// PIN_FAN_PWM (GPIO 12) intentionally uses ZERO LEDC channels: the ESP32-S3's 8 LEDC
// channels are all consumed by the 4x2 motor driver inputs.
constexpr uint64_t FAN_PWM_PERIOD_US = 20000ULL; // 50 Hz
constexpr uint64_t FAN_PWM_STEP_US   = 200ULL;   // 1 % of the 20 ms period
volatile uint8_t  cachedFanDuty = 0;
uint8_t  cachedFanLvl  = 0;
bool     fanTimerReady  = false;
esp_timer_handle_t fanPeriodTimer = nullptr;
esp_timer_handle_t fanLowTimer    = nullptr;

// ---- Shared I2C health (debounce + bus recovery) ----
constexpr uint8_t I2C_FAIL_LIMIT          = 3;  // consecutive failures before the link is reported down
constexpr uint8_t I2C_RECOVER_RETRY_EVERY = 50; // while still down, retry recovery every N failures
bool    imuLinkOk = true;                       // debounced link state actually reported to the safety layer
bool    inaLinkOk = true;
uint8_t imuFailStreak = 0;
uint8_t inaFailStreak = 0;
float   lastTiltDeg   = 0.0f;
float   cachedVbatV = 0.0f, cachedCurrA = 0.0f, cachedPwrW = 0.0f;
bool    cachedCurrSat = false;

// v1.6: the vehicle carries no DS18B20; thermal telemetry is a fixed placeholder so that
// FAULT_TEMP_OFFLINE can never be raised.
constexpr float HW_ASSUMED_TEMP_C = 25.0f;

// Non-blocking buzzer & Haruhikage easter egg state
struct Note { uint16_t freq; uint16_t durMs; };
const Note HARUHIKAGE_MOTIF[] = {
  {587, 260}, {659, 260}, {740, 260}, {880, 520},
  {740, 260}, {659, 260}, {587, 520}, {0, 120},
  {494, 260}, {587, 260}, {659, 520}, {587, 520}
};
constexpr uint8_t SONG_LEN = sizeof(HARUHIKAGE_MOTIF) / sizeof(Note);
bool     buzPlayingSong = false;
uint8_t  songIdx = 0;
uint32_t buzStopMs = 0;

// Two-beep warning pattern: 1800 Hz 80 ms -> 60 ms silence -> 1800 Hz 80 ms
const Note WARN_DOUBLE_BEEP[] = {
  {1800, 80}, {0, 60}, {1800, 80}
};
constexpr uint8_t WARN_LEN = sizeof(WARN_DOUBLE_BEEP) / sizeof(Note);
bool     buzPlayingWarn = false;
uint8_t  warnIdx = 0;

// ---- Buzzer square wave: MCPWM group 0, ZERO LEDC channels, ZERO esp_timer ----
// PIN_BUZZER must never go through tone(): while ARMED the four motor drivers own all
// eight ESP32-S3 LEDC channels, so tone() cannot allocate one and fails silently. v2.3.0
// replaces the old esp_timer half-period toggle (one wake-up of the ESP_TIMER_TASK per
// edge, up to ~16 kHz of callback churn) with a hardware MCPWM generator that produces the
// 50 % square wave on its own. Group 0 is free here: the four motors use LEDC, the fan uses
// esp_timer, and nothing else touches MCPWM (a future servo must use group 1).
//
// Task rules: every MCPWM call below happens on the loop() task via hwBuzzerTick(), never
// from the 100 Hz taskControlCore1() safety task. hwBuzzerBeep()/PlaySequence()/WarnPulse()
// (called from the WebSocket handler) only record the requested pitch, so no MCPWM driver
// lock is ever taken on the control path.
constexpr uint16_t BUZ_FREQ_MIN_HZ         = 50;    // < 50 Hz is treated as "silence"
constexpr uint16_t BUZ_FREQ_MAX_HZ         = 8000;  // > 8 kHz is treated as "silence"
constexpr uint32_t BUZ_MCPWM_RES_HZ        = 1000000UL; // 1 tick = 1 us
constexpr uint32_t BUZ_MCPWM_BOOT_PERIOD   = 1000UL;    // 1 kHz placeholder, replaced per tone
constexpr uint32_t BUZ_MCPWM_PERIOD_MIN    = BUZ_MCPWM_RES_HZ / BUZ_FREQ_MAX_HZ; // 125 us
constexpr uint32_t BUZ_MCPWM_PERIOD_MAX    = BUZ_MCPWM_RES_HZ / BUZ_FREQ_MIN_HZ; // 20000 us
constexpr uint32_t BUZ_NOTE_GAP_MS         = 10UL;  // 8-15 ms soft gap between different notes

bool buzMcpwmReady = false;
mcpwm_timer_handle_t buzTimer = nullptr;
mcpwm_oper_handle_t  buzOper  = nullptr;
mcpwm_cmpr_handle_t  buzCmp   = nullptr;
mcpwm_gen_handle_t   buzGen   = nullptr;
volatile uint16_t buzWantFreqHz    = 0; // requested pitch (0 = silence)
volatile uint16_t buzAppliedFreqHz = 0; // pitch actually on the pin now (0 = forced silent)
uint32_t buzToneDueMs = 0;               // earliest ms at which a new pitch may be applied

// Builds the MCPWM tone generator. Runs once from hwInitAll() on the setup task.
// HIGH immediately after the counter wraps (EMPTY) and LOW at the half-period compare gives
// a 50 % square wave; the buzzer is low-active, so a forced HIGH means silence.
static bool buzInitMcpwm() {
  mcpwm_timer_config_t timerCfg = {};
  timerCfg.group_id = 0;
  timerCfg.clk_src = MCPWM_TIMER_CLK_SRC_DEFAULT;
  timerCfg.resolution_hz = BUZ_MCPWM_RES_HZ;
  timerCfg.period_ticks = BUZ_MCPWM_BOOT_PERIOD;
  timerCfg.count_mode = MCPWM_TIMER_COUNT_MODE_UP;
  timerCfg.flags.update_period_on_empty = true; // new period latches at the next wrap
  if (mcpwm_new_timer(&timerCfg, &buzTimer) != ESP_OK) return false;

  mcpwm_operator_config_t operCfg = {};
  operCfg.group_id = 0;
  if (mcpwm_new_operator(&operCfg, &buzOper) != ESP_OK) return false;
  if (mcpwm_operator_connect_timer(buzOper, buzTimer) != ESP_OK) return false;

  mcpwm_comparator_config_t cmpCfg = {};
  cmpCfg.flags.update_cmp_on_tez = true; // compare latches together with the period
  if (mcpwm_new_comparator(buzOper, &cmpCfg, &buzCmp) != ESP_OK) return false;

  mcpwm_generator_config_t genCfg = {};
  genCfg.gen_gpio_num = PIN_BUZZER;
  if (mcpwm_new_generator(buzOper, &genCfg, &buzGen) != ESP_OK) return false;

  mcpwm_gen_timer_event_action_t onEmpty = {};
  onEmpty.direction = MCPWM_TIMER_DIRECTION_UP;
  onEmpty.event     = MCPWM_TIMER_EVENT_EMPTY;
  onEmpty.action    = MCPWM_GEN_ACTION_HIGH;
  if (mcpwm_generator_set_action_on_timer_event(buzGen, onEmpty) != ESP_OK) return false;

  mcpwm_gen_compare_event_action_t onCompare = {};
  onCompare.direction  = MCPWM_TIMER_DIRECTION_UP;
  onCompare.comparator = buzCmp;
  onCompare.action     = MCPWM_GEN_ACTION_LOW;
  if (mcpwm_generator_set_action_on_compare_event(buzGen, onCompare) != ESP_OK) return false;

  if (mcpwm_comparator_set_compare_value(buzCmp, BUZ_MCPWM_BOOT_PERIOD / 2) != ESP_OK) return false;
  // Force the pin HIGH (silent) BEFORE the timer starts so boot cannot emit a blip.
  if (mcpwm_generator_set_force_level(buzGen, 1, true) != ESP_OK) return false;
  if (mcpwm_timer_enable(buzTimer) != ESP_OK) return false;
  if (mcpwm_timer_start_stop(buzTimer, MCPWM_TIMER_START_NO_STOP) != ESP_OK) return false;
  return true;
}

bool i2cProbe(uint8_t addr) {
  Wire.beginTransmission(addr);
  return Wire.endTransmission() == 0;
}

// Fan PWM timer callbacks (run in the ESP-IDF esp_timer task, never in an ISR):
// one periodic timer marks the 20 ms cycle start (rising edge), one one-shot timer marks
// the falling edge at duty * 200 us. Both are fully non-blocking w.r.t. loop().
void fanPwmLowEdgeCb(void*) {
  // 0 % must stay low; 100 % must stay high even if a stale falling edge was pending.
  if (cachedFanDuty < 100) digitalWrite(PIN_FAN_PWM, LOW);
}

void fanPwmPeriodCb(void*) {
  const uint8_t d = cachedFanDuty;
  if (d == 0) { digitalWrite(PIN_FAN_PWM, LOW); return; }
  if (d >= 100) { digitalWrite(PIN_FAN_PWM, HIGH); return; }
  digitalWrite(PIN_FAN_PWM, HIGH); // rising edge at t = 0 of the 20 ms cycle
  (void)esp_timer_stop(fanLowTimer); // drop a stale pending falling edge, if any
  esp_timer_start_once(fanLowTimer, static_cast<uint64_t>(d) * FAN_PWM_STEP_US);
}

// Standard I2C bus-clear: clock 9 bits so a slave stuck holding SDA low releases it, then
// issue a STOP and re-init the driver. MUST be called with i2cMutex held (Wire is torn down).
void i2cBusRecoverLocked() {
  Wire.end();
  pinMode(PIN_I2C_SCL, OUTPUT);
  pinMode(PIN_I2C_SDA, INPUT_PULLUP);
  digitalWrite(PIN_I2C_SCL, HIGH);
  delayMicroseconds(5);
  for (int i = 0; i < 9; i++) {
    digitalWrite(PIN_I2C_SCL, LOW);
    delayMicroseconds(5);
    digitalWrite(PIN_I2C_SCL, HIGH);
    delayMicroseconds(5);
  }
  pinMode(PIN_I2C_SDA, OUTPUT);
  digitalWrite(PIN_I2C_SDA, LOW);  // SDA low while SCL high -> START (resets slave bit counter)
  delayMicroseconds(5);
  digitalWrite(PIN_I2C_SCL, LOW);
  delayMicroseconds(5);
  digitalWrite(PIN_I2C_SDA, HIGH); // SDA high while SCL low
  delayMicroseconds(5);
  digitalWrite(PIN_I2C_SCL, HIGH); // -> STOP, bus idle
  delayMicroseconds(5);
  Wire.begin(PIN_I2C_SDA, PIN_I2C_SCL, 400000);
}

// One failed transfer: debounce it. Returns true once the link must be reported as down.
// MUST be called with i2cMutex held.
bool i2cNoteFailure(uint8_t& streak) {
  if (streak < 255) streak++;
  if (streak < I2C_FAIL_LIMIT) return false; // single-shot glitch: keep the last valid state
  if (streak == I2C_FAIL_LIMIT || (streak % I2C_RECOVER_RETRY_EVERY) == 0) {
    i2cBusRecoverLocked();                   // 9-SCL pulse unlock + Wire.begin() re-init
  }
  return true;
}

// True 4x quadrature PCNT decoding (Channel 0 on A-phase + Channel 1 on B-phase -> matches ENC_PPR_NOM=828)
void setupPcntUnit4x(int idx) {
  pcnt_config_t ch0 = {};
  ch0.pulse_gpio_num = ENC_PINS[idx][0];
  ch0.ctrl_gpio_num  = ENC_PINS[idx][1];
  ch0.unit           = PCNT_UNITS[idx];
  ch0.channel        = PCNT_CHANNEL_0;
  ch0.pos_mode       = PCNT_COUNT_INC;
  ch0.neg_mode       = PCNT_COUNT_DEC;
  ch0.lctrl_mode     = PCNT_MODE_REVERSE;
  ch0.hctrl_mode     = PCNT_MODE_KEEP;
  ch0.counter_h_lim  = 30000;
  ch0.counter_l_lim  = -30000;
  pcnt_unit_config(&ch0);

  pcnt_config_t ch1 = {};
  ch1.pulse_gpio_num = ENC_PINS[idx][1];
  ch1.ctrl_gpio_num  = ENC_PINS[idx][0];
  ch1.unit           = PCNT_UNITS[idx];
  ch1.channel        = PCNT_CHANNEL_1;
  ch1.pos_mode       = PCNT_COUNT_DEC;
  ch1.neg_mode       = PCNT_COUNT_INC;
  ch1.lctrl_mode     = PCNT_MODE_REVERSE;
  ch1.hctrl_mode     = PCNT_MODE_KEEP;
  ch1.counter_h_lim  = 30000;
  ch1.counter_l_lim  = -30000;
  pcnt_unit_config(&ch1);

  pcnt_set_filter_value(PCNT_UNITS[idx], 100);
  pcnt_filter_enable(PCNT_UNITS[idx]);
  pcnt_counter_pause(PCNT_UNITS[idx]);
  pcnt_counter_clear(PCNT_UNITS[idx]);
  pcnt_counter_resume(PCNT_UNITS[idx]);
}

void setDriverPinsHiZ() {
  for (int i = 0; i < 4; i++) {
    ledcDetach(MOTOR_PINS[i][0]);
    ledcDetach(MOTOR_PINS[i][1]);
    pinMode(MOTOR_PINS[i][0], INPUT);
    pinMode(MOTOR_PINS[i][1], INPUT);
  }
}

void attachDriverPwm() {
  for (int i = 0; i < 4; i++) {
    ledcAttach(MOTOR_PINS[i][0], 20000, 8);
    ledcAttach(MOTOR_PINS[i][1], 20000, 8);
    ledcWrite(MOTOR_PINS[i][0], 0);
    ledcWrite(MOTOR_PINS[i][1], 0);
  }
}
bool pwmAttached = false;
} // namespace

void hwInitAll() {
  i2cMutex = xSemaphoreCreateMutex();

  // 1. Force Q1 OFF immediately at boot (paired with external 10k pulldown)
  pinMode(PIN_Q1_PWR_EN, OUTPUT);
  digitalWrite(PIN_Q1_PWR_EN, LOW);
  setDriverPinsHiZ();
  pwmAttached = false;

  // 2. Buzzer (low-level active -> HIGH = silent)
  pinMode(PIN_BUZZER, OUTPUT);
  digitalWrite(PIN_BUZZER, HIGH);
  // 2b. Tone generator: one MCPWM group-0 timer/operator/comparator/generator pair, no
  //     LEDC channel and no esp_timer callback per edge. Pitch changes are applied from
  //     hwBuzzerTick() (loop task, Core 1 but NOT the real-time control task).
  if (!buzMcpwmReady) {
    buzMcpwmReady = buzInitMcpwm();
    if (buzMcpwmReady) {
      Serial.println(F("[BUZ] MCPWM generator ready on GPIO40"));
    } else {
      Serial.println(F("[BUZ] MCPWM init failed -> buzzer stays silent"));
      digitalWrite(PIN_BUZZER, HIGH);
    }
  }

  // 3. Fan 50Hz software PWM on GPIO 12 (0 LEDC channels used, since ESP32-S3's 8 LEDC
  //    channels are all used by 4x2 motors). Two esp_timer timers generate the 1 %-step edges.
  pinMode(PIN_FAN_PWM, OUTPUT);
  digitalWrite(PIN_FAN_PWM, LOW);
  cachedFanDuty = 0;
  cachedFanLvl  = 0;
  if (!fanTimerReady) {
    esp_timer_create_args_t periodArgs = {};
    periodArgs.callback = &fanPwmPeriodCb;
    periodArgs.dispatch_method = ESP_TIMER_TASK;
    periodArgs.name = "fan_pwm_period";
    periodArgs.skip_unhandled_events = true; // never burst-replay missed 20 ms ticks

    esp_timer_create_args_t lowArgs = {};
    lowArgs.callback = &fanPwmLowEdgeCb;
    lowArgs.dispatch_method = ESP_TIMER_TASK;
    lowArgs.name = "fan_pwm_low";

    if (esp_timer_create(&periodArgs, &fanPeriodTimer) == ESP_OK &&
        esp_timer_create(&lowArgs, &fanLowTimer) == ESP_OK &&
        esp_timer_start_periodic(fanPeriodTimer, FAN_PWM_PERIOD_US) == ESP_OK) {
      fanTimerReady = true;
    } else {
      fanTimerReady = false;
      Serial.println(F("[FAN] esp_timer create/start failed -> loop() polling fallback"));
    }
  }

  // 4. 4x PCNT Hardware Quadrature Encoders (4x mode)
  for (int i = 0; i < 4; i++) setupPcntUnit4x(i);

  // 5. Shared I2C (GY-521 + INA226)
  Wire.begin(PIN_I2C_SDA, PIN_I2C_SCL, 400000);
  imuPresent = i2cProbe(I2C_ADDR_MPU6050);
  if (imuPresent) {
    Wire.beginTransmission(I2C_ADDR_MPU6050);
    Wire.write(0x6B); Wire.write(0x00); // Wake MPU-6050
    Wire.endTransmission();
    Wire.beginTransmission(I2C_ADDR_MPU6050);
    Wire.write(0x1B); Wire.write(0x10); // ±1000 deg/s
    Wire.endTransmission();
    hwCalibrateImuZero();
  }
  inaPresent = i2cProbe(I2C_ADDR_INA226);
  if (inaPresent) {
    Wire.beginTransmission(I2C_ADDR_INA226);
    Wire.write(0x00); Wire.write(0x45); Wire.write(0x27);
    Wire.endTransmission();
  }
  imuLinkOk = imuPresent;
  inaLinkOk = inaPresent;
  imuFailStreak = 0;
  inaFailStreak = 0;

  // 6. DS18B20 removed in v1.6: the vehicle is not fitted with a temperature sensor,
  //    so no OneWire/DallasTemperature polling and no FAULT_TEMP_OFFLINE source.
}

void hwSetQ1Power(bool on) {
  if (!on) {
    if (pwmAttached) { setDriverPinsHiZ(); pwmAttached = false; }
    digitalWrite(PIN_Q1_PWR_EN, LOW);
  } else {
    digitalWrite(PIN_Q1_PWR_EN, HIGH);
    if (!pwmAttached) { attachDriverPwm(); pwmAttached = true; }
  }
}

void hwApplyMotorCommand(const MotorCommand& cmd, bool q1On) {
  if (!q1On) {
    hwSetQ1Power(false);
    return;
  }
  hwSetQ1Power(true);
  // Bench-verified v3.4: M1(FL) & M3(RL) mirrored（左侧电机装反 180°，正 PWM 需取负才能四轮同向）。
  // [T-015] USB bench 键 'e' 可做四轮符号自检，换板/换线后按一次即可确认极性没接反。
  constexpr int MOTOR_DIR_SIGN[4] = {-1, 1, -1, 1};
  for (int i = 0; i < 4; i++) {
    int p1 = MOTOR_PINS[i][0], p2 = MOTOR_PINS[i][1];
    int signedPwm = cmd.pwmOut[i] * MOTOR_DIR_SIGN[i];
    if (cmd.bridgeMode[i] == BRIDGE_BRAKE) {
      ledcWrite(p1, 255);
      ledcWrite(p2, 255);
    } else if (cmd.bridgeMode[i] == BRIDGE_COAST || signedPwm == 0) {
      ledcWrite(p1, 0);
      ledcWrite(p2, 0);
    } else if (signedPwm > 0) {
      ledcWrite(p1, signedPwm);
      ledcWrite(p2, 0);
    } else {
      ledcWrite(p1, 0);
      ledcWrite(p2, -signedPwm);
    }
  }
}

void hwReadEncodersRpm(float dtSec, float outRpm[4], int32_t outCounts[4]) {
  // 与 MOTOR_DIR_SIGN 同极性：车前进时四轮计数必须同号，否则闭环会把镜像轮当反向输入。
  // [T-015] 用 bench 键 'e' 的四轮符号自检复核（推车前进 → 期望全正）。
  constexpr int ENC_DIR_SIGN[4] = {-1, 1, -1, 1};
  for (int i = 0; i < 4; i++) {
    int16_t raw = 0;
    pcnt_get_counter_value(PCNT_UNITS[i], &raw);
    pcnt_counter_clear(PCNT_UNITS[i]);
    int32_t cnt = static_cast<int32_t>(raw) * ENC_DIR_SIGN[i];
    encAccum[i] += cnt;
    outCounts[i] = encAccum[i];
    outRpm[i] = (dtSec > 0.001f) ? (static_cast<float>(cnt) / ENC_PPR_NOM) * (60.0f / dtSec) : 0.0f;
  }
}

void hwRequestImuCalibration() {
  imuCalRequested = true;
}

bool hwProcessPendingImuCal() {
  if (!imuCalRequested) return false;
  imuCalRequested = false;
  hwCalibrateImuZero();
  return true;
}

void hwCalibrateImuZero() {
  if (!imuPresent) return;
  if (i2cMutex) xSemaphoreTake(i2cMutex, portMAX_DELAY);
  float sumGz = 0.0f, sumAx = 0.0f, sumAy = 0.0f, sumAz = 0.0f;
  int valid = 0;
  for (int i = 0; i < 100; i++) {
    Wire.beginTransmission(I2C_ADDR_MPU6050);
    Wire.write(0x3B);
    if (Wire.endTransmission(false) == 0 && Wire.requestFrom(I2C_ADDR_MPU6050, (uint8_t)14) == 14) {
      int16_t ax = (Wire.read() << 8) | Wire.read();
      int16_t ay = (Wire.read() << 8) | Wire.read();
      int16_t az = (Wire.read() << 8) | Wire.read();
      Wire.read(); Wire.read();
      Wire.read(); Wire.read();
      Wire.read(); Wire.read();
      int16_t gz = (Wire.read() << 8) | Wire.read();
      sumAx += ax / 16384.0f;
      sumAy += ay / 16384.0f;
      sumAz += az / 16384.0f;
      sumGz += (gz / 32.8f) * IMU_GZ_SIGN;
      valid++;
    }
    delay(5);
  }
  if (valid > 20) {
    gyroZBiasDps = sumGz / static_cast<float>(valid);
  gZuptState.biasDps = gyroZBiasDps;
    yawEstAccum = 0.0f;
    float gx = sumAx / static_cast<float>(valid);
    float gy = sumAy / static_cast<float>(valid);
    float gzRef = sumAz / static_cast<float>(valid);
    float gMag = sqrtf(gx * gx + gy * gy + gzRef * gzRef);
    if (gMag > 0.5f) {
      refGx = gx / gMag;
      refGy = gy / gMag;
      refGz = gzRef / gMag;
      accFiltX = refGx;
      accFiltY = refGy;
      accFiltZ = refGz;
    }
  }
  if (i2cMutex) xSemaphoreGive(i2cMutex);
}

void hwReadImu(float dtSec, float& yawRateDps, float& yawEstDeg, float& tiltDeg, bool& imuOk) {
  if (!imuPresent) { yawRateDps = 0.0f; yawEstDeg = yawEstAccum; tiltDeg = 0.0f; imuOk = false; return; }
  if (i2cMutex && xSemaphoreTake(i2cMutex, pdMS_TO_TICKS(5)) != pdTRUE) {
    // Bus busy (another task owns I2C) is NOT a sensor failure: hold the last valid state.
    yawRateDps = yawRateFilt; yawEstDeg = yawEstAccum; tiltDeg = lastTiltDeg; imuOk = imuLinkOk;
    return;
  }

  Wire.beginTransmission(I2C_ADDR_MPU6050);
  Wire.write(0x3B);
  const bool ok = (Wire.endTransmission(false) == 0) &&
                  (Wire.requestFrom(I2C_ADDR_MPU6050, (uint8_t)14) == 14);
  if (!ok) {
    const bool linkDown = i2cNoteFailure(imuFailStreak); // may run 9-SCL recovery under the mutex
    if (linkDown) imuLinkOk = false;
    if (i2cMutex) xSemaphoreGive(i2cMutex);
    // Single/double glitch: report the previous good values and the previous ok state.
    yawRateDps = yawRateFilt; yawEstDeg = yawEstAccum; tiltDeg = lastTiltDeg; imuOk = imuLinkOk;
    return;
  }
  int16_t ax = (Wire.read() << 8) | Wire.read();
  int16_t ay = (Wire.read() << 8) | Wire.read();
  int16_t az = (Wire.read() << 8) | Wire.read();
  Wire.read(); Wire.read();
  Wire.read(); Wire.read();
  Wire.read(); Wire.read();
  int16_t gz = (Wire.read() << 8) | Wire.read();
  if (i2cMutex) xSemaphoreGive(i2cMutex);

  imuFailStreak = 0;
  imuLinkOk = true;

  // 零偏自适应 + 静止归零：实现与理由见 include/imu_zupt.h（主机单测 [18]）
  yawRateDps = car::imuZuptApply(gZuptState, (gz / 32.8f) * IMU_GZ_SIGN);
  gyroZBiasDps = gZuptState.biasDps;
  yawRateFilt  = gZuptState.rateFiltDps;
  yawEstAccum += yawRateDps * dtSec;
  yawEstDeg = yawEstAccum;

  float axf = ax / 16384.0f, ayf = ay / 16384.0f, azf = az / 16384.0f;
  float mag = sqrtf(axf * axf + ayf * ayf + azf * azf);
  // Reject transient shock/impact spikes (<0.4g or >2.2g) and low-pass filter
  // gravity vector (~80ms tau at 100Hz) so motor jolt vibration cannot false-trip rollover.
  if (mag >= 0.4f && mag <= 2.2f) {
    constexpr float ACC_LPF_ALPHA = 0.12f;
    accFiltX += ACC_LPF_ALPHA * ((axf / mag) - accFiltX);
    accFiltY += ACC_LPF_ALPHA * ((ayf / mag) - accFiltY);
    accFiltZ += ACC_LPF_ALPHA * ((azf / mag) - accFiltZ);
  }
  float fMag = sqrtf(accFiltX * accFiltX + accFiltY * accFiltY + accFiltZ * accFiltZ);
  float dot = (fMag > 0.2f) ? ((accFiltX * refGx + accFiltY * refGy + accFiltZ * refGz) / fMag) : 1.0f;
  tiltDeg = (fMag > 0.2f) ? acosf(constrain(dot, -1.0f, 1.0f)) * 57.29578f : 0.0f;
  lastTiltDeg = tiltDeg;
  imuOk = true;
}

void hwReadIna226(float& vbatV, float& currA, float& pwrW, bool& sat, bool& inaOk) {
  if (!inaPresent) { vbatV = 0; currA = 0; pwrW = 0; sat = false; inaOk = false; return; }
  if (i2cMutex && xSemaphoreTake(i2cMutex, pdMS_TO_TICKS(5)) != pdTRUE) {
    // Bus busy: not a sensor failure, keep the last valid sample so no false Vbat-low fault.
    vbatV = cachedVbatV; currA = cachedCurrA; pwrW = cachedPwrW; sat = cachedCurrSat; inaOk = inaLinkOk;
    return;
  }

  auto readReg16 = [](uint8_t reg, uint16_t& val) -> bool {
    Wire.beginTransmission(I2C_ADDR_INA226);
    Wire.write(reg);
    if (Wire.endTransmission(false) != 0) return false;
    if (Wire.requestFrom(I2C_ADDR_INA226, (uint8_t)2) != 2) return false;
    val = (Wire.read() << 8) | Wire.read();
    return true;
  };
  uint16_t shuntRaw = 0, busRaw = 0;
  bool ok = readReg16(0x01, shuntRaw) && readReg16(0x02, busRaw);
  if (!ok) {
    const bool linkDown = i2cNoteFailure(inaFailStreak); // may run 9-SCL recovery under the mutex
    if (linkDown) inaLinkOk = false;
    if (i2cMutex) xSemaphoreGive(i2cMutex);
    vbatV = cachedVbatV; currA = cachedCurrA; pwrW = cachedPwrW; sat = cachedCurrSat; inaOk = inaLinkOk;
    return;
  }
  if (i2cMutex) xSemaphoreGive(i2cMutex);

  inaFailStreak = 0;
  inaLinkOk = true;

  float shuntV = static_cast<int16_t>(shuntRaw) * 2.5e-6f;
  vbatV = busRaw * 1.25e-3f;
  currA = shuntV / INA226_SHUNT_OHM;
  pwrW  = vbatV * fabsf(currA);
  sat   = fabsf(currA) >= INA226_SAT_AMP;

  cachedVbatV  = vbatV;
  cachedCurrA  = currA;
  cachedPwrW   = pwrW;
  cachedCurrSat = sat;
  inaOk = true;
}

void hwSetFanManualDuty(uint8_t dutyPct) {
  const uint8_t d = (dutyPct > 100) ? 100 : dutyPct;
  if (d == cachedFanDuty) return; // unchanged duty: never re-arm / reset the PWM state
  cachedFanDuty = d;
  cachedFanLvl = (d == 0) ? 0 : (d < 50 ? 1 : (d < 80 ? 2 : 3));

  if (!fanTimerReady) { hwTickFanPwm(); return; } // legacy polling fallback path

  // Immediate rail handling; intermediate duties are latched at the next 20 ms cycle edge.
  if (d == 0) {
    (void)esp_timer_stop(fanLowTimer);
    digitalWrite(PIN_FAN_PWM, LOW);
  } else if (d >= 100) {
    (void)esp_timer_stop(fanLowTimer);
    digitalWrite(PIN_FAN_PWM, HIGH);
  }
}

void hwTickFanPwm() {
  // The esp_timer PWM owns the pin whenever it started successfully; this hook is only a
  // fallback for the (unexpected) case where timer creation failed at boot.
  if (fanTimerReady) return;
  if (cachedFanDuty == 0 || cachedFanDuty >= 100) return; // rails are driven by hwSetFanManualDuty()
  uint32_t phaseUs = micros() % static_cast<uint32_t>(FAN_PWM_PERIOD_US);
  digitalWrite(PIN_FAN_PWM,
               (phaseUs < static_cast<uint32_t>(cachedFanDuty) * FAN_PWM_STEP_US) ? HIGH : LOW);
}

void hwUpdateThermalFan(float& tempC, uint8_t& fanDutyPct, uint8_t& fanLevel, bool& tempOk) {
  // v1.6: no DS18B20 fitted on the vehicle. Keep the exact API for main.cpp/net_ota.cpp,
  // but never poll OneWire and never report an offline sensor (so FAULT_TEMP_OFFLINE stays clear).
  hwTickFanPwm(); // no-op while the esp_timer PWM owns GPIO 12
  tempC      = HW_ASSUMED_TEMP_C;
  fanDutyPct = cachedFanDuty;
  fanLevel   = cachedFanLvl;
  tempOk     = true;
}

// File-local buzzer helpers (Note has internal linkage -> keep these static).
// None of these touch LEDC or the hardware: they only record the requested pitch. The
// MCPWM registers are written exclusively by hwBuzzerApplyState() from hwBuzzerTick().
static void hwBuzzerSilence() {
  buzWantFreqHz = 0;
  if (!buzMcpwmReady) digitalWrite(PIN_BUZZER, HIGH); // MCPWM absent: hold the pin silent
}

// Requests a free-running 50 % duty square wave on PIN_BUZZER. Invalid/out-of-range
// frequencies fall back to silence instead of a wrong pitch. A pitch change first mutes the
// buzzer and only starts the new tone after BUZ_NOTE_GAP_MS, which removes the click that a
// hard frequency step produces; repeating the same pitch keeps it running seamlessly.
static void hwBuzzerStartTone(uint16_t freqHz) {
  if (freqHz == 0 || freqHz < BUZ_FREQ_MIN_HZ || freqHz > BUZ_FREQ_MAX_HZ) {
    hwBuzzerSilence();
    return;
  }
  if (buzWantFreqHz != freqHz) buzToneDueMs = millis() + BUZ_NOTE_GAP_MS;
  buzWantFreqHz = freqHz;
}

// Applies the requested pitch to the MCPWM generator. Called from hwBuzzerTick() only.
static void hwBuzzerApplyState(uint32_t now) {
  if (!buzMcpwmReady) return;

  const uint16_t want = buzWantFreqHz;
  if (want == 0) {
    if (buzAppliedFreqHz != 0) { // silence request: force the low-active pin HIGH
      (void)mcpwm_generator_set_force_level(buzGen, 1, true);
      buzAppliedFreqHz = 0;
    }
    return;
  }
  if (buzAppliedFreqHz == want) return; // same pitch: never re-latch the generator

  if (buzAppliedFreqHz != 0) { // pitch change: mute first, then wait out the soft gap
    (void)mcpwm_generator_set_force_level(buzGen, 1, true);
    buzAppliedFreqHz = 0;
    buzToneDueMs = now + BUZ_NOTE_GAP_MS;
    return;
  }
  if (static_cast<int32_t>(now - buzToneDueMs) < 0) return; // gap still running

  uint32_t period = BUZ_MCPWM_RES_HZ / static_cast<uint32_t>(want);
  if (period < BUZ_MCPWM_PERIOD_MIN) period = BUZ_MCPWM_PERIOD_MIN;
  if (period > BUZ_MCPWM_PERIOD_MAX) period = BUZ_MCPWM_PERIOD_MAX;
  (void)mcpwm_timer_set_period(buzTimer, period);
  (void)mcpwm_comparator_set_compare_value(buzCmp, period / 2);
  (void)mcpwm_generator_set_force_level(buzGen, -1, true); // release: square wave runs
  buzAppliedFreqHz = want;
}

static void hwBuzzerPlayNote(const Note& n) {
  if (n.freq > 0) hwBuzzerStartTone(n.freq);
  else hwBuzzerSilence();
}

static BuzzerNote customSeqBuf[BUZZER_MAX_SEQ];
static size_t     customSeqLen = 0;
static size_t     customSeqIdx = 0;
static bool       buzPlayingSeq = false;

// ---- v2.3.1: streamed-song ring buffer (buzzer_stream) ----
// Pushed by the WebSocket task, popped by hwBuzzerTick() in the loop task -> guarded by
// streamMux. Only hwBuzzerApplyState() (called from the tick) writes MCPWM registers.
static BuzzerNote   streamBuf[BUZZER_STREAM_CAP];
static uint16_t     streamHead    = 0;
static uint16_t     streamCount   = 0;
static uint32_t     streamPlayed  = 0;
static bool         streamActive  = false;
static bool         streamEnded   = false;
static bool         streamPlaying = false;
static volatile bool streamEstopPending = false;
static portMUX_TYPE streamMux = portMUX_INITIALIZER_UNLOCKED;

static bool hwBuzzerStreamPop(BuzzerNote* out) {
  bool ok = false;
  portENTER_CRITICAL(&streamMux);
  if (streamCount > 0) {
    *out = streamBuf[streamHead];
    streamHead = static_cast<uint16_t>((streamHead + 1) % BUZZER_STREAM_CAP);
    streamCount--;
    streamPlayed++;
    ok = true;
  }
  portEXIT_CRITICAL(&streamMux);
  return ok;
}

void hwBuzzerBeep(uint16_t freqHz, uint16_t durMs) {
  buzPlayingSong = false;
  buzPlayingSeq  = false;
  buzPlayingWarn = false;
  if (freqHz > 0) { hwBuzzerStartTone(freqHz); buzStopMs = millis() + durMs; }
  else { hwBuzzerSilence(); buzStopMs = 0; }
}

void hwBuzzerPlayHaruhikage() {
  buzPlayingSong = true;
  buzPlayingSeq  = false;
  buzPlayingWarn = false;
  songIdx = 0;
  buzStopMs = millis();
}

void hwBuzzerPlaySequence(const BuzzerNote* notes, size_t count) {
  if (!notes || count == 0) {
    buzPlayingSeq = false;
    hwBuzzerSilence();
    return;
  }
  const size_t n = (count > BUZZER_MAX_SEQ) ? BUZZER_MAX_SEQ : count;
  for (size_t i = 0; i < n; i++) customSeqBuf[i] = notes[i];
  customSeqLen   = n;
  customSeqIdx   = 0;
  buzPlayingSong = false;
  buzPlayingWarn = false;
  buzPlayingSeq  = true;
  buzStopMs      = millis();
}

void hwBuzzerStreamBegin() {
  portENTER_CRITICAL(&streamMux);
  streamHead    = 0;
  streamCount   = 0;
  streamPlayed  = 0;
  streamActive  = true;
  streamEnded   = false;
  streamPlaying = false;
  portEXIT_CRITICAL(&streamMux);
  // Streaming takes over from any legacy source (song / sequence / warning).
  buzPlayingSeq  = false;
  buzPlayingSong = false;
  buzPlayingWarn = false;
  buzStopMs      = 0;
  hwBuzzerSilence();
}

int hwBuzzerStreamAppend(const BuzzerNote* notes, size_t count) {
  if (!notes || count == 0) return -4;
  int rc = 0;
  portENTER_CRITICAL(&streamMux);
  if (!streamActive) {
    rc = -1;
  } else if (count > BUZZER_STREAM_APPEND) {
    rc = -4;
  } else if (static_cast<uint32_t>(streamCount) + count > BUZZER_STREAM_CAP) {
    rc = -2;  // whole batch rejected, never a partial write
  } else {
    for (size_t i = 0; i < count; i++) {
      streamBuf[(streamHead + streamCount + i) % BUZZER_STREAM_CAP] = notes[i];
    }
    streamCount = static_cast<uint16_t>(streamCount + count);
    // Auto-start, or resume/start immediately when the tail has already been announced.
    if (!streamPlaying && (streamCount >= BUZZER_STREAM_START || streamEnded)) {
      streamPlaying = true;
    }
  }
  portEXIT_CRITICAL(&streamMux);
  return rc;
}

void hwBuzzerStreamEnd() {
  portENTER_CRITICAL(&streamMux);
  streamEnded = true;
  if (streamCount > 0) streamPlaying = true;  // short songs (< BUZZER_STREAM_START) must still play
  portEXIT_CRITICAL(&streamMux);
}

void hwBuzzerStreamAbort() {
  portENTER_CRITICAL(&streamMux);
  streamHead = 0;
  streamCount = 0;
  streamActive = false;
  streamEnded = false;
  streamPlaying = false;
  portEXIT_CRITICAL(&streamMux);
  buzStopMs = 0;
  hwBuzzerSilence();
}

void hwBuzzerStreamFlush() {
  portENTER_CRITICAL(&streamMux);
  streamHead = 0;
  streamCount = 0;
  streamPlaying = false;
  portEXIT_CRITICAL(&streamMux);
  hwBuzzerSilence();
}

bool hwBuzzerStreamActive() {
  return streamActive;
}

bool hwBuzzerStreamEnded() {
  return streamEnded;
}

uint16_t hwBuzzerStreamCredit() {
  uint16_t credit = 0;
  portENTER_CRITICAL(&streamMux);
  credit = static_cast<uint16_t>(BUZZER_STREAM_CAP - streamCount);
  portEXIT_CRITICAL(&streamMux);
  return credit;
}

uint16_t hwBuzzerStreamBuffered() {
  uint16_t n = 0;
  portENTER_CRITICAL(&streamMux);
  n = streamCount;
  portEXIT_CRITICAL(&streamMux);
  return n;
}

uint32_t hwBuzzerStreamPlayed() {
  uint32_t p = 0;
  portENTER_CRITICAL(&streamMux);
  p = streamPlayed;
  portEXIT_CRITICAL(&streamMux);
  return p;
}

void hwBuzzerEmergencySilence() {
  streamEstopPending = true;  // consumed by the loop task in hwBuzzerTick()
}

void hwBuzzerWarnPulse() {
  // Non-blocking: only arms the two-beep pattern, hwBuzzerTick() advances it.
  buzPlayingSong = false;
  buzPlayingSeq  = false;
  buzPlayingWarn = true;
  warnIdx = 0;
  buzStopMs = millis(); // first note starts on the next tick
}

void hwBuzzerTick() {
  uint32_t now = millis();
  if (streamEstopPending) {  // ESTOP from the control side: drop the stream and mute now
    streamEstopPending = false;
    hwBuzzerStreamAbort();
  }
  hwBuzzerApplyState(now); // only place that writes MCPWM registers (loop task, not Core1 control)
  if (buzPlayingWarn) {
    if (now >= buzStopMs) {
      if (warnIdx < WARN_LEN) {
        const Note& n = WARN_DOUBLE_BEEP[warnIdx++];
        hwBuzzerPlayNote(n);
        buzStopMs = now + n.durMs;
      } else {
        buzPlayingWarn = false;
        hwBuzzerSilence();
      }
    }
  } else if (buzPlayingSong) {
    if (now >= buzStopMs) {
      if (songIdx < SONG_LEN) {
        const Note& n = HARUHIKAGE_MOTIF[songIdx++];
        hwBuzzerPlayNote(n);
        buzStopMs = now + n.durMs;
      } else {
        buzPlayingSong = false;
        hwBuzzerSilence();
      }
    }
  } else if (buzPlayingSeq) {
    if (now >= buzStopMs) {
      if (customSeqIdx < customSeqLen) {
        const BuzzerNote& bn = customSeqBuf[customSeqIdx++];
        if (bn.freq > 0) hwBuzzerStartTone(bn.freq);
        else hwBuzzerSilence();
        buzStopMs = now + bn.durMs;
      } else {
        buzPlayingSeq = false;
        hwBuzzerSilence();
      }
    }
  } else if (streamPlaying) {
    if (now >= buzStopMs) {
      BuzzerNote bn = {};
      if (hwBuzzerStreamPop(&bn)) {
        if (bn.freq > 0) hwBuzzerStartTone(bn.freq);
        else hwBuzzerSilence();
        buzStopMs = now + (bn.durMs > 0 ? bn.durMs : 10);
      } else {
        // Underrun: stay in the stream and wait for the App to refill (credit is back to full).
        hwBuzzerSilence();
        buzStopMs = now + 10;
        bool finished = false;
        portENTER_CRITICAL(&streamMux);
        if (streamEnded) {
          streamPlaying = false;
          streamActive  = false;
          finished = true;
        }
        portEXIT_CRITICAL(&streamMux);
        if (finished) buzStopMs = 0;
      }
    }
  } else if (buzStopMs != 0 && now >= buzStopMs) {
    hwBuzzerSilence();
    buzStopMs = 0;
  }
}

void hwSetVehicleLocked(bool locked) { gVehicleLocked = locked; }

// 标定用：5 Hz 串口遥测开关（bench 键 'c'）。只影响串口打印，不参与控制。
static bool gBenchTelOn = false;

bool hwBenchTelemetryEnabled() { return gBenchTelOn; }

void hwToggleBenchTelemetry() {
  gBenchTelOn = !gBenchTelOn;
}

void hwRunUsbBenchSelfTest(char cmd) {
  if (cmd == 'c') {
    hwToggleBenchTelemetry();
    Serial.printf("[BENCH] Telemetry \%s (5 Hz, press c again to stop)\n",
                  hwBenchTelemetryEnabled() ? "ON" : "OFF");
  } else if (cmd == 'i') {
    Serial.printf("[BENCH] I2C MPU6050=%s(link=%d,fail=%u) INA226=%s(link=%d,fail=%u)\n",
                  imuPresent ? "OK" : "MISSING", imuLinkOk ? 1 : 0, (unsigned)imuFailStreak,
                  inaPresent ? "OK" : "MISSING", inaLinkOk ? 1 : 0, (unsigned)inaFailStreak);
  } else if (cmd == 'e') {
    Serial.printf("[BENCH] 4x Enc Counts: FL=%ld FR=%ld RL=%ld RR=%ld\n",
                  (long)encAccum[0], (long)encAccum[1], (long)encAccum[2], (long)encAccum[3]);
    // [T-015] 四轮符号自检：采样 2 s，期间手推车前进（或后退）。
    // 只在 LOCKED 下采样：这 2 s 会阻塞 USB 任务，ARMED 状态下等于主动制造 UDP 断流。
    if (!gVehicleLocked) {
      Serial.println(F("[BENCH] Sign check skipped (vehicle not LOCKED - press x to lock first)"));
    } else {
      int32_t startCnt[4] = {encAccum[0], encAccum[1], encAccum[2], encAccum[3]};
      Serial.println(F("[BENCH] Sign check: push the car FORWARD/BACKWARD now (2.0s)..."));
      const uint32_t scT0 = millis();
      while ((millis() - scT0) < 2000u) delay(20);
      int32_t d[4];
      uint8_t pos = 0, neg = 0, moving = 0;
      for (int i = 0; i < 4; i++) {
        d[i] = encAccum[i] - startCnt[i];
        if (d[i] >= 3) { ++pos; ++moving; }
        else if (d[i] <= -3) { ++neg; ++moving; }
      }
      Serial.printf("[BENCH] delta FL=%ld FR=%ld RL=%ld RR=%ld\n",
                    (long)d[0], (long)d[1], (long)d[2], (long)d[3]);
      if (moving < 2) {
        Serial.println(F("[BENCH] Sign check: IDLE (need >=2 wheels turning, push harder)"));
      } else if (pos == 0 || neg == 0) {
        Serial.printf("[BENCH] Sign check: PASS (moving=%u, all %s)\n",
                      (unsigned)moving, pos ? "forward(+)" : "backward(-)");
      } else {
        Serial.printf("[BENCH] Sign check: FAIL (pos=%u neg=%u) -> check ENC_DIR_SIGN / A-B wiring\n",
                      (unsigned)pos, (unsigned)neg);
      }
    }
  } else if (cmd == 't') {
    Serial.printf("[BENCH] Temp=%.1fC (fixed, DS18B20 disabled) Fan=%u%% Lv.%u FanTimer=%d\n",
                  HW_ASSUMED_TEMP_C, (unsigned)cachedFanDuty, (unsigned)cachedFanLvl,
                  fanTimerReady ? 1 : 0);
  } else if (cmd == 'b') {
    Serial.println(F("[BENCH] Playing Haruhikage motif..."));
    hwBuzzerPlayHaruhikage();
  } else if (cmd == 'k') {
    // 音色阶梯：单音纯度 / 四连音边界 / 低音区 / 高音区，全部走与 App 相同的 buzzer_seq 通路
    Serial.println(F("[BENCH] Tone ladder: 440x1500 | 4-note run | 196x1500 | high 4-note run"));
    static const BuzzerNote kToneLadder[] = {
      {440, 1500}, {0, 250},                                  // ① 单音 440Hz
      {440, 150}, {523, 150}, {587, 150}, {659, 150}, {0, 400}, // ② 中音区四连音
      {196, 1500}, {0, 250},                                  // ③ 低音 196Hz
      {880, 150}, {784, 150}, {659, 150}, {523, 150}          // ④ 高音区四连音
    };
    hwBuzzerPlaySequence(kToneLadder, sizeof(kToneLadder) / sizeof(kToneLadder[0]));
  } else if (cmd == 'w') {
    Serial.println(F("[BENCH] Double-beep warning..."));
    hwBuzzerWarnPulse();
  }
}
