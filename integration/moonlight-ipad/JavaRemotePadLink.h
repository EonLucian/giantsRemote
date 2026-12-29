#pragma once
#include <stdbool.h>
#include <stdint.h>
#include <string.h>
#include <math.h>

#define GR_PAD_MAX_IPA (96u * 1024u * 1024u)
#define GR_PAD_CHUNK (512u * 1024u)
#define GR_PAD_FRAME (768u * 1024u)

// Host order IPv4. The desktop has one explicit listener, never a public URL.
static inline bool GRPadAddress(uint32_t ip) {
    return (ip >> 24) == 10 || (ip >> 20) == 0xac1 || (ip >> 16) == 0xc0a8 ||
           (ip >> 22) == 0x191;
}
static inline bool GRPadField(const char *s, size_t n, bool hex) {
    if (!s || strlen(s) != n) return false;
    for (size_t i = 0; i < n; i++)
        if (!(s[i] >= '0' && s[i] <= '9') && !(hex && s[i] >= 'a' && s[i] <= 'f')) return false;
    return true;
}
static inline bool GRPadNewer(const char *from, const char *to, const char *digest, int64_t length) {
    return GRPadField(from,14,false) && GRPadField(to,14,false) && strcmp(to,from)>0 &&
           GRPadField(digest,64,true) && length>0 && length<=GR_PAD_MAX_IPA;
}
static inline bool GRPadInput(double x, double y, double age) {
    return x>=0 && x<1 && y>=0 && y<1 && age>=0 && age<1.5;
}
