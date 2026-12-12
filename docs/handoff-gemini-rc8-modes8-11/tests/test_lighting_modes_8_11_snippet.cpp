  // -------------------------------------------------------------------------
  section("Light modes 0..11: coverage, dtSec parity, palette reactivity, motion & safety");
  {
    CarTelemetry tel{};
    tel.safetyState   = STATE_ARMED; // 避开 L5b/L7 抢占，才能看到 L0
    tel.activeProfile = PROFILE_MECANUM;
    tel.activeMode    = MODE_MECANUM_STD;
    tel.vbatV         = 11.8f;

    LightRgb leds[LED_TOTAL_COUNT];
    lightingResetModePalettes();

    // 1) 全覆盖与亮度返回语义：mode 0..11 均必须点亮前脸、左底、右底、尾矩阵
    for (uint8_t mode = 0; mode < LIGHT_MODE_COUNT; mode++) {
      lightingResetClock();
      const uint8_t eff = lightingComputeFrame(leds, tel, 0.02f, mode, 255, 0);
      CHECK(eff <= 255);
      bool front = false, underLeft = false, underRight = false, rear = false;
      for (uint16_t i = 0; i < 16; i++)   if (leds[i].r || leds[i].g || leds[i].b) front = true;
      for (uint16_t i = 16; i < 32; i++)  if (leds[i].r || leds[i].g || leds[i].b) underLeft = true;
      for (uint16_t i = 32; i < 48; i++)  if (leds[i].r || leds[i].g || leds[i].b) underRight = true;
      for (uint16_t i = 48; i < LED_TOTAL_COUNT; i++) if (leds[i].r || leds[i].g || leds[i].b) rear = true;
      CHECK(front && underLeft && underRight && rear);
    }

    // 2) dtSec 相位推进一致性：全部模式 10 帧×0.02s 与 2 帧×0.10s 逐像素一致
    for (uint8_t mode = 0; mode < LIGHT_MODE_COUNT; mode++) {
      LightRgb a[LED_TOTAL_COUNT], b[LED_TOTAL_COUNT];
      lightingResetClock();
      for (int i = 0; i < 10; i++) lightingComputeFrame(a, tel, 0.02f, mode, 200, 0);
      lightingResetClock();
      for (int i = 0; i < 2; i++)  lightingComputeFrame(b, tel, 0.10f, mode, 200, 0);
      bool same = true;
      for (uint16_t i = 0; i < LED_TOTAL_COUNT; i++) {
        if (a[i].r != b[i].r || a[i].g != b[i].g || a[i].b != b[i].b) {
          same = false;
          break;
        }
      }
      CHECK(same);
    }

    // 3) 安全层不被新灯效破坏（L7 故障抢占）
    for (uint8_t mode = 8; mode < LIGHT_MODE_COUNT; mode++) {
      lightingResetClock();
      CarTelemetry fault{};
      fault.safetyState = STATE_FAULT_LATCHED;
      lightingComputeFrame(leds, fault, 0.02f, mode, 200, 0);
      CHECK((leds[0].r == 255 || leds[0].r == 18) && leds[0].g == 0 && leds[0].b == 0);
    }

    // 4) 不越界：末尾哨兵灯珠必须保持原值
    for (uint8_t mode = 8; mode < LIGHT_MODE_COUNT; mode++) {
      LightRgb guard[LED_TOTAL_COUNT + 1];
      for (uint16_t i = 0; i <= LED_TOTAL_COUNT; i++) guard[i] = LightRgb{7, 7, 7};
      lightingResetClock();
      lightingComputeFrame(guard, tel, 0.02f, mode, 200, 0);
      CHECK(guard[LED_TOTAL_COUNT].r == 7 &&
            guard[LED_TOTAL_COUNT].g == 7 &&
            guard[LED_TOTAL_COUNT].b == 7);
    }

    // 5) 出厂色回归与全员三色改色实效性检查（mode 0..11 的 bg / primary / secondary 均生效）
    for (uint8_t mode = 0; mode < LIGHT_MODE_COUNT; mode++) {
      CHECK(!lightingModePaletteCustomized(mode));
      const uint8_t pat = (mode == 4) ? 2u : 1u; // Mode 4 用跑马验证三色槽
      LightRgb baseFrame[LED_TOTAL_COUNT], bgFrame[LED_TOTAL_COUNT];
      LightRgb priFrame[LED_TOTAL_COUNT], secFrame[LED_TOTAL_COUNT];

      lightingResetClock();
      lightingComputeFrame(baseFrame, tel, 0.05f, mode, 220, 0, 0x00D4FFu, pat, 5);

      lightingSetModePalette(mode, 0x401060u, 0xE6A83Au, 0xFFF2CCu);
      CHECK(lightingModePaletteCustomized(mode));
      lightingResetClock();
      lightingComputeFrame(bgFrame, tel, 0.05f, mode, 220, 0, 0x00D4FFu, pat, 5);

      lightingSetModePalette(mode, 0x401060u, 0x10B0FFu, 0xFFF2CCu);
      lightingResetClock();
      lightingComputeFrame(priFrame, tel, 0.05f, mode, 220, 0, 0x00D4FFu, pat, 5);

      lightingSetModePalette(mode, 0x401060u, 0x10B0FFu, 0xFF2080u);
      lightingResetClock();
      lightingComputeFrame(secFrame, tel, 0.05f, mode, 220, 0, 0x00D4FFu, pat, 5);

      bool diffBg = false, diffPri = false, diffSec = false;
      for (uint16_t i = 0; i < LED_TOTAL_COUNT; i++) {
        if (baseFrame[i].r != bgFrame[i].r || baseFrame[i].g != bgFrame[i].g || baseFrame[i].b != bgFrame[i].b) diffBg = true;
        if (bgFrame[i].r != priFrame[i].r || bgFrame[i].g != priFrame[i].g || bgFrame[i].b != priFrame[i].b) diffPri = true;
        if (priFrame[i].r != secFrame[i].r || priFrame[i].g != secFrame[i].g || priFrame[i].b != secFrame[i].b) diffSec = true;
      }
      CHECK(diffBg && diffPri && diffSec);
      lightingResetModePalette(mode);
      CHECK(!lightingModePaletteCustomized(mode));
    }

    // 6) 运动状态联动检查：车速/偏航/侧滑变化必须反映到帧输出（mode 0..11 全覆盖）
    CarTelemetry moving = tel;
    moving.activeProfile = PROFILE_DRIFT;
    moving.activeMode    = MODE_DRIFT_NORMAL;
    moving.wheelRpm[0]   = 320.0f;
    moving.wheelRpm[1]   = 260.0f;
    moving.wheelRpm[2]   = 310.0f;
    moving.wheelRpm[3]   = 250.0f;
    moving.yawRateDps    = 110.0f;
    moving.slipEstDeg    = 24.0f;

    for (uint8_t mode = 0; mode < LIGHT_MODE_COUNT; mode++) {
      LightRgb idleF[LED_TOTAL_COUNT], moveF[LED_TOTAL_COUNT];
      lightingResetClock();
      for (int i = 0; i < 5; i++) lightingComputeFrame(idleF, tel, 0.02f, mode, 220, 0);
      lightingResetClock();
      for (int i = 0; i < 5; i++) lightingComputeFrame(moveF, moving, 0.02f, mode, 220, 0);
      bool changed = false;
      for (uint16_t i = 0; i < LED_TOTAL_COUNT; i++) {
        if (idleF[i].r != moveF[i].r || idleF[i].g != moveF[i].g || idleF[i].b != moveF[i].b) {
          changed = true;
          break;
        }
      }
      CHECK(changed);
    }
  }
  endSection();
