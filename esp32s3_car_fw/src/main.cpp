#include <Arduino.h>
#include "car_config.h"
#include "car_state.h"
#include "hw_drivers.h"
#include "lighting_engine.h"
#include "net_ota.h"
#include "esp_ota_ops.h"

static MotionSafetyEngine gEngine;
static CarTelemetry       gTel = {};
static portMUX_TYPE       gTelMux = portMUX_INITIALIZER_UNLOCKED;
static bool               gOtaConfirmed = false;
static uint32_t           gBootMs = 0;

// UDP -> motor-apply latency probe, implemented in net_ota.cpp (Core 0 stamps the
// instant a MAC-verified control frame is accepted; Core 1 consumes that stamp
// below after hwApplyMotorCommand()).  Declared here instead of net_ota.h so the
// probe stays an internal cross-core detail.  Lock order: caller takes gTelMux
// only around gTel itself - never while calling this helper.
bool netTakeUdpRxTimestamp(uint32_t& outRxUs);

// Core 1: 100Hz Real-Time Motion Control & Safety Task
void taskControlCore1(void* pv) {
  TickType_t lastWake = xTaskGetTickCount();
  uint32_t safetyDiv = 0;
  float vbat = 0, curr = 0, pwr = 0;
  bool  currSat = false, inaOk = false, imuOk = false;

  for (;;) {
    vTaskDelayUntil(&lastWake, pdMS_TO_TICKS(10)); // 100 Hz
    uint32_t nowMs = millis();

    // Execute queued IMU calibration safely on Core 1 ONLY when Q1 is OFF.
    // One getter = one engine lock; no need for a full snapshot here.
    const SafetyState stateBeforeStep = gEngine.getSafetyState();
    if (stateBeforeStep == STATE_LOCKED || stateBeforeStep == STATE_FAULT_LATCHED) {
      hwProcessPendingImuCal();
    }

    float measRpm[4] = {0};
    int32_t counts[4] = {0};
    hwReadEncodersRpm(0.01f, measRpm, counts);

    float yawRate = 0, yawEst = 0, tiltDeg = 0;
    hwReadImu(0.01f, yawRate, yawEst, tiltDeg, imuOk);

    // 20 Hz INA226 polling inside Core 1 safety cadence
    if (++safetyDiv >= 5) {
      safetyDiv = 0;
      hwReadIna226(vbat, curr, pwr, currSat, inaOk);
    }

    bool tempOkSnap = true;
    portENTER_CRITICAL(&gTelMux);
    tempOkSnap = gTel.tempOk;
    portEXIT_CRITICAL(&gTelMux);

    nowMs = millis();
    MotorCommand cmd = gEngine.stepControl(nowMs, 0.01f, measRpm, yawRate, yawEst,
                                           tiltDeg, vbat, currSat, imuOk, tempOkSnap, inaOk);
    // One coherent snapshot (one engine lock) instead of 8 separate getters, so
    // state/profile/mode/gear/pivot/faultMask/q1Cmd can never disagree in a frame.
    const MotionSafetyEngine::Snapshot snap = gEngine.snapshot(nowMs);
    const bool q1On = snap.q1On;
    hwApplyMotorCommand(cmd, q1On);
    const uint32_t pwmDoneUs = micros();

    // Consume the newest verified UDP RX stamp (clears the pending flag, so each
    // frame yields at most one sample and localLatencyUs cannot be double-counted).
    uint32_t lastUdpRxUs = 0;
    const bool haveUdpRx = netTakeUdpRxTimestamp(lastUdpRxUs);

    portENTER_CRITICAL(&gTelMux);
    gTel.safetyState   = snap.state;
    gTel.activeProfile = snap.profile;
    gTel.activeMode    = snap.mode;
    gTel.activeGear         = snap.gear;
    gTel.activePivot        = snap.pivot;
    gTel.torqueBiasFrontPct = snap.torqueBiasFrontPct;
    gTel.activeMacroId      = snap.activeMacroId;
    gTel.q1CmdOn            = q1On;
    gTel.vbatV         = vbat;
    gTel.currA         = curr;
    gTel.currSat       = currSat;
    gTel.pwrW          = pwr;
    gTel.yawRateDps    = yawRate;
    gTel.yawEstDeg     = yawEst;
    gTel.slipEstDeg    = snap.slipEstDeg;
    gTel.faultMask     = snap.faultMask;
    // v2.3.0 (批次 7): 灯效 L4b 的真刹车 / 手刹输入（只读镜像，不改 UDP 布局）
    gTel.brakeRaw      = snap.brakeRaw;
    gTel.handbrakeOn   = snap.handbrakeOn;
    gTel.tiltDeg = tiltDeg;
    gTel.imuOk         = imuOk;
    gTel.inaOk         = inaOk;
    for (int i = 0; i < 4; i++) gTel.wheelRpm[i] = measRpm[i];
    if (haveUdpRx && pwmDoneUs >= lastUdpRxUs) {
      const uint32_t latencyUs = pwmDoneUs - lastUdpRxUs;
      // Publish only plausible, non-zero samples (rejects a stamp newer than
      // pwmDoneUs as well as a control-task stall longer than 50 ms).
      if (latencyUs > 0 && latencyUs < 50000) gTel.localLatencyUs = latencyUs;
    }
    portEXIT_CRITICAL(&gTelMux);

    // OTA Boot Health Check (active when built with espidf+arduino + CONFIG_BOOTLOADER_APP_ROLLBACK_ENABLE=y)
    if (!gOtaConfirmed && (nowMs - gBootMs >= 5000)) {
      if (digitalRead(PIN_Q1_PWR_EN) == LOW && netIsApStarted()) {
        esp_ota_mark_app_valid_cancel_rollback();
        gOtaConfirmed = true;
      }
    }
  }
}

// Core 1: 50 FPS Lighting Engine (same core as lightingInit() & away from Core 0 Wi-Fi ISRs)
void taskLightingCore1(void* pv) {
  lightingInit();
  TickType_t lastWake = xTaskGetTickCount();
  for (;;) {
    vTaskDelayUntil(&lastWake, pdMS_TO_TICKS(20)); // 50 Hz: smooth & leaves ample RMT/CPU headroom
    CarTelemetry snap;
    portENTER_CRITICAL(&gTelMux);
    snap = gTel;
    portEXIT_CRITICAL(&gTelMux);
    // v2.3.1：驾驶模式变化时套用该模式绑定的灯效（会话主题语义，不写 NVS）
    netOtaNoteActiveMode(snap.activeMode);
    NetRuntimeConfig ui = netGetUiConfig();
    LightMatrixOverlay mat;
    mat.enabled = ui.matrix.enabled;
    mat.color   = ui.matrix.color;
    for (uint8_t r = 0; r < MATRIX_ROWS; r++) mat.rows[r] = ui.matrix.rows[r];
    portENTER_CRITICAL(&gTelMux);
    gTel.matrixEnabled = ui.matrix.enabled;
    portEXIT_CRITICAL(&gTelMux);
    lightingSetAppLinked(netHasWsClient()); // v2.3.2-rc5：锁车呼吸按 App 在线态换色
    lightingRenderFrame(snap, ui.lightMode, ui.lightBrightness, ui.turnSignal,
                        ui.lightColor, ui.lightPattern, ui.lightSpeed, &mat);
  }
}

void setup() {
  Serial.begin(115200);
  gBootMs = millis();
  gTel.tempOk = true;
  hwInitAll();
  netOtaInit(&gEngine, &gTel, &gTelMux);

  xTaskCreatePinnedToCore(taskControlCore1,  "TaskControl",  6144, nullptr, 4, nullptr, 1);
  xTaskCreatePinnedToCore(taskLightingCore1, "TaskLighting", 6144, nullptr, 2, nullptr, 1);
  Serial.printf("ESP32-S3 4WD RC Firmware v%s Ready. USB Bench Keys: [i]=I2C [e]=Encoders [t]=Temp/INA [b]=Buzzer\n",
                FW_VERSION_STR);
}

void loop() {
  netOtaLoop();
  // v2.3.1: an ESTOP latch must silence the buzzer immediately (streaming songs included).
  if ((gEngine.getFaultMask() & FAULT_ESTOP) != 0 && hwBuzzerStreamActive()) {
    hwBuzzerEmergencySilence();
  }
  hwBuzzerTick();
  hwSetVehicleLocked(gEngine.getSafetyState() == STATE_LOCKED);
  // Fan policy: a locked / latched car must not keep blowing. Force 0 % in LOCKED and
  // FAULT_LATCHED; only ARMED / SOFT_BRAKE pass the UI duty through. No deep sleep here,
  // so the SoftAP stays reachable for wake-up.
  const SafetyState fanState = gEngine.getSafetyState();
  const bool fanForcedOff = (fanState == STATE_LOCKED || fanState == STATE_FAULT_LATCHED);
  const uint8_t fanDutyReq =
      fanForcedOff ? static_cast<uint8_t>(0)
                   : static_cast<uint8_t>(netGetUiConfig().fanDutyPct);
  hwSetFanManualDuty(fanDutyReq);

  float tempC = 0; uint8_t fanDuty = 0, fanLvl = 0; bool tempOk = true;
  hwUpdateThermalFan(tempC, fanDuty, fanLvl, tempOk);
  portENTER_CRITICAL(&gTelMux);
  gTel.tempC      = tempC;
  gTel.fanDutyPct = fanDuty;
  gTel.fanLevel   = fanLvl;
  gTel.tempOk     = tempOk;
  portEXIT_CRITICAL(&gTelMux);

  while (Serial.available() > 0) {
    hwRunUsbBenchSelfTest(static_cast<char>(Serial.read()));
  }
  delay(2);
}
