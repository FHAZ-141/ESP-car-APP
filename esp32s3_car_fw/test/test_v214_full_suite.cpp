// ============================================================================
//  ESP32-S3 4WD RC 固件 v1.6.1 (v2.1.4 交付线) —— 宿主机全量测试套件
//  test_v214_full_suite.cpp
//
//  覆盖：
//    1) 连接与协议层  : 36B 帧布局/偏移、96-bit HMAC-SHA256 KAT、篡改拒绝、
//                       恒定时间比较、16 位序号回绕防重放
//    2) 安全状态机    : LOCKED->ARMED 零位上升沿、非零/无租约拒绝、ESTOP 锁存、
//                       FLAG_CTRL_LEASE 丢失 -> FAULT_LEASE_LOST、200ms 软刹 /
//                       1500ms 硬锁、ROLLOVER>55°、IMU_OFFLINE 60%、INA_OFFLINE 50%、
//                       低压告警（不锁 Q1）
//    3) 多模式运动    : 麦轮横移/旋转/PIVOT、漂移左右差速、Forza 刹车优先、手刹脉冲、
//                       档位限速、防倒车砸桥、宏
//    4) 架构一致性    : main.cpp 中 taskLightingCore1 与 lightingInit()/FastLED.show()
//                       同核（Core 1, 20ms/50Hz, 6144 栈），无跨核 RMT；
//                       lighting_engine.cpp 全部使用有限相位累加
//
//  构建（仓库根目录，需 g++ / clang++）：
//    g++ -std=c++17 -O2 -Wall -Wextra -Iinclude
//        test/test_v214_full_suite.cpp src/motion_control.cpp -o test_v214_full_suite
//    ./test_v214_full_suite
//
//  可选并发冒烟：
//    g++ -std=c++17 -O2 -DCAR_TEST_THREADS -pthread -Iinclude
//        test/test_v214_full_suite.cpp src/motion_control.cpp -o test_v214_full_suite
//
//  说明：本文件不引用 Arduino / ESP-IDF 头文件；灯效内核通过源码静态审计覆盖，
//        其运行时行为由 scripts/test_fw_conn_state_suite.py 的 L0-L7 模型压测覆盖。
// ============================================================================
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <cmath>
#include <cstdlib>
#include <cctype>
#include <string>
#include <vector>
#include <fstream>
#include <sstream>
#include <algorithm>
#include <regex>

#include "car_protocol.h"
#include "car_state.h"
#include "car_config.h"

#if defined(CAR_TEST_THREADS)
#include <thread>
#include <atomic>
#endif

// ---------------------------------------------------------------------------
//  极简检查框架：所有用例都执行并汇总，不在首个失败处中断
// ---------------------------------------------------------------------------
static int g_checks = 0;
static int g_failures = 0;
static int g_sectionStartFailures = 0;
static int g_sectionIndex = 0;
static int g_skipped = 0;

static void checkImpl(bool ok, const char* expr, int line) {
  ++g_checks;
  if (!ok) {
    ++g_failures;
    std::printf("    [FAIL] %s   (test_v214_full_suite.cpp:%d)\n", expr, line);
  }
}

#define CHECK(cond) checkImpl(static_cast<bool>(cond), #cond, __LINE__)
#define CHECK_NEAR(a, b, eps)                                                  \
  checkImpl(std::fabs(static_cast<double>(a) - static_cast<double>(b)) <= (eps), \
            #a " ~= " #b, __LINE__)

static void section(const char* title) {
  g_sectionStartFailures = g_failures;
  ++g_sectionIndex;
  std::printf("\n[%d] %s\n", g_sectionIndex, title);
}

static void endSection() {
  if (g_failures == g_sectionStartFailures) {
    std::printf("    -> PASS (%d)\n", g_sectionIndex);
  } else {
    std::printf("    -> FAIL (%d check(s))\n", g_failures - g_sectionStartFailures);
  }
}

// ---------------------------------------------------------------------------
//  报文 / 引擎辅助
// ---------------------------------------------------------------------------
static const uint8_t KEY[SESSION_KEY_LEN] = {0, 1, 2, 3, 4, 5, 6, 7,
                                             8, 9, 10, 11, 12, 13, 14, 15};

static UdpDrivePacket makePkt(uint16_t seq, uint8_t flags, uint8_t prof, uint8_t mode,
                              int16_t thr, uint16_t brk, int16_t str, int16_t stf,
                              uint8_t gear = 2, uint8_t pivot = PIVOT_CENTER,
                              uint8_t tsm = 0, uint8_t macroCtrl = 0,
                              uint32_t sid = 0xCAFEBABEu,
                              const uint8_t* key = KEY) {
  UdpDrivePacket p{};
  p.magic = UDP_MAGIC_HEADER;
  p.seq = seq;
  p.sessionId = sid;
  p.flags = flags;
  p.profile = prof;
  p.mode = mode;
  p.gear = gear;
  p.pivotCenter = pivot;
  p.throttle = thr;
  p.brake = brk;
  p.steer = str;
  p.strafe = stf;
  p.tsmGain = tsm;
  p.macroCtrl = macroCtrl;
  p.rsv = 0;
  computeUdpMacTag(key, reinterpret_cast<const uint8_t*>(&p), UDP_HEADER_BYTES, p.macTag);
  return p;
}

static void arm(MotionSafetyEngine& e, uint32_t t0, TireProfile prof = PROFILE_MECANUM,
                DriveSubMode mode = MODE_MECANUM_STD) {
  e.onValidUdpPacket(makePkt(1, FLAG_UNLOCK_REQ | FLAG_CTRL_LEASE, prof, mode,
                             0, 0, 0, 0), t0);
}

static bool isCoast(const MotorCommand& c) {
  for (int i = 0; i < 4; i++) {
    if (c.pwmOut[i] != 0 || c.bridgeMode[i] != BRIDGE_COAST || c.targetRpm[i] != 0.0f) {
      return false;
    }
  }
  return true;
}

// ---------------------------------------------------------------------------
//  源码扫描辅助（第 8 节用）
// ---------------------------------------------------------------------------
static std::string readFile(const std::string& path, bool& ok) {
  std::ifstream f(path.c_str(), std::ios::binary);
  if (!f) {
    ok = false;
    return std::string();
  }
  std::ostringstream ss;
  ss << f.rdbuf();
  ok = true;
  return ss.str();
}

static std::string locate(const char* rel) {
  static const char* prefixes[] = {"", "../", "test/../", "../../"};
  for (const char* p : prefixes) {
    bool ok = false;
    std::string s = readFile(std::string(p) + rel, ok);
    if (ok && !s.empty()) return s;
  }
  return std::string();
}

// 去掉 // 与 /* */ 注释，保留字符串字面量（避免把注释里的 RMT/millis 计入）
static std::string stripComments(const std::string& src) {
  std::string out;
  out.reserve(src.size());
  size_t i = 0, n = src.size();
  while (i < n) {
    char c = src[i];
    if (c == '"' || c == '\'') {
      char q = c;
      out.push_back(c);
      ++i;
      while (i < n) {
        out.push_back(src[i]);
        if (src[i] == '\\' && i + 1 < n) {
          out.push_back(src[i + 1]);
          i += 2;
          continue;
        }
        if (src[i] == q) {
          ++i;
          break;
        }
        ++i;
      }
      continue;
    }
    if (c == '/' && i + 1 < n && src[i + 1] == '/') {
      while (i < n && src[i] != '\n') ++i;
      continue;
    }
    if (c == '/' && i + 1 < n && src[i + 1] == '*') {
      size_t j = src.find("*/", i + 2);
      i = (j == std::string::npos) ? n : j + 2;
      continue;
    }
    out.push_back(c);
    ++i;
  }
  return out;
}

static size_t countOccurrences(const std::string& hay, const std::string& needle) {
  if (needle.empty()) return 0;
  size_t count = 0, pos = 0;
  while ((pos = hay.find(needle, pos)) != std::string::npos) {
    ++count;
    pos += needle.size();
  }
  return count;
}

static std::string sliceFunction(const std::string& code, const std::string& name) {
  std::regex fn("\\b" + name + "\\s*\\([^;{}]*\\)\\s*\\{");
  std::smatch m;
  if (!std::regex_search(code, m, fn)) return std::string();
  size_t start = code.find('{', static_cast<size_t>(m.position(0)));
  int depth = 0;
  for (size_t i = start; i < code.size(); ++i) {
    if (code[i] == '{') ++depth;
    else if (code[i] == '}') {
      --depth;
      if (depth == 0) return code.substr(start + 1, i - start - 1);
    }
  }
  return std::string();
}

static bool contains(const std::string& s, const char* needle) {
  return s.find(needle) != std::string::npos;
}

// ===========================================================================
int main() {
  const float zeroRpm[4] = {0, 0, 0, 0};
  const float fastRpm[4] = {240, 240, 240, 240};

  std::printf("ESP32-S3 car firmware v1.6.1 - full host suite\n");
  std::printf("sizeof(UdpDrivePacket) = %u B\n", static_cast<unsigned>(sizeof(UdpDrivePacket)));

  // =========================================================================
  // 1. 36B 帧：布局 / HMAC-SHA256 KAT / 篡改 / 恒定时间
  // =========================================================================
  section("36B UDP frame: layout, offsets, HMAC-SHA256 KAT, tamper, constant-time");
  {
    static_assert(sizeof(UdpDrivePacket) == 36, "UdpDrivePacket must be 36 bytes");
    CHECK(UDP_HEADER_BYTES == 24);
    CHECK(UDP_MAC_BYTES == 12);
    CHECK(UDP_PACKET_BYTES == 36);
    CHECK(SESSION_KEY_LEN == 16);

    CHECK(offsetof(UdpDrivePacket, magic) == 0);
    CHECK(offsetof(UdpDrivePacket, seq) == 2);
    CHECK(offsetof(UdpDrivePacket, sessionId) == 4);
    CHECK(offsetof(UdpDrivePacket, flags) == 8);
    CHECK(offsetof(UdpDrivePacket, profile) == 9);
    CHECK(offsetof(UdpDrivePacket, mode) == 10);
    CHECK(offsetof(UdpDrivePacket, gear) == 11);
    CHECK(offsetof(UdpDrivePacket, pivotCenter) == 12);
    CHECK(offsetof(UdpDrivePacket, throttle) == 13);
    CHECK(offsetof(UdpDrivePacket, brake) == 15);
    CHECK(offsetof(UdpDrivePacket, steer) == 17);
    CHECK(offsetof(UdpDrivePacket, strafe) == 19);
    CHECK(offsetof(UdpDrivePacket, tsmGain) == 21);
    CHECK(offsetof(UdpDrivePacket, macroCtrl) == 22);
    CHECK(offsetof(UdpDrivePacket, rsv) == 23);
    CHECK(offsetof(UdpDrivePacket, macTag) == 24);

    // RFC 4231 Test Case 2（key = "Jefe"，零填充到 16B）→ 截断 96-bit
    uint8_t jefe[16] = {'J', 'e', 'f', 'e', 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    const char msg[] = "what do ya want for nothing?";
    uint8_t kat[UDP_MAC_BYTES];
    computeUdpMacTag(jefe, reinterpret_cast<const uint8_t*>(msg),
                     sizeof(msg) - 1, kat);
    static const uint8_t KAT[UDP_MAC_BYTES] = {0x5b, 0xdc, 0xc1, 0x46, 0xbf, 0x60,
                                               0x75, 0x4e, 0x6a, 0x04, 0x24, 0x26};
    CHECK(std::memcmp(kat, KAT, UDP_MAC_BYTES) == 0);

    auto p1 = makePkt(65535, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                      500, 0, 0, 0);
    CHECK(p1.magic == UDP_MAGIC_HEADER);
    CHECK(verifyUdpMacTag(KEY, p1));
    uint8_t tagOr = 0;
    for (size_t i = 0; i < UDP_MAC_BYTES; i++) tagOr |= p1.macTag[i];
    CHECK(tagOr != 0);

    // 24 个头字节每字节翻转都必须被拒
    int headerBypass = 0;
    for (int i = 0; i < static_cast<int>(UDP_HEADER_BYTES); i++) {
      auto bad = p1;
      reinterpret_cast<uint8_t*>(&bad)[i] ^= 0x01;
      if (verifyUdpMacTag(KEY, bad)) ++headerBypass;
    }
    CHECK(headerBypass == 0);

    // 12 个 MAC 字节每字节高位翻转都必须被拒
    int tagBypass = 0;
    for (int i = 0; i < static_cast<int>(UDP_MAC_BYTES); i++) {
      auto bad = p1;
      bad.macTag[i] ^= 0x80;
      if (verifyUdpMacTag(KEY, bad)) ++tagBypass;
    }
    CHECK(tagBypass == 0);

    // 错误密钥
    uint8_t otherKey[SESSION_KEY_LEN];
    std::memcpy(otherKey, KEY, sizeof(otherKey));
    otherKey[SESSION_KEY_LEN - 1] ^= 0xFF;
    CHECK(!verifyUdpMacTag(otherKey, p1));
    uint8_t zeroKey[SESSION_KEY_LEN] = {0};
    CHECK(!verifyUdpMacTag(zeroKey, p1));

    // 会话 ID / 序号都在 MAC 覆盖范围内：改动任一字段都要被拒
    auto p2 = p1;
    p2.sessionId ^= 0x00000001u;
    CHECK(!verifyUdpMacTag(KEY, p2));
    p2 = p1;
    p2.seq = static_cast<uint16_t>(p2.seq - 1);
    CHECK(!verifyUdpMacTag(KEY, p2));
    p2 = p1;
    p2.magic ^= 0x0100;
    CHECK(!verifyUdpMacTag(KEY, p2));

    // 恒定时间比较的源码形态：12B 全部参与异或累加，循环体内无提前 return
    std::string protoSrc = locate("include/car_protocol.h");
    if (!protoSrc.empty()) {
      const std::string verifyBody = sliceFunction(protoSrc, "verifyUdpMacTag");
      CHECK(!verifyBody.empty());
      CHECK(countOccurrences(verifyBody, "diff |=") == 1);
      CHECK(countOccurrences(verifyBody, "return") == 1);
      CHECK(countOccurrences(verifyBody, "UDP_MAC_BYTES") >= 2);
      const std::string seqBody = sliceFunction(protoSrc, "isSeqNewer");
      CHECK(contains(seqBody, "int16_t diff"));
      CHECK(contains(seqBody, "diff > 0"));
    }
  }
  endSection();

  // =========================================================================
  // 2. 16 位序号回绕防重放
  // =========================================================================
  section("16-bit sequence anti-replay: wrap window, boundaries, monotonic walk");
  {
    CHECK(isSeqNewer(1, 0, true));
    CHECK(!isSeqNewer(0, 0, true));           // 同序号 = 重放
    CHECK(!isSeqNewer(0, 1, true));
    CHECK(isSeqNewer(5, 65530, true));        // 65530 -> 5 为新帧（回绕）
    CHECK(!isSeqNewer(65530, 5, true));       // 5 -> 65530 为回绕重放
    CHECK(isSeqNewer(0, 65535, true));
    CHECK(!isSeqNewer(65535, 0, true));
    CHECK(isSeqNewer(32767, 0, true));        // +32767 窗口边界
    CHECK(!isSeqNewer(32768, 0, true));       // +32768 视作 -32768
    CHECK(isSeqNewer(100, 50, true));
    CHECK(!isSeqNewer(50, 100, true));
    CHECK(isSeqNewer(0, 0, false));           // 首帧
    CHECK(!isSeqNewer(65535, 32767, true));   // 窗口边界：diff == -32768

    // 跨回绕递增 2 万次全部接受
    uint16_t s = 65530;
    int accepted = 0;
    for (int i = 0; i < 20000; i++) {
      s = static_cast<uint16_t>(s + static_cast<uint16_t>(1 + (i % 7)));
      if (isSeqNewer(s, static_cast<uint16_t>(s - static_cast<uint16_t>(1 + (i % 7))), true)) {
        ++accepted;
      }
    }
    CHECK(accepted == 20000);
    CHECK(!isSeqNewer(static_cast<uint16_t>(s - 1), s, true));
    CHECK(!isSeqNewer(static_cast<uint16_t>(s - 1000), s, true));
  }
  endSection();

  // =========================================================================
  // 3. 解锁：零位上升沿 + 租约
  // =========================================================================
  section("Unlock: zero-input rising edge, non-zero throttle/steer/brake and no-lease rejected");
  {
    MotionSafetyEngine e;
    CHECK(e.getSafetyState() == STATE_LOCKED);
    CHECK(!e.getQ1Cmd());
    CHECK(isCoast(e.stepControl(10, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false)));

    e.onValidUdpPacket(makePkt(1, FLAG_UNLOCK_REQ | FLAG_CTRL_LEASE, PROFILE_MECANUM,
                               MODE_MECANUM_STD, 500, 0, 0, 0), 100);
    CHECK(e.getSafetyState() == STATE_LOCKED);   // 非零油门
    e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               0, 0, 0, 0), 110);
    e.onValidUdpPacket(makePkt(3, FLAG_UNLOCK_REQ, PROFILE_MECANUM, MODE_MECANUM_STD,
                               0, 0, 0, 0), 120);
    CHECK(e.getSafetyState() == STATE_LOCKED);   // 无租约
    e.onValidUdpPacket(makePkt(4, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               0, 0, 0, 0), 130);
    e.onValidUdpPacket(makePkt(5, FLAG_UNLOCK_REQ | FLAG_CTRL_LEASE, PROFILE_MECANUM,
                               MODE_MECANUM_STD, 0, 0, 200, 0), 140);
    CHECK(e.getSafetyState() == STATE_LOCKED);   // 非零转向
    e.onValidUdpPacket(makePkt(6, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               0, 0, 0, 0), 150);
    e.onValidUdpPacket(makePkt(7, FLAG_UNLOCK_REQ | FLAG_CTRL_LEASE, PROFILE_MECANUM,
                               MODE_MECANUM_STD, 0, 60, 0, 0), 160);
    CHECK(e.getSafetyState() == STATE_LOCKED);   // 非零刹车
    e.onValidUdpPacket(makePkt(8, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               0, 0, 0, 0), 170);

    // 零位阈值：|throttle| == 40 允许，41 拒绝
    e.onValidUdpPacket(makePkt(9, FLAG_UNLOCK_REQ | FLAG_CTRL_LEASE, PROFILE_MECANUM,
                               MODE_MECANUM_STD, 40, 0, 0, 0), 180);
    CHECK(e.getSafetyState() == STATE_ARMED);
    CHECK(e.getQ1Cmd());

    MotionSafetyEngine e2;
    e2.onValidUdpPacket(makePkt(1, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                0, 0, 0, 0), 100);
    e2.onValidUdpPacket(makePkt(2, FLAG_UNLOCK_REQ | FLAG_CTRL_LEASE, PROFILE_MECANUM,
                                MODE_MECANUM_STD, 41, 0, 0, 0), 110);
    CHECK(e2.getSafetyState() == STATE_LOCKED);

    MotionSafetyEngine e3;
    e3.onValidUdpPacket(makePkt(1, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                0, 0, 0, 0), 100);
    e3.onValidUdpPacket(makePkt(2, FLAG_UNLOCK_REQ | FLAG_CTRL_LEASE, PROFILE_MECANUM,
                                MODE_MECANUM_STD, 0, 50, 0, 0), 110);
    CHECK(e3.getSafetyState() == STATE_ARMED);   // brake == 50 仍在零位

    // 按住解锁位不重复触发
    MotionSafetyEngine e4;
    arm(e4, 100);
    e4.onValidUdpPacket(makePkt(2, FLAG_UNLOCK_REQ | FLAG_CTRL_LEASE, PROFILE_MECANUM,
                                MODE_MECANUM_STD, 0, 0, 0, 0), 110);
    CHECK(e4.getSafetyState() == STATE_ARMED);
  }
  endSection();

  // =========================================================================
  // 4. E-STOP 与租约丢失锁存
  // =========================================================================
  section("E-STOP latch and FLAG_CTRL_LEASE loss -> FAULT_LEASE_LOST, no auto-resume");
  {
    MotionSafetyEngine e;
    arm(e, 100);
    e.onValidUdpPacket(makePkt(2, FLAG_ESTOP, PROFILE_MECANUM, MODE_MECANUM_STD,
                               0, 0, 0, 0), 110);
    CHECK(e.getSafetyState() == STATE_FAULT_LATCHED);
    CHECK(!e.getQ1Cmd());
    CHECK((e.getFaultMask() & FAULT_ESTOP) != 0);
    CHECK(isCoast(e.stepControl(120, 0.01f, fastRpm, 0, 0, 0, 11.8f, false)));

    e.onValidUdpPacket(makePkt(3, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               600, 0, 0, 0), 130);
    CHECK(e.getSafetyState() == STATE_FAULT_LATCHED);
    CHECK(!e.getQ1Cmd());

    e.onValidUdpPacket(makePkt(4, FLAG_UNLOCK_REQ | FLAG_CTRL_LEASE, PROFILE_MECANUM,
                               MODE_MECANUM_STD, 0, 0, 0, 0), 150);
    CHECK(e.getSafetyState() == STATE_ARMED);
    CHECK((e.getFaultMask() & FAULT_ESTOP) == 0);

    MotionSafetyEngine l;
    arm(l, 100);
    l.onValidUdpPacket(makePkt(2, 0, PROFILE_MECANUM, MODE_MECANUM_STD, 600, 0, 0, 0), 110);
    CHECK(l.getSafetyState() == STATE_FAULT_LATCHED);
    CHECK((l.getFaultMask() & FAULT_LEASE_LOST) != 0);
    l.onValidUdpPacket(makePkt(3, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               0, 0, 0, 0), 120);
    CHECK(l.getSafetyState() == STATE_FAULT_LATCHED);
    l.onValidUdpPacket(makePkt(4, FLAG_UNLOCK_REQ | FLAG_CTRL_LEASE, PROFILE_MECANUM,
                               MODE_MECANUM_STD, 0, 0, 0, 0), 130);
    CHECK(l.getSafetyState() == STATE_ARMED);
    CHECK((l.getFaultMask() & FAULT_LEASE_LOST) == 0);

    // LOCKED 下无租约不应误报
    MotionSafetyEngine idle;
    idle.onValidUdpPacket(makePkt(1, 0, PROFILE_MECANUM, MODE_MECANUM_STD, 0, 0, 0, 0), 100);
    CHECK(idle.getSafetyState() == STATE_LOCKED);
    CHECK(idle.getFaultMask() == FAULT_NONE);
  }
  endSection();

  // =========================================================================
  // 5. 200ms 软刹 / 1500ms 硬锁
  // =========================================================================
  section("200ms soft brake -> 1500ms hard latch -> Q1 OFF; recovery only inside window");
  {
    MotionSafetyEngine e;
    arm(e, 1000);
    e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               500, 0, 0, 0), 1010);

    auto c199 = e.stepControl(1209, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
    CHECK(e.getSafetyState() == STATE_ARMED);
    CHECK(c199.bridgeMode[0] == BRIDGE_DRIVE);

    auto c200 = e.stepControl(1210, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
    CHECK(e.getSafetyState() == STATE_SOFT_BRAKE);
    CHECK(e.getQ1Cmd());
    CHECK(e.getFaultMask() == FAULT_NONE);
    for (int i = 0; i < 4; i++) {
      CHECK(c200.bridgeMode[i] != BRIDGE_BRAKE);
      CHECK(c200.targetRpm[i] < fastRpm[i]);
    }
    CHECK_NEAR(c200.targetRpm[0], 240.0f * 0.45f, 0.01f);

    e.stepControl(2509, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
    CHECK(e.getSafetyState() == STATE_SOFT_BRAKE);
    CHECK(e.getQ1Cmd());

    auto cut = e.stepControl(2510, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
    CHECK(e.getSafetyState() == STATE_FAULT_LATCHED);
    CHECK(!e.getQ1Cmd());
    CHECK((e.getFaultMask() & FAULT_UDP_TIMEOUT) != 0);
    CHECK(isCoast(cut));

    e.onValidUdpPacket(makePkt(3, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               600, 0, 0, 0), 2520);
    CHECK(e.getSafetyState() == STATE_FAULT_LATCHED);

    // 软刹窗口内恢复
    MotionSafetyEngine r;
    arm(r, 1000);
    r.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               500, 0, 0, 0), 1010);
    r.stepControl(1210, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
    CHECK(r.getSafetyState() == STATE_SOFT_BRAKE);
    r.onValidUdpPacket(makePkt(3, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               400, 0, 0, 0), 1300);
    CHECK(r.getSafetyState() == STATE_ARMED);
  }
  endSection();

  // =========================================================================
  // 6. 翻滚 / IMU / INA / 低压
  // =========================================================================
  section("Rollover >55deg, IMU 60%, INA 50%, low-battery warn (never cuts Q1)");
  {
    {
      MotionSafetyEngine e;
      arm(e, 100);
      e.stepControl(120, 0.01f, zeroRpm, 0, 0, 55.0f, 11.8f, false);
      CHECK(e.getSafetyState() == STATE_ARMED);   // 严格 >55°
      e.stepControl(130, 0.01f, zeroRpm, 0, 0, 55.01f, 11.8f, false);
      CHECK(e.getSafetyState() == STATE_FAULT_LATCHED);
      CHECK((e.getFaultMask() & FAULT_ROLLOVER) != 0);
      CHECK(!e.getQ1Cmd());
    }
    {
      MotionSafetyEngine e;
      arm(e, 100);
      e.stepControl(300, 0.01f, zeroRpm, 0, 0, 0.0f, 11.8f, false);
      CHECK(e.getSafetyState() == STATE_SOFT_BRAKE);
      e.stepControl(320, 0.01f, zeroRpm, 0, 0, 60.0f, 11.8f, false);
      CHECK(e.getSafetyState() == STATE_FAULT_LATCHED);
      CHECK((e.getFaultMask() & FAULT_ROLLOVER) != 0);
    }
    {
      MotionSafetyEngine e;
      arm(e, 100);
      e.stepControl(120, 0.01f, zeroRpm, 0, 0, 80.0f, 11.8f, false, false);
      CHECK(e.getSafetyState() == STATE_ARMED);
      CHECK((e.getFaultMask() & FAULT_ROLLOVER) == 0);
    }

    // IMU / INA 限速
    MotionSafetyEngine e;
    arm(e, 100);
    e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                               1000, 0, 0, 0), 110);
    auto cImu = e.stepControl(120, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false, false);
    CHECK((e.getFaultMask() & FAULT_IMU_OFFLINE) != 0);
    CHECK_NEAR(cImu.targetRpm[0], MOTOR_MAX_RPM_NOM * 0.60f, 0.6f);
    auto cIna = e.stepControl(130, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false, true, true, false);
    CHECK((e.getFaultMask() & FAULT_INA_OFFLINE) != 0);
    CHECK_NEAR(cIna.targetRpm[0], MOTOR_MAX_RPM_NOM * 0.50f, 0.6f);
    auto cBoth = e.stepControl(140, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false, false, true, false);
    CHECK_NEAR(cBoth.targetRpm[0], MOTOR_MAX_RPM_NOM * 0.30f, 0.6f);

    // 低压：告警 + 55% 限速，Q1 保持
    auto cLow = e.stepControl(150, 0.01f, zeroRpm, 0, 0, 0, 9.0f, false);
    CHECK((e.getFaultMask() & FAULT_LOW_VBAT) != 0);
    CHECK(e.getSafetyState() == STATE_ARMED);
    CHECK(e.getQ1Cmd());
    CHECK_NEAR(cLow.targetRpm[0], MOTOR_MAX_RPM_NOM * 0.55f, 0.6f);
    e.stepControl(160, 0.01f, zeroRpm, 0, 0, 0, 9.90f, false);
    CHECK((e.getFaultMask() & FAULT_LOW_VBAT) == 0);   // 严格 < 9.90
    e.stepControl(170, 0.01f, zeroRpm, 0, 0, 0, 0.0f, false);
    CHECK((e.getFaultMask() & FAULT_LOW_VBAT) == 0);   // USB 台架 0V 不误报

    // TSM 关闭 / Headless 关闭（IMU 离线）
    MotionSafetyEngine a1;
    arm(a1, 100, PROFILE_DRIFT, MODE_DRIFT_NORMAL);
    a1.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_NORMAL,
                                500, 0, 1000, 0, 2, PIVOT_CENTER, 100), 110);
    auto tsmOn = a1.stepControl(120, 0.01f, zeroRpm, 0.0f, 0.0f, 0.0f, 11.8f, false);
    MotionSafetyEngine a2;
    arm(a2, 100, PROFILE_DRIFT, MODE_DRIFT_NORMAL);
    a2.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_NORMAL,
                                500, 0, 1000, 0, 2, PIVOT_CENTER, 100), 110);
    auto tsmOff = a2.stepControl(120, 0.01f, zeroRpm, 0.0f, 0.0f, 0.0f, 11.8f, false, false);
    CHECK(tsmOn.targetRpm[0] < tsmOff.targetRpm[0] - 50.0f);
    CHECK_NEAR(a2.getSlipEstDeg(), 0.0f, 0.0001f);

    MotionSafetyEngine h1;
    arm(h1, 100);
    h1.onValidUdpPacket(makePkt(2, FLAG_HEADLESS | FLAG_CTRL_LEASE, PROFILE_MECANUM,
                                MODE_MECANUM_STD, 1000, 0, 0, 0), 110);
    auto headless = h1.stepControl(120, 0.01f, zeroRpm, 0, 90.0f, 0, 11.8f, false);
    CHECK_NEAR(headless.targetRpm[0], -MOTOR_MAX_RPM_NOM, 1.0f);
    MotionSafetyEngine h2;
    arm(h2, 100);
    h2.onValidUdpPacket(makePkt(2, FLAG_HEADLESS | FLAG_CTRL_LEASE, PROFILE_MECANUM,
                                MODE_MECANUM_STD, 1000, 0, 0, 0), 110);
    auto headlessOff = h2.stepControl(120, 0.01f, zeroRpm, 0, 90.0f, 0, 11.8f, false, false);
    for (int i = 0; i < 4; i++) CHECK(headlessOff.targetRpm[i] > 0.0f);
  }
  endSection();

  // =========================================================================
  // 7. 多模式运动控制
  // =========================================================================
  section("Mecanum strafe/rotate, drift differential, Forza brake priority, 160ms handbrake");
  {
    {
      MotionSafetyEngine e;
      arm(e, 100);
      e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                 1000, 0, 0, 0), 110);
      auto c = e.stepControl(120, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
      for (int i = 0; i < 4; i++) CHECK_NEAR(c.targetRpm[i], MOTOR_MAX_RPM_NOM, 0.6f);
    }
    {
      MotionSafetyEngine e;
      arm(e, 100);
      e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                 0, 0, 0, 1000), 110);
      auto c = e.stepControl(120, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
      const float exp[4] = {407.f, -407.f, -407.f, 407.f};
      for (int i = 0; i < 4; i++) CHECK_NEAR(c.targetRpm[i], exp[i], 0.6f);
    }
    {
      MotionSafetyEngine e;
      arm(e, 100);
      e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                 0, 0, 1000, 0, 2, PIVOT_CENTER), 110);
      auto c = e.stepControl(120, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
      CHECK_NEAR(c.targetRpm[0], -MOTOR_MAX_RPM_NOM, 0.6f);
      CHECK_NEAR(c.targetRpm[1], MOTOR_MAX_RPM_NOM, 0.6f);
      CHECK_NEAR(c.targetRpm[2], -MOTOR_MAX_RPM_NOM, 0.6f);
      CHECK_NEAR(c.targetRpm[3], MOTOR_MAX_RPM_NOM, 0.6f);
    }
    {
      MotionSafetyEngine e;
      arm(e, 100);
      e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                 0, 0, 1000, 0, 2, PIVOT_FRONT), 110);
      auto c = e.stepControl(120, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
      CHECK_NEAR(c.targetRpm[0], -43.607f, 0.6f);
      CHECK_NEAR(c.targetRpm[3], MOTOR_MAX_RPM_NOM, 0.6f);
      CHECK(std::fabs(c.targetRpm[2]) > std::fabs(c.targetRpm[0]) * 5.0f);
    }
    {
      MotionSafetyEngine e;
      arm(e, 100);
      e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                 0, 0, 1000, 0, 2, PIVOT_REAR), 110);
      auto c = e.stepControl(120, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
      CHECK_NEAR(c.targetRpm[0], -MOTOR_MAX_RPM_NOM, 0.6f);
      CHECK_NEAR(c.targetRpm[2], -43.607f, 0.6f);
    }
    {
      // 复合输入归一化后不超额定转速
      MotionSafetyEngine e;
      arm(e, 100);
      e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_MECANUM, MODE_MECANUM_STD,
                                 1000, 0, 1000, 1000), 110);
      auto c = e.stepControl(120, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
      for (int i = 0; i < 4; i++) {
        CHECK(std::fabs(c.targetRpm[i]) <= MOTOR_MAX_RPM_NOM + 0.6f);
      }
    }

    // 漂移左右差速（tsm=0，纯机械差速）
    for (int steer = 400; steer >= -400; steer -= 800) {
      MotionSafetyEngine e;
      arm(e, 100, PROFILE_DRIFT, MODE_DRIFT_NORMAL);
      e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_NORMAL,
                                 500, 0, static_cast<int16_t>(steer), 0, 2, PIVOT_CENTER, 0), 110);
      auto c = e.stepControl(120, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
      const float expect = 2.0f * (steer / 1000.0f) * MOTOR_MAX_RPM_NOM * 0.40f;
      CHECK_NEAR(c.targetRpm[1] - c.targetRpm[0], expect, 0.2f);
      CHECK_NEAR(c.targetRpm[3] - c.targetRpm[2], expect * 0.85f, 0.2f);
      CHECK((steer > 0) ? (c.targetRpm[1] > c.targetRpm[0]) : (c.targetRpm[1] < c.targetRpm[0]));
    }

    // G1..G4 绝对限速
    {
      const float scales[4] = {0.45f, 0.65f, 0.85f, 1.00f};
      float prev = -1.0f;
      for (int g = 1; g <= 4; g++) {
        MotionSafetyEngine e;
        arm(e, 100, PROFILE_DRIFT, MODE_DRIFT_NORMAL);
        e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_NORMAL,
                                   1000, 0, 0, 0, static_cast<uint8_t>(g), PIVOT_CENTER, 0), 110);
        auto c = e.stepControl(120, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
        const float cap = MOTOR_MAX_RPM_NOM * scales[g - 1];
        for (int i = 0; i < 4; i++) CHECK_NEAR(c.targetRpm[i], cap, 0.6f);
        CHECK(cap > prev);
        prev = cap;
      }
    }

    // Forza 刹车优先覆盖油门
    {
      MotionSafetyEngine e;
      arm(e, 100, PROFILE_DRIFT, MODE_DRIFT_FORZA);
      e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_FORZA,
                                 1000, 1000, 0, 0, 4, PIVOT_CENTER, 0), 110);
      auto c = e.stepControl(120, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
      for (int i = 0; i < 4; i++) {
        CHECK_NEAR(c.targetRpm[i], 0.0f, 0.001f);
        CHECK(c.bridgeMode[i] == BRIDGE_BRAKE);
      }
    }
    {
      // 中段刹车：保留部分实测转速 + PWM 限幅
      MotionSafetyEngine e;
      arm(e, 100, PROFILE_DRIFT, MODE_DRIFT_FORZA);
      e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_FORZA,
                                 1000, 500, 0, 0, 2, PIVOT_CENTER, 0), 110);
      const float meas[4] = {200, 200, 200, 200};
      auto c = e.stepControl(120, 0.01f, meas, 0, 0, 0, 11.8f, false);
      for (int i = 0; i < 4; i++) {
        CHECK_NEAR(c.targetRpm[i], 100.0f, 0.01f);
        CHECK(c.pwmOut[i] <= 140 && c.pwmOut[i] >= -140);
      }
    }

    // 手刹 160ms 脉冲
    {
      MotionSafetyEngine e;
      arm(e, 100, PROFILE_DRIFT, MODE_DRIFT_NORMAL);
      e.onValidUdpPacket(makePkt(2, FLAG_HANDBRAKE | FLAG_CTRL_LEASE, PROFILE_DRIFT,
                                 MODE_DRIFT_NORMAL, 500, 0, 0, 0, 4), 120);
      auto c0 = e.stepControl(120, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
      CHECK(c0.bridgeMode[2] == BRIDGE_BRAKE);
      CHECK(c0.bridgeMode[3] == BRIDGE_BRAKE);
      CHECK(c0.bridgeMode[0] != BRIDGE_BRAKE);
      auto c160 = e.stepControl(280, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
      CHECK(c160.bridgeMode[2] == BRIDGE_BRAKE);
      auto c161 = e.stepControl(281, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
      CHECK(c161.bridgeMode[2] != BRIDGE_BRAKE);
      e.onValidUdpPacket(makePkt(3, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_NORMAL,
                                 500, 0, 0, 0, 4), 310);
      e.stepControl(320, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
      e.onValidUdpPacket(makePkt(4, FLAG_HANDBRAKE | FLAG_CTRL_LEASE, PROFILE_DRIFT,
                                 MODE_DRIFT_NORMAL, 500, 0, 0, 0, 4), 330);
      auto again = e.stepControl(340, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
      CHECK(again.bridgeMode[2] == BRIDGE_BRAKE);
    }

    // 防倒车砸桥
    {
      MotionSafetyEngine e;
      arm(e, 100, PROFILE_DRIFT, MODE_DRIFT_NORMAL);
      e.onValidUdpPacket(makePkt(2, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_NORMAL,
                                 -1000, 0, 0, 0, 4), 110);
      auto c = e.stepControl(120, 0.01f, fastRpm, 0, 0, 0, 11.8f, false);
      for (int i = 0; i < 4; i++) CHECK(c.targetRpm[i] >= 0.0f);
      e.onValidUdpPacket(makePkt(3, FLAG_CTRL_LEASE, PROFILE_DRIFT, MODE_DRIFT_NORMAL,
                                 -1000, 0, 0, 0, 4), 130);
      auto r = e.stepControl(140, 0.01f, zeroRpm, 0, 0, 0, 11.8f, false);
      CHECK(r.targetRpm[0] < -100.0f);
    }
  }
  endSection();

  // =========================================================================
  // 8. taskLightingCore1 架构 / 有限相位累加（源码静态审计）
  // =========================================================================
  section("Task/lighting architecture: Core1 50Hz 6144, no cross-core RMT, bounded phase");
  {
    std::string mainSrc = locate("src/main.cpp");
    std::string lightSrc = locate("src/lighting_engine.cpp");
    std::string netSrc = locate("src/net_ota.cpp");
    std::string hwSrc = locate("src/hw_drivers.cpp");

    if (mainSrc.empty() || lightSrc.empty()) {
      ++g_skipped;
      std::printf("    [SKIP] 未找到 src/main.cpp / src/lighting_engine.cpp（请在固件根目录运行）\n");
    } else {
      const std::string mainCode = stripComments(mainSrc);
      const std::string lightCode = stripComments(lightSrc);

      const std::string lightTask = sliceFunction(mainCode, "taskLightingCore1");
      const std::string ctrlTask = sliceFunction(mainCode, "taskControlCore1");
      CHECK(!lightTask.empty());
      CHECK(!ctrlTask.empty());

      // 两个任务都固定在 Core 1，栈 6144
      std::regex reLightTask(
          "xTaskCreatePinnedToCore\\(\\s*taskLightingCore1\\s*,\\s*\"TaskLighting\"\\s*,"
          "\\s*6144\\s*,[^;]*,\\s*1\\s*\\)");
      std::regex reCtrlTask(
          "xTaskCreatePinnedToCore\\(\\s*taskControlCore1\\s*,\\s*\"TaskControl\"\\s*,"
          "\\s*6144\\s*,[^;]*,\\s*1\\s*\\)");
      CHECK(std::regex_search(mainCode, reLightTask));
      CHECK(std::regex_search(mainCode, reCtrlTask));
      CHECK(countOccurrences(mainCode, "xTaskCreatePinnedToCore") == 2);

      // lightingInit() 在任务内、循环之前；20ms 周期
      std::size_t initPos = lightTask.find("lightingInit();");
      std::size_t loopPos = lightTask.find("for (;;)");
      CHECK(initPos != std::string::npos);
      CHECK(loopPos != std::string::npos);
      CHECK(initPos < loopPos);
      CHECK(contains(lightTask, "pdMS_TO_TICKS(20)"));
      CHECK(contains(lightTask, "lightingRenderFrame("));
      CHECK(contains(ctrlTask, "pdMS_TO_TICKS(10)"));
      CHECK(contains(ctrlTask, "gEngine.stepControl("));

      // 无跨核 RMT / 无直接 FastLED
      std::string mainLower = mainCode;
      std::transform(mainLower.begin(), mainLower.end(), mainLower.begin(),
                     [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
      CHECK(mainLower.find("rmt") == std::string::npos);
      CHECK(mainLower.find("ledc") == std::string::npos);
      CHECK(mainLower.find("fastled") == std::string::npos);
      CHECK(countOccurrences(mainCode, "lightingRenderFrame(") == 1);
      CHECK(countOccurrences(mainCode, "lightingInit(") == 1);

      // FastLED.show() 只在 lightingRenderFrame 内（与 lightingInit 同核）
      CHECK(countOccurrences(lightCode, "FastLED.show();") == 2);
      CHECK(lightCode.find("millis()") == std::string::npos);
      CHECK(countOccurrences(lightCode, "micros()") == 1);
      CHECK(contains(lightCode, "inline float advancePhase(float phase, float dt, float freqHz)"));
      CHECK(contains(lightCode, "fmodf(phase, 1.0f)"));
      CHECK(contains(lightCode, "if (phase >= 1.0f || phase < 0.0f)"));
      CHECK(contains(lightCode, "if (dt > 0.10f) dt = 0.10f;"));

      // 所有相位赋值都经过 advancePhase
      std::regex reRawPhase("gClk\\.[A-Za-z0-9_]+\\s*\\+=\\s*dt");
      CHECK(!std::regex_search(lightCode, reRawPhase));
      std::regex rePhase("gClk\\.([A-Za-z0-9_]+)\\s*=\\s*advancePhase\\(gClk\\.\\1");
      int phaseCount = 0;
      for (std::sregex_iterator it(lightCode.begin(), lightCode.end(), rePhase), end;
           it != end; ++it) {
        ++phaseCount;
      }
      CHECK(phaseCount >= 15);

      // 两处 show 是否都在 lightingRenderFrame 内
      std::string frameBody = sliceFunction(lightCode, "lightingRenderFrame");
      CHECK(countOccurrences(frameBody, "FastLED.show();") == 2);

      if (!netSrc.empty()) {
        const std::string netCode = stripComments(netSrc);
        CHECK(countOccurrences(netCode, "portENTER_CRITICAL(&gUiCfgMux)") ==
              countOccurrences(netCode, "portEXIT_CRITICAL(&gUiCfgMux)"));
        CHECK(countOccurrences(netCode, "portENTER_CRITICAL(&gUiCfgMux)") >= 3);
        CHECK(contains(netCode, "if (!OTA_PUBKEY_IS_REAL) return false;"));
        CHECK(contains(netCode, "hwSetQ1Power(false);"));
        CHECK(netCode.find("hwSetQ1Power(false);") < netCode.find("Update.begin("));
        CHECK(contains(netCode, "otaClaimedVer < minAllowedFwVer"));
        CHECK(contains(netCode, "otaExpectedShaHex.length() != 64"));
        CHECK(contains(netCode, "MUST_LOCK_Q1_FIRST"));
        CHECK(contains(netCode, "OTA_PUBKEY_NOT_CONFIGURED"));
      }

      if (!hwSrc.empty()) {
        const std::string hwCode = stripComments(hwSrc);
        const std::string applyBody = sliceFunction(hwCode, "hwApplyMotorCommand");
        CHECK(applyBody.find("hwSetQ1Power(false)") < applyBody.find("hwSetQ1Power(true)"));
        CHECK(contains(hwCode, "if (valid > 20)"));
        CHECK(contains(hwCode, "mag >= 0.4f && mag <= 2.2f"));
        CHECK(contains(hwCode, "ACC_LPF_ALPHA = 0.12f"));
      }
    }
  }
  endSection();

  // =========================================================================
  // 9. 可选并发冒烟
  // =========================================================================
#if defined(CAR_TEST_THREADS)
  section("Cross-core concurrency smoke (ingest vs control step)");
  {
    MotionSafetyEngine e;
    arm(e, 100);
    std::atomic<bool> stop{false};
    std::atomic<int> violations{0};

    std::thread udp([&]() {
      uint16_t seq = 2;
      uint32_t t = 120;
      while (!stop.load(std::memory_order_relaxed)) {
        const uint16_t flags = ((seq & 1u) ? FLAG_CTRL_LEASE
                                           : (FLAG_CTRL_LEASE | FLAG_HANDBRAKE));
        e.onValidUdpPacket(makePkt(seq++, static_cast<uint8_t>(flags), PROFILE_MECANUM,
                                   MODE_MECANUM_STD, 300, 0, 100, 0), t);
        t += 5;
      }
    });

    std::thread ctl([&]() {
      float rpm[4] = {0, 0, 0, 0};
      for (int i = 0; i < 20000; i++) {
        const uint32_t t = 120 + static_cast<uint32_t>(i / 10);
        auto c = e.stepControl(t, 0.001f, rpm, 0, 0, 0, 11.8f, false);
        for (int w = 0; w < 4; w++) {
          if (c.pwmOut[w] < -255 || c.pwmOut[w] > 255) violations.fetch_add(1);
          if (std::fabs(c.targetRpm[w]) > MOTOR_MAX_RPM_NOM * 1.01f) violations.fetch_add(1);
        }
        auto s = e.snapshot(t);
        if (s.state > STATE_FAULT_LATCHED) violations.fetch_add(1);
      }
    });

    ctl.join();
    stop.store(true);
    udp.join();
    CHECK(violations.load() == 0);
  }
  endSection();
#endif

  // -------------------------------------------------------------------------
  std::printf("\n============================================================\n");
  std::printf("checks executed : %d\n", g_checks);
  std::printf("checks failed   : %d\n", g_failures);
  if (g_skipped) std::printf("sections skipped: %d (source files not found)\n", g_skipped);
  if (g_failures == 0) {
    std::printf("ALL V2.1.4 HOST TESTS PASSED\n");
  } else {
    std::printf("V2.1.4 HOST TESTS FAILED\n");
  }
  return (g_failures == 0) ? 0 : 1;
}
