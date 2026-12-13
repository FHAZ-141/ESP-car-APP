# 断点：v2.3.2-rc2 上车后「连不上 + 蜂鸣器怪叫」崩溃排查

- **保存时间**：2026-12-10 23:26（本地）
- **状态**：诊断进行中，根因已锁定，修复方案未落地
- **下次开工先读本文件**，然后按第 5 节待办顺序执行

**上游背景**：同一天早些时候已完成「低油门起转 + 灯光随解锁进度」修复（`fd96357`）、实车标定指南（`a201bc8`）、版本抬到 `2.3.2-rc2 / 232` 并出了 APK+固件上车验证交付包（`8202831`）。用户把 rc2 烧上车后即出现本文件的崩溃问题——**即 rc2 在"手机加入热点"这条路径上不可用**。

---

## 1. 用户原始请求（逐字引用）

> m08664：我现在能连上小车的热点但是软件连不上而且小车的蜂鸣器在软件尝试重连的时候还会短暂的响几下

> m08729：（追问答复）热点能连上，热点稳稳的呢没消失 / 现在车已经烧了 2.3.2-rc2 / 打不开，一直显示连接中，连不上

> m08753：两短音，停；音色沙哑一点 / 网页点连接，显示"连接中"后，响两下 / 车已经插上 USB

> m08820：先暂停任务明天继续，注意保存进度

---

## 2. 已完成（每条附证据）

| # | 结论 | 证据 |
|---|---|---|
| 1 | 串口抓到了完整的崩溃现场 | `serial-crash.log`（19881 B，本目录） |
| 2 | **根因方向确定：`loopTask` 任务栈溢出** | 日志 L120 `***ERROR*** A stack overflow in task loopTask has been detected.` |
| 3 | 崩溃与「手机加入热点」强因果 | 两次都在 `station: ... join, AID=1` 之后约 130 ms 崩：L117→L120、L247→L250 |
| 4 | 崩溃后芯片硬复位重启 | L133 `rst:0xc (RTC_SW_CPU_RST),boot:0x9 (SPI_FAST_FLASH_BOOT)`，之后重打 boot banner |
| 5 | 蜂鸣器「两短音一停」不是连接提示音，而是复位副作用 | 认证/重连路径无发声代码（grep 全 `src\*.cpp`：只有 `net_ota.cpp:578`、`net_ota.cpp:776-778`、`hw_drivers.cpp:922`）；器件上电/复位被拉出 `WARN_DOUBLE_BEEP`（`hw_drivers.cpp:827-853`）→ 沙哑是复位瞬间 PWM 时序被截断 |
| 6 | backtrace 无法反推调用者 | addr2line 解出 `0x4037ef59 panic_abort`→`0x4037ef21 esp_system_abort`→`0x40380796 vApplicationStackOverflowHook`→`0x40381997 vTaskSwitchContext`，链尾 `\|<-CORRUPTED` |
| 7 | loop 栈只有 8192 B | `sdkconfig.defaults` 未设 `CONFIG_ARDUINO_LOOP_STACK_SIZE`；framework 默认 `default 8192`（`framework-arduinoespressif32\Kconfig.projbuild`） |
| 8 | 已插入三处只读探针（不改逻辑） | `net_ota.cpp` 现含 `[STACK]`/`[WSPROBE]`/`[HTTPPROBE]` 三个打印点；live sha256 = `F048FC4B…4847303B`（57476 B） |
| 9 | 诊断固件构建**已中止**（用户要求暂停） | 后台 job `pwsh-4b746a75ca71465b` 跑了约 7 分钟无输出，已 `job_kill`；已确认无残留 `platformio`/`python` 进程。**产物未生成**，明天重跑即可（对象文件有缓存，通常 1~2 分钟） |

**已排除**：不是 PIN 认证失败（崩溃早于任何 WS 连接）、不是热点没起来（`DHCP server started … 192.168.4.1`）、不是 App 侧 bug（旧原型 App 也只发 auth）、不是 `esp_cache_msync` 告警（每次启动都有）。

---

## 3. 未开始（一个字节都还没改）

- 没有修改任何功能逻辑。
- 没有实施真正的修复（例如抬 `CONFIG_ARDUINO_LOOP_STACK_SIZE`、或把 HTTP/WS 处理移出 loopTask）。
- 没有烧写新固件（车上仍是出问题的 `2.3.2-rc2`）。
- 没有定位到「究竟哪个函数吃掉 8 KB」——探针还没跑过。

---

## 4. 环境备忘

| 项 | 值 |
|---|---|
| 固件工程 | `E:\esp32s3_car_fw_v1.6\esp32s3_car_fw` |
| App 工程 | `E:\esp32s3_car_fw_v1.6\app`（`com.esp32s3.car`，Android Studio 打开） |
| 串口 | **COM11**，115200 |
| pio | `C:\Users\19522\.platformio\penv\Scripts\platformio.exe`，需先 `$env:PLATFORMIO_CORE_DIR = "C:\Users\19522\.platformio"` |
| 构建 | `pio run -e esp32s3_car_rollback`（另：`esp32s3_car`） |
| 烧写 | `pio run -e esp32s3_car_rollback -t upload --upload-port COM11` |
| 串口抓取脚本 | `serial_log.ps1`（本目录，PowerShell 串口读取） |
| 固件版本 | `FW_VERSION_CODE 232` / `2.3.2-rc2`（HEAD 提交 `8202831`） |
| git 状态 | HEAD `8202831`；工作区 `M esp32s3_car_fw/src/net_ota.cpp`（=探针）、`M esp32s3_car_fw/dependencies.lock`（构建产生，可 checkout） |
| 回滚 | `git checkout -- esp32s3_car_fw/src/net_ota.cpp` 即回到无探针原版（=`net_ota.cpp.head`） |
| 网络参数 | SoftAP `ESP32-RC-Car-DEV` / `<REDACTED-ROTATE-ME>`；WS 81、HTTP 80、UDP 4210；PIN 默认 `202608`（NVS `car_auth/pin` 可覆盖） |

---

## 5. 待办（按执行顺序）

1. **重建诊断固件**（昨天的构建已中止，产物不存在）：
   `$env:PLATFORMIO_CORE_DIR="C:\Users\19522\.platformio"; & "C:\Users\19522\.platformio\penv\Scripts\platformio.exe" run -e esp32s3_car_rollback`
   若报 `uxTaskGetStackHighWaterMark` 未声明，在 `net_ota.cpp` 顶部补 `#include <freertos/task.h>`（`Arduino.h` 通常已带入）。
2. **烧诊断固件**：`pio run -e esp32s3_car_rollback -t upload --upload-port COM11`（用户已插 USB）。
3. **抓探针日志**：手机加入热点复现，记录 `[STACK] loopTask free=<N> words` 的**最小值**，以及崩溃前最后一条 `[WSPROBE]`/`[HTTPPROBE]`。
   - free 接近 0 → 确认栈溢出，进第 4 步。
   - free 稳定在几千 → 栈溢出另有来源（查 `vTaskSwitchContext` 之前是否有别的任务/中断），改用 `heap_caps` / `esp_task_wdt` 双线排查。
4. **修复（二选一，优先 A）**：
   - **A. 抬栈**：`sdkconfig.defaults` 加 `CONFIG_ARDUINO_LOOP_STACK_SIZE=16384`，重新构建烧写，复测连接稳定性。代价：静态 RAM +8 KB（当前 RAM 16.5%，够）。
   - **B. 缩栈占用**：把 `http.handleClient()` 与 `ws.loop()` 拆到独立任务（各自 4~6 KB），loopTask 只留调度。改动大，作为 A 不生效时的退路。
5. **复测验收**：连续 10 次「手机断开 → 重连」不崩、蜂鸣器不再怪叫、`http://192.168.4.1` 点连接能进主界面、App 能进座舱页。
6. **回归**：`pio run -e esp32s3_car_rollback` + 契约测试 + 主机单测（`car_cli` zig 通道，见 `docs/`）全绿后提交，版本抬到 `2.3.2-rc3 / 233`，重出 APK + 固件上车验证交付包。
7. **移除探针**或加 `#ifdef CAR_DEBUG_STACK` 保留（不要留在正式包里裸打每秒一行日志）。

---

## 6. 已落盘的备份（本目录）

| 文件 | 大小 | SHA256 | 说明 |
|---|---|---|---|
| `net_ota.cpp.head` | 56923 | `49913C10B97D87DD237C2065DBFD4E89E5611D1DF8A39F56BF30312632DF5D42` | `git show HEAD:` 原版（无探针，UTF-8 无 BOM，LF） |
| `net_ota.cpp.probed` | 57476 | `F048FC4B57C0DD8A42931384979D850E279D73718C6885A22701B8684847303B` | 当前 live 副本（含探针），**与 live 字节一致** |
| `probe.patch` | 1619 | `C99CD8072E4E3F7F4CAFF10E96CE7B69EC6482CC56F1CC53F2C8A6D40BA4D98E` | `git diff` 存档，35 行、3 个 hunk |
| `patch_stack_probe.py` | 2844 | — | 幂等打补丁脚本（带唯一性断言） |
| `verify_backup.py` | — | — | 验证脚本：head + 补丁 → 必须等于 probed |
| `serial-crash.log` | 19881 | `DD6D3F33F163DAFF9EC9818A08E2DB8248BC9AB31D4AAA9CF1BA9464DD7C8E86` | 崩溃现场原始串口日志 |
| `serial_log.ps1` | 1407 | — | 串口抓取脚本副本 |

**备份已双向验证**：跑 `py verify_backup.py` → `rebuilt = F048FC4B…` = `probed` = live，`MATCH`。即「原版 + 补丁脚本」可精确重建当前 live，断电不丢。

**live 未被功能修改**：`net_ota.cpp` 的改动只有三处 `Serial.printf` 探针，无逻辑变动；`dependencies.lock` 的改动由构建工具自动产生，可 `git checkout --` 丢弃。

> **踩坑记录**：PowerShell 的 `>` / `Out-File` 在 PS 5.1 下默认写 **UTF-16LE**，第一版备份因此变成 108094 B（约两倍）。已改用 `[IO.File]::WriteAllText(..., UTF8Encoding($false))` 重写。以后凡是「用 shell 重定向存源码/补丁」都必须显式指定 UTF-8 无 BOM。
