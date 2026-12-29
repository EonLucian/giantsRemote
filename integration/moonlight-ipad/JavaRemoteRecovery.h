#pragma once
#include <errno.h>
#include <stdbool.h>

// ENet reports an unexpected transport disconnect as -1. Intentional exits,
// authentication, codec and protected-content errors must stay terminal.
static inline bool JRTransportInterrupted(int error) {
    return error == -1 || error == ETIMEDOUT || error == ECONNRESET || error == ECONNABORTED ||
           error == ENETUNREACH || error == EHOSTUNREACH || error == ENETDOWN || error == EPIPE;
}

// These are HTTPS reachability checks. Only one new stream may be initiated.
// The foreground device may need a fresh Wi-Fi/cellular path or VPN handshake.
enum { JRRecoveryChecks = 62, JRRecoveryLimitSeconds = 600 };
static inline unsigned JRRecoveryDelay(unsigned attempt) {
    static const unsigned seconds[] = {1, 3, 6};
    return attempt < sizeof(seconds) / sizeof(seconds[0]) ? seconds[attempt] : attempt < JRRecoveryChecks ? 10 : 0;
}

static inline bool JRRecoveryInTime(double started, double now) {
    return now >= started && now - started < JRRecoveryLimitSeconds;
}
