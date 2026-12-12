# ESP32-S3 四驱小车 · 灯效开发交接手册（Agent Handoff Guide）

- **交付基线**：`FW_VERSION_STR = "2.3.2-rc8"` / `FW_VERSION_CODE = 238U`
- **交付范围**：
  1. **已有灯效重构（Mode 0..7）**：统一「`bg` 底光 / `primary` 主光 / `secondary` 高光」三色视觉分工、修复 Mode 6 无视 `bg`/色相跳变与 Mode 0/1 硬混白、实现 Mode 7 等静止可预览，并为全部 8 个旧模式补齐 `CarTelemetry` 运动状态联动。
  2. **新增 4 个 L0 基灯模式（Mode 8..11）**：`8 参量像素`、`9 矩阵微雨`、`10 骑士扫描`、`11 离心光翼`，将 `LIGHT_MODE_COUNT` 扩至 `12`（`0..11`）。
  3. **主机单测 + 全仓同步清单 + App 配色体验升级建议**。
- **打包前实测状态**：已在独立 2.3.2-rc8 兼容主机测试壳中通过 `g++ -std=c++17 -O2 -Wall -Wextra -Werror` 编译（0 警告）及 **104/104 项断言全绿**。

## 1. 压缩包文件清单（Manifest）

| 包内路径 | 编码 / 换行 | 用途 |
| --- | --- | --- |
| `README_AGENT_HANDOFF.md` | UTF-8 / LF | 本交接手册：改动总览、分步合入流程、防坑核查项与验证命令 |
| `patch/lighting_modes_rc8_patch.cpp` | UTF-8 / LF | 完整 C++ 实现（Mode 0..7 升级版 + Mode 8..11 纯函数与薄包装 + 片段 A–E 注册/上限代码） |
| `tests/test_lighting_modes_8_11_snippet.cpp` | UTF-8 / LF | 可直接追加至 `test/test_firmware_host.cpp` 的主机单测代码 |
| `docs/sync_checklist_and_merge_guide.md` | UTF-8 / LF | 规格 §4.3 逐行全仓同步对照表、Android App Kotlin 代码片段、6 套一键主题预设与 §8 验收清单 |
| `docs/esp32s3_lighting_modes_8_11_plan.md` | UTF-8 / LF | 完整设计定稿、冲突审计结论、全员三色/遥测映射总表与 Phase 1–6 进度日志 |
| `SHA256SUMS.txt` | UTF-8 / LF | 上述全部文件的 SHA-256 校验码与字节数 |

## 2. 接手 Agent 分步合入流程（Merge Runbook）

请严格按以下顺序合入仓库（根路径：`E:\esp32s3_car_fw_v1.6\esp32s3_car_fw\` 与 `E:\esp32s3_car_fw_v1.6\app\`）：

1. **Step 1 · 核对仓库基线（合入前必做）**
   - 确认 `include/car_config.h:9-14` 为 `2.3.2-rc8` / `238U`。
   - 确认 `src/lighting_engine.cpp` 已含 `gModePal`、`gActivePal`、`idxUnderR(y) = 32 + y`（而非旧版 v2.2 的 `47 - y`）、L4b 真刹车/手刹及 L8 解锁进度。
2. **Step 2 · 定义全局上限常量**
   - 在 `include/car_config.h` 紧邻 `LED_TOTAL_COUNT` 处添加：`constexpr uint8_t LIGHT_MODE_COUNT = 12;`（见 `patch/lighting_modes_rc8_patch.cpp` 片段 A）。
3. **Step 3 · 更新 `src/lighting_engine.cpp`**
   - 在 `LightingClockState`（`:50-77`）新增 4 个相位：`pixelPhase`、`rainPhase`、`scannerPhase`、`gforcePhase`（初值 `0.0f`，片段 B）。
   - 将 `gModePal[8]` / `gModePalCustom[8]` / `kDefault[8]` 扩容到 `LIGHT_MODE_COUNT`，初值使用 `kFactoryModePalettes[LIGHT_MODE_COUNT]`（片段 C）。
   - 将 `patch/lighting_modes_rc8_patch.cpp` 中的只读遥测归一化辅助函数、Mode 0..7 升级函数、Mode 8..11 主函数与薄包装置入 `namespace { ... }` 内（`:47..901` 之间）。
   - 替换 `:997-1008` 的 `gActivePal` 掩码（去掉 `& 0x07u`）与 `switch (lightMode)`（片段 D）。
   - 替换 `:1068-1099` 全部 5 个配色 API 的 `& 0x07u` 与 `< 8` 为 `< LIGHT_MODE_COUNT`（片段 E）。
4. **Step 4 · 同步网络协议、NVS 与头文件**
   - 按 `docs/sync_checklist_and_merge_guide.md` §1 逐行更新 `src/net_ota.cpp` 与 `include/net_ota.h`：
     - `constrain(..., 0, 7)` → `constrain(..., 0, LIGHT_MODE_COUNT - 1)`
     - `ModePalBlob` 三个 `[8]`、`custom[8]` 与循环 `< 8` → `LIGHT_MODE_COUNT`
     - `modeLightBind[i] > 5` → `modeLightBind[i] >= LIGHT_MODE_COUNT`（**切勿改数组长度 8**）
5. **Step 5 · 合入主机单测**
   - 将 `tests/test_lighting_modes_8_11_snippet.cpp` 追加到 `test/test_firmware_host.cpp` 的 `main()` 中并运行。
6. **Step 6 · 同步 Android App、文档与契约测试**
   - 更新 `CarProtocolConfig.kt`（追加 4 项 `LIGHT_MODE_NAMES`）与 `CockpitDrawer.kt`（追加 4 项 `[主, 辅, 底]` `BuiltinModeColors`，并推荐同步改色槽标签为「底光/主光/高光」+ 6 套一键预设）。
   - 更新 `docs/CAR_INTERFACE_AND_FEATURES.md`（`:99,221,241,271`）的 `0..7` → `0..11`。
   - 更新 `scripts/test_app_fw_contract.py:212` 的 `check('0..7' in doc, ...)` → `check('0..11' in doc, ...)`。

## 3. 接手 Agent 必须检查的注意事项与高危防坑点

1. **旧版 rc6 逐像素回归测试冲突检查（高优先级）**
   - 仓库 `test/test_firmware_host.cpp:1265-1319` 附近若存在针对旧版 Mode 0..7 的“出厂逐像素硬快照”断言，由于本次已对 Mode 0..7 做了三色清晰化与运动联动重构（例如修复 Mode 6 无视 `bg` 与 HSV 跳色、去除 Mode 0/1 硬混白、Mode 7 静止保底可预览），旧快照必然会产生预期内的像素差异。
   - **处理策略**：先确认该旧测试是做“reset:true 后与当前出厂帧一致”（动态对照，无需改）还是“与 rc6 硬编码像素表一致”（若是后者，需向用户确认：更新旧快照，或仅先合入 Mode 8..11 保持 Mode 0..7 原实现）。
2. **`modeLightBind` 数组长度切勿误改**
   - `src/net_ota.cpp` 中 `modeLightBind[8]` 的长度 `8` 代表**驾驶模式数量**，不是灯效数量！只放开元素值上限判断（`> 5` → `>= LIGHT_MODE_COUNT`），数组长度必须保持 `8`。
3. **规格 §7.1 伪代码类型笔误已修正**
   - 原规格 §7.1 示例中将 `rgbFromHex(...)` 塞进了 `LightModePalette{...}`，实际 `LightModePalette` 字段是 `uint32_t`。本补丁的薄包装已修正为直接透传 `*gActivePal` / `kFactoryPaletteForXxx`，合入时请原样保留，不要改回伪代码写法。
4. **安全层与对外 API 绝对红线**
   - 禁止修改 `include/lighting_engine.h` 的任何函数签名。
   - 禁止改动 L0.5（尾部字模）、L1（漂移箭头 `addSat`）、L2（倒车）、L3（转向）、L4/L4b（刹车/手刹）、L5b（锁车 45 上限）、L6（低电 100 上限）、L7（故障抢占）、L8（解锁进度 96 上限）。
   - Mode 11 `离心光翼` 尾矩阵亮度已硬限 `<= 0.58`，合入后请勿擅自调高，以免与 L1 漂移箭头 `addSat` 叠加过曝。
5. **NVS `lm_col` 扩容升级行为**
   - `ModePalBlob` 从 `[8]` 扩至 `[12]` 后，老机器首次升级因 blob 长度变化会被 `loadUiCfgFromNvs()` 忽略并回退到 12 项出厂色；合入后需按 §8 验证回读 `get_cfg.lightPalettes` 正常返回 12 项且不崩。
6. **真机待确认项（规格 §10 未确认清单）**
   - 尾矩阵实际装车朝向（`col=0/17` 与 `row=0/3` 视角）、`UNDERGLOW_FLIP_LEFT/RIGHT` 方向、ESP32-S3 真机单帧实测耗时（目标 ≤ 2 ms）、`LED_MAX_MA = 1500` 下实车观感与压降，均须在真机上实测复核。

## 4. 合并后必跑验证命令

```bash
# 1. 固件编译（无新警告）
pio run -e esp32s3_car

# 2. 主机单测（按仓库现有命令编译运行 test/test_firmware_host.cpp）
g++ -std=c++17 -O2 -Wall -Wextra test/test_firmware_host.cpp src/lighting_engine.cpp src/lighting_matrix.cpp -Iinclude -o test_host && ./test_host

# 3. App-固件契约测试
python scripts/test_app_fw_contract.py
```
