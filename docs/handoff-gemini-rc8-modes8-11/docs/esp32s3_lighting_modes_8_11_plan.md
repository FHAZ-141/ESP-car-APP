# ESP32-S3 四驱小车 · 灯效开发与优化计划（Mode 0–7 改色优化 + Mode 8–11 新增）

* **固件基线**：`FW_VERSION_STR = "2.3.2-rc8"` / `FW_VERSION_CODE = 238U`
* **规格依据**：`灯效开发规格-外部生成器版.md`（含 §3.3 遥测映射、§3.4 参数范围、附录 A）
* **开发目标**：
  1. 重构现有 `mode 0..7` 对三色调色板（`bg / primary / secondary`）的消费方式，建立「底光 / 主光 / 高光」明确分工、静止可预览与全员运动状态联动。
  2. 新增 4 个 L0 基灯模式（`mode 8..11`），将 `LIGHT_MODE_COUNT` 扩至 `12`（范围 `0..11`）。
  3. 输出可直接合并进 2.3.2-rc8 固件的 C++ 代码、全仓注册同步清单、主机单测与统一 Agent 交接压缩包。
* **最近更新**：2026-12-12（Phase 2–5 及统一交接 ZIP 包导出与格式/禁用项/CRC 全检完成）

## 1. 总体进度追踪

| 阶段 | 任务内容 | 状态 | 备注 |
| ----- | ----- | ----- | ----- |
| **Phase 1** | 硬件/安全层约束消化、灯效调研、与现有 `0..7` 冲突审计与 4 模式定稿 | `[x]` 已完成 | 淘汰“涡轮过载”，调整 3 组出厂配色避开冲突 |
| **Phase 1.5** | 现有 `0..7` 灯光效果源码级审计与三色调色痛点根因分析 | `[x]` 已完成 | 已定位 4 大根因并制定全车统一「底光/主光/高光」分工规范 |
| **Phase 2** | 编写 Mode 8（`参量像素`）与 Mode 9（`矩阵微雨`）主渲染函数 + 薄包装 | `[x]` 已完成 | 已写入 `lighting_modes_rc8_patch.cpp`，纯函数解析式 |
| **Phase 3** | 编写 Mode 10（`骑士扫描`）与 Mode 11（`离心光翼`）主渲染函数 + 薄包装 | `[x]` 已完成 | 已写入 `lighting_modes_rc8_patch.cpp`，Mode 11 尾阵硬限 <=0.58 给 L1 留余量 |
| **Phase 4** | 输出现有 `0..7` 改色与运动联动补丁 + `LightingClockState`/`switch` 注册 + §4.3 全仓同步表 | `[x]` 已完成 | 补丁见 `lighting_modes_rc8_patch.cpp`，全仓同步表与 App 预设见 `sync_checklist_and_merge_guide.md` |
| **Phase 5** | 输出 `test/test_firmware_host.cpp` 主机单测 + VM `g++` 实测验证 + 统一 ZIP 交接包 | `[x]` 已完成 | 单测 **104/104 全绿、零警告**；已打包 `esp32s3_lighting_handoff_rc8_modes_0_11.zip` 并通过编码/禁用项/CRC 全检 |
| **Phase 6** | 下游 Agent 合入固件仓、PlatformIO 编译、契约测试与真机验收 | `[/]` 待执行 | 按包内 `README_AGENT_HANDOFF.md` 与 `sync_checklist_and_merge_guide.md` 执行 |

## 2. 交付物清单

| 文件名 | 用途 | 验证状态 |
| ----- | ----- | ----- |
| `esp32s3_lighting_handoff_rc8_modes_0_11.zip` | 面向下游 Agent 的统一交接包（含 `README_AGENT_HANDOFF.md`、补丁、单测、同步清单、进度计划与 `SHA256SUMS.txt`） | UTF-8/LF、禁用项、CRC、104 项单测全通过 |
| `lighting_modes_rc8_patch.cpp` | Mode 0..7 改色/运动升级版 + Mode 8..11 新增灯效 + `gClk`/出厂色/`switch`/API 上限片段 | `g++ -Wall -Wextra -Werror` 零警告通过 |
| `test_lighting_modes_8_11_snippet.cpp` | 可直接追加到 `test/test_firmware_host.cpp` 的主机单测 | 104/104 断言全绿通过 |
| `sync_checklist_and_merge_guide.md` | §4.3 全仓同步修改对照表（`LIGHT_MODE_COUNT = 12`）、Android App Kotlin 片段、6 套一键主题预设与 §8 合并 Checklist | 已逐行核对规格书 |

## 3. 全员三色分工与运动状态联动总览（Mode 0–11）

| Mode | 名称 | 三色分工（`bg` 底光 / `primary` 主光 / `secondary` 高光） | 运动状态联动（`CarTelemetry`） |
| ----- | ----- | ----- | ----- |
| **0** | `0 穹光呼吸` | 底盘暗场与尾内底 / 前脸与尾外框 / 尾中双流光（去硬混白） | `activeMode` 控漂移深呼吸；`wheelRpm` 加快呼吸与波纹；`yawRateDps` 过弯外侧底盘微增亮 |
| **1** | `1 星轨流光` | 星夜底光 / 5 段彗星拖尾 / 彗星亮头（去硬混白） | `wheelRpm` 控流光速度、尾长与增益；倒退自动反转方向 |
| **2** | `2 夜雨烈焰` | 夜幕底场 / 火焰浪涌 / 中心热核与雨丝闪点（去写死蓝点） | `wheelRpm` 与 `slipEstDeg` 提高火焰跃动频率并扩张热核 |
| **3** | `3 警灯双闪` | 熄灭间隙常驻底光 / 左区爆闪 / 右区爆闪 | `wheelRpm` 从巡航态提频至追击态；`yawRateDps` 过弯外侧底盘增亮 |
| **4** | `4 自定义` | 兼容单色；自定义三色板时支持 `bg` 底 + `primary` 主 + `secondary` 亮头 | `wheelRpm` 为呼吸/跑马提供额外速度加成 |
| **5** | `5 赛博脉冲` | 全车暗场底光 / 前尾外框扫描 / 尾内芯与底盘波峰 | `wheelRpm` 控底盘流速与倒退反向；`yawRateDps` 扫描中心向弯心偏移 |
| **6** | `6 极光波浪` | 分段 RGB 平滑插值 `bg → primary → secondary`（修复无视 `bg` 与色相跳变） | `wheelRpm` 加快双波流动；`slipEstDeg` 提升波峰能量 |
| **7** | `7 赛道遥测` | 仪表底槽 / 静止保底与中低速主条 / 高转与侧滑爆发色（静止可预览） | `wheelRpm` 扩张转速条与换挡闪；`yawRateDps` 左右底盘荷载；`slipEstDeg` 尾下两行侧滑热度 |
| **8** | `8 参量像素` | `0x120C04` / `0xE6A83A` / `0xFFF2CC`（暖香槟金 OLED） | `activeProfile` 区分麦轮/漂移边缘能量；`wheelRpm` 滚动+左右差速；`slipEstDeg`/`yawRateDps` 尾块重心横移 |
| **9** | `9 矩阵微雨` | `0x021008` / `0x00E676` / `0xB8FFE0`（矩阵翠绿） | `wheelRpm` 加速落雨并拉长底盘反光；`yawRateDps` 触发尾矩阵雨丝横向微倾 |
| **10** | `10 骑士扫描` | `0x140A00` / `0xFF9E00` / `0xFFF0B3`（熔岩琥珀金，避刹车红） | `wheelRpm` 提频并将底盘切为地面速度流线（倒退反向）；`yawRateDps` 前脸扫描中心入弯偏视 |
| **11** | `11 离心光翼` | `0x081018` / `0x9EFF00` / `0x00E5FF`（深靛电光青柠） | `yawRateDps`/`slipEstDeg` 驱动左右底盘荷载转移与前后光翼横移；`wheelRpm` 纵向涌动；尾阵硬限 <=0.58 |

## 4. 变更与同步日志

* **2026-12-12（v1）**：创建计划与进度文件；完成 Phase 1（需求调研、冲突审计、4 模式定稿）。
* **2026-12-12（v2）**：新增 Phase 1.5（现有 `0..7` 灯光效果与改色可行性审计）。
* **2026-12-12（v3）**：完成用户上传 `lighting_engine.cpp`（v2.2）的源码审计，定位调色不明显与三色难区分的 4 大根因，建立全车统一「底光/主光/高光」分工规范。
* **2026-12-12（v4）**：完成 Phase 2–5 全部编码与同步清单交付，主机单测 **104/104 通过，0 警告**。
* **2026-12-12（v5）**：编写 `README_AGENT_HANDOFF.md` 并打包 `esp32s3_lighting_handoff_rc8_modes_0_11.zip`，完成 UTF-8/LF、禁用项扫描、SHA-256 校验与 ZIP CRC 完整性检查。
