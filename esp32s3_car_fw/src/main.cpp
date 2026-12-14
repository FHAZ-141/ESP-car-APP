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
  // T-002：低电提示沿用与 lighting_engine.cpp 相同的 10.2V/10.6V 滞回，
  // 且忽略台架 USB 的 0V 读数；只作为覆盖层输入，不写 NVS。
  bool lowBatLatched = false;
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
    const bool appLinked = netHasWsClient();
    lightingSetAppLinked(appLinked); // v2.3.2-rc5：锁车呼吸按 App 在线态换色

    // ---- T-002 每帧状态字：值全部取自本任务已有的快照/配置，缺值给安全默认 ----
    if (snap.vbatV > 1.0f) {
      if (!lowBatLatched && snap.vbatV < 10.2f) lowBatLatched = true;
      else if (lowBatLatched && snap.vbatV >= 10.6f) lowBatLatched = false;
    } else {
      lowBatLatched = false;
    }
    const float meanRpm = 0.25f * (snap.wheelRpm[0] + snap.wheelRpm[1] +
                                   snap.wheelRpm[2] + snap.wheelRpm[3]);
    const bool driftGate =
        (snap.safetyState == STATE_ARMED) &&
        (snap.activeProfile == PROFILE_DRIFT) &&
        (snap.activeMode == MODE_DRIFT_FORZA) &&
        ((snap.yawRateDps > 25.0f || snap.yawRateDps < -25.0f) ||
         (snap.slipEstDeg > 8.0f  || snap.slipEstDeg < -8.0f));
    LightStateOverlay st;  // 其余未列出字段保持安全默认（false / -1 / 0 / true）
    st.fault      = (snap.safetyState == STATE_FAULT_LATCHED);
    st.locked     = (snap.safetyState == STATE_LOCKED);
    st.softBrake  = (snap.safetyState == STATE_SOFT_BRAKE);
    st.lowBattery = lowBatLatched;
    st.turnSignal = ui.turnSignal;
    st.hazard     = (ui.turnSignal == 3);
    // snap.brakeRaw / snap.handbrakeOn 是 Core0 lastPkt_ 的同帧只读镜像（见 taskControlCore1）
    st.realBrake  = (snap.brakeRaw > 50u);
    st.handbrake  = snap.handbrakeOn;
    st.reverse    = (meanRpm < -20.0f);
    st.driftSlip  = driftGate;
    st.unlockProgress = lightingGetUnlockProgress();
    st.appLinked  = appLinked;
    lightingSetStateOverlay(st);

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
  Serial.printf("ESP32-S3 4WD RC Firmware v%s Ready. USB Bench Keys: [i]=I2C [e]=Encoders [t]=Temp/INA [b]=Buzzer [c]=Telemetry [k]=ToneLadder\n",
                FW_VERSION_STR);
}

void loop() {
  netOtaLoop();
  // v2.3.1: an ESTOP latch must silence the buzzer immediately (streaming songs included).
  if ((gEngine.getFaultMask() & FAULT_ESTOP) != 0 && hwBuzzerStreamActive()) {
    hwBuzzerEmergencySilence();
  }
  hwBuzzerTick();

  // 标定用遥测（bench 键 'c' 开关，5 Hz）：只读 gTel，不参与任何控制决策。
  if (hwBenchTelemetryEnabled()) {
    static uint32_t lastTelPrintMs = 0;
    const uint32_t nowMs = millis();
    if (nowMs - lastTelPrintMs >= 200u) {
      lastTelPrintMs = nowMs;
      Serial.printf(
          "[TEL] t=%lu st=%u md=%u gr=%u rpm=%d,%d,%d,%d yaw=%.1f est=%.1f slip=%.1f "
          "vb=%.2f ia=%.2f brk=%u hb=%u\n",
          (unsigned long)nowMs, (unsigned)gTel.safetyState, (unsigned)gTel.activeMode,
          (unsigned)gTel.activeGear,
          (int)lroundf(gTel.wheelRpm[0]), (int)lroundf(gTel.wheelRpm[1]),
          (int)lroundf(gTel.wheelRpm[2]), (int)lroundf(gTel.wheelRpm[3]),
          (double)gTel.yawRateDps, (double)gTel.yawEstDeg, (double)gTel.slipEstDeg,
          (double)gTel.vbatV, (double)gTel.currA, (unsigned)gTel.brakeRaw,
          gTel.handbrakeOn ? 1u : 0u);
    }
  }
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
