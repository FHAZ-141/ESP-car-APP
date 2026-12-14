#pragma once
#include <stdint.h>
#include "car_state.h"

void hwInitAll();
void hwSetQ1Power(bool on);
void hwApplyMotorCommand(const MotorCommand& cmd, bool q1On);
void hwReadEncodersRpm(float dtSec, float outRpm[4], int32_t outCounts[4]);

// Thread-safe IMU calibration: WebSocket calls hwRequestImuCalibration(), Core 1 executes hwProcessPendingImuCal()
void hwRequestImuCalibration();
bool hwProcessPendingImuCal();
void hwCalibrateImuZero();

// I2C reads are debounced: a single failed transfer holds the last valid state and only
// I2C_FAIL_LIMIT consecutive failures report imuOk/inaOk = false (and trigger bus recovery).
void hwReadImu(float dtSec, float& yawRateDps, float& yawEstDeg, float& tiltDeg, bool& imuOk);
void hwReadIna226(float& vbatV, float& currA, float& pwrW, bool& sat, bool& inaOk);

// Fan: 50 Hz / 1 %-step software PWM on PIN_FAN_PWM (GPIO 12) driven by esp_timer.
// GPIO 12 never allocates an LEDC channel (all 8 are used by the 4x2 motor drivers).
// hwSetFanManualDuty() is idempotent - an unchanged duty does not re-arm the timer.
void hwSetFanManualDuty(uint8_t dutyPct);
// Legacy compatibility hook: no-op while the esp_timer PWM is running (fallback poll otherwise).
void hwTickFanPwm();
// v1.6: no DS18B20 on the vehicle. Keeps the API, returns 25.0 C / cached fan state / tempOk = true
// so FAULT_TEMP_OFFLINE can never be raised.
void hwUpdateThermalFan(float& tempC, uint8_t& fanDutyPct, uint8_t& fanLevel, bool& tempOk);

struct BuzzerNote {
  uint16_t freq;
  uint16_t durMs;
};

void hwBuzzerBeep(uint16_t freqHz, uint16_t durMs);
void hwBuzzerPlayHaruhikage();
void hwBuzzerPlaySequence(const BuzzerNote* notes, size_t count);
// Non-blocking two-beep warning (1800 Hz 80 ms -> 60 ms silence -> 1800 Hz 80 ms),
// advanced by hwBuzzerTick().
void hwBuzzerWarnPulse();
void hwBuzzerTick();

// v2.3.1 streamed song playback (buzzer_stream). All functions are non-blocking;
// hwBuzzerTick() consumes the ring buffer. Notes are pushed from the WebSocket task,
// so the implementation guards the ring with its own critical section.
void hwBuzzerStreamBegin();                                   // reset ring + take over playback
int  hwBuzzerStreamAppend(const BuzzerNote* notes, size_t count); // 0 ok, -1 not active, -2 overflow, -4 bad batch
void hwBuzzerStreamEnd();                                     // no more data (flushes tail, starts short songs)
void hwBuzzerStreamAbort();                                   // stop + clear + silence
void hwBuzzerStreamFlush();                                   // drop unplayed notes, keep session
bool     hwBuzzerStreamActive();
bool     hwBuzzerStreamEnded();
uint16_t hwBuzzerStreamCredit();                              // free slots in the ring
uint16_t hwBuzzerStreamBuffered();                            // notes still queued
uint32_t hwBuzzerStreamPlayed();                              // monotonic consumed-note counter
void hwBuzzerEmergencySilence();                              // ESTOP hook: abort stream on next tick

void hwSetVehicleLocked(bool locked);
void hwRunUsbBenchSelfTest(char cmd);
bool hwBenchTelemetryEnabled();
void hwToggleBenchTelemetry();
