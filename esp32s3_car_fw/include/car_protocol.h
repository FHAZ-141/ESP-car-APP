#pragma once
#include <stdint.h>
#include <stddef.h>
#include <string.h>

// ================= 36-Byte Decoupled UDP Binary Control Frame (Little-Endian) =================
// Upgraded in v1.1: 96-bit (12-byte) truncated HMAC-SHA256 + explicit FLAG_CTRL_LEASE bit
constexpr uint16_t UDP_MAGIC_HEADER = 0xAA55;
constexpr size_t   UDP_HEADER_BYTES = 24;
constexpr size_t   UDP_MAC_BYTES    = 12; // 96-bit truncated HMAC-SHA256
constexpr size_t   UDP_PACKET_BYTES = UDP_HEADER_BYTES + UDP_MAC_BYTES; // 36 bytes
constexpr size_t   SESSION_KEY_LEN  = 16; // 128-bit hardware TRNG session key

enum DriveFlags : uint8_t {
  FLAG_UNLOCK_REQ = (1u << 0), // Edge-triggered Q1 unlock (requires zero inputs + active lease)
  FLAG_ESTOP      = (1u << 1), // Highest-priority software E-STOP (latched!)
  FLAG_HANDBRAKE  = (1u << 2), // Drift rear dynamic-brake hold (Street / Normal / Forza)
  FLAG_HEADLESS   = (1u << 3), // Mecanum headless coordinate rotation (disabled if IMU offline)
  FLAG_CTRL_LEASE = (1u << 4), // Must be 1 while foreground app has live touch/gamepad lease
  FLAG_USER_LOCK  = (1u << 5)  // User-initiated quiet lock -> STATE_LOCKED (no FAULT_LATCHED / L7 strobe)
};

enum TireProfile : uint8_t {
  PROFILE_MECANUM = 0, // 68mm Mecanum (retained for backward compatibility)
  PROFILE_DRIFT   = 1  // 65mm PVC Drift (default profile, strafe disabled)
};

enum DriveSubMode : uint8_t {
  MODE_IDLE          = 0,
  MODE_MECANUM_STD   = 1,
  MODE_DRIFT_NORMAL  = 2,
  MODE_DRIFT_FORZA   = 3,
  MODE_DRIFT_STREET  = 4  // Ordinary RC car feel (bicycle virtual steer, no zero-speed tank spin)
};

enum PivotCenter : uint8_t {
  PIVOT_CENTER = 0,
  PIVOT_FRONT  = 1,
  PIVOT_REAR   = 2
};

#pragma pack(push, 1)
struct UdpDrivePacket {
  uint16_t magic;                  // 0..1   : 0xAA55
  uint16_t seq;                    // 2..3   : monotonic sequence (anti-replay)
  uint32_t sessionId;              // 4..7   : active lease session ID
  uint8_t  flags;                  // 8      : DriveFlags bitmask
  uint8_t  profile;                // 9      : TireProfile (0=Mecanum, 1=Drift)
  uint8_t  mode;                   // 10     : DriveSubMode
  uint8_t  gear;                   // 11     : 1..4 (Drift only)
  uint8_t  pivotCenter;            // 12     : PivotCenter (Mecanum only)
  int16_t  throttle;               // 13..14 : -1000..+1000
  uint16_t brake;                  // 15..16 : 0..1000 (overrides throttle & reverse)
  int16_t  steer;                  // 17..18 : -1000..+1000 (+ = left/CCW, - = right/CW)
  int16_t  strafe;                 // 19..20 : -1000..+1000 (forced 0 in Drift profile)
  uint8_t  tsmGain;                // 21     : 0..100 (%)
  uint8_t  macroCtrl;              // 22     : low4=macroId(0..15), high4=macroSeq(0..15)
  uint8_t  rsv;                    // 23     : reserved 0x00
  uint8_t  macTag[UDP_MAC_BYTES];  // 24..35 : 96-bit truncated HMAC-SHA256(sessionKey, bytes[0..23])
};
#pragma pack(pop)

static_assert(sizeof(UdpDrivePacket) == UDP_PACKET_BYTES, "UdpDrivePacket must be exactly 36 bytes");

// Anti-replay 16-bit sequence check (returns true if newSeq is strictly newer within +32767 window)
inline bool isSeqNewer(uint16_t newSeq, uint16_t lastSeq, bool hasPrev) {
  if (!hasPrev) return true;
  int16_t diff = static_cast<int16_t>(newSeq - lastSeq);
  return diff > 0;
}

// Compute 12-byte (96-bit) truncated HMAC-SHA256 over first 24 bytes of UdpDrivePacket
void computeUdpMacTag(const uint8_t key[SESSION_KEY_LEN], const uint8_t* data, size_t len, uint8_t outTag[UDP_MAC_BYTES]);

// Constant-time 12-byte tag comparison
inline bool verifyUdpMacTag(const uint8_t key[SESSION_KEY_LEN], const UdpDrivePacket& pkt) {
  uint8_t expected[UDP_MAC_BYTES];
  computeUdpMacTag(key, reinterpret_cast<const uint8_t*>(&pkt), UDP_HEADER_BYTES, expected);
  uint8_t diff = 0;
  for (size_t i = 0; i < UDP_MAC_BYTES; i++) diff |= (expected[i] ^ pkt.macTag[i]);
  return diff == 0;
}
