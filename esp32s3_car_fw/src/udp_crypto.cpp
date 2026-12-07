#include "udp_crypto.h"
#include <string.h>

#ifdef ARDUINO
#include "mbedtls/md.h"
void computeUdpMacTag(const uint8_t key[SESSION_KEY_LEN],
                      const uint8_t* data,
                      size_t len,
                      uint8_t outTag[UDP_MAC_BYTES]) {
  uint8_t fullMac[32];
  const mbedtls_md_info_t* info = mbedtls_md_info_from_type(MBEDTLS_MD_SHA256);
  mbedtls_md_hmac(info, key, SESSION_KEY_LEN, data, len, fullMac);
  memcpy(outTag, fullMac, UDP_MAC_BYTES);
}
#else
// Self-contained RFC 2104 HMAC-SHA256 for host unit tests (matches mbedTLS & Java HmacSHA256 bit-for-bit)
namespace {
static inline uint32_t rotr32(uint32_t x, uint32_t n) { return (x >> n) | (x << (32 - n)); }

static void sha256_raw(const uint8_t* msg, size_t len, uint8_t out[32]) {
  static const uint32_t K[64] = {
    0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,
    0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,
    0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,
    0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,
    0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,
    0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,
    0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,
    0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2
  };
  uint32_t H[8] = {
    0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,
    0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19
  };
  size_t bitLen = len * 8;
  size_t total = ((len + 9 + 63) / 64) * 64;
  uint8_t buf[256] = {0};
  memcpy(buf, msg, len);
  buf[len] = 0x80;
  for (int i = 0; i < 8; i++) buf[total - 1 - i] = static_cast<uint8_t>((bitLen >> (i * 8)) & 0xFF);
  for (size_t off = 0; off < total; off += 64) {
    uint32_t w[64];
    for (int i = 0; i < 16; i++) {
      w[i] = (uint32_t(buf[off+i*4])<<24)|(uint32_t(buf[off+i*4+1])<<16)|(uint32_t(buf[off+i*4+2])<<8)|buf[off+i*4+3];
    }
    for (int i = 16; i < 64; i++) {
      uint32_t s0 = rotr32(w[i-15],7) ^ rotr32(w[i-15],18) ^ (w[i-15]>>3);
      uint32_t s1 = rotr32(w[i-2],17) ^ rotr32(w[i-2],19) ^ (w[i-2]>>10);
      w[i] = w[i-16] + s0 + w[i-7] + s1;
    }
    uint32_t a=H[0],b=H[1],c=H[2],d=H[3],e=H[4],f=H[5],g=H[6],h=H[7];
    for (int i = 0; i < 64; i++) {
      uint32_t S1 = rotr32(e,6)^rotr32(e,11)^rotr32(e,25);
      uint32_t ch = (e&f)^((~e)&g);
      uint32_t t1 = h + S1 + ch + K[i] + w[i];
      uint32_t S0 = rotr32(a,2)^rotr32(a,13)^rotr32(a,22);
      uint32_t maj = (a&b)^(a&c)^(b&c);
      uint32_t t2 = S0 + maj;
      h=g; g=f; f=e; e=d+t1; d=c; c=b; b=a; a=t1+t2;
    }
    H[0]+=a; H[1]+=b; H[2]+=c; H[3]+=d; H[4]+=e; H[5]+=f; H[6]+=g; H[7]+=h;
  }
  for (int i = 0; i < 8; i++) {
    out[i*4]=(H[i]>>24)&0xFF; out[i*4+1]=(H[i]>>16)&0xFF; out[i*4+2]=(H[i]>>8)&0xFF; out[i*4+3]=H[i]&0xFF;
  }
}
} // namespace

void computeUdpMacTag(const uint8_t key[SESSION_KEY_LEN],
                      const uint8_t* data,
                      size_t len,
                      uint8_t outTag[UDP_MAC_BYTES]) {
  uint8_t kPad[64] = {0};
  memcpy(kPad, key, SESSION_KEY_LEN);
  uint8_t inner[128] = {0};
  uint8_t outer[96] = {0};
  for (int i = 0; i < 64; i++) { inner[i] = kPad[i] ^ 0x36; outer[i] = kPad[i] ^ 0x5c; }
  memcpy(inner + 64, data, len);
  sha256_raw(inner, 64 + len, outer + 64);
  uint8_t fullMac[32];
  sha256_raw(outer, 96, fullMac);
  memcpy(outTag, fullMac, UDP_MAC_BYTES);
}
#endif
