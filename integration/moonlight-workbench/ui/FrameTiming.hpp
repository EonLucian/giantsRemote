#pragma once

#include <algorithm>
#include <cstdint>

// One deadline for the newest frame, never a replay queue. All timestamps
// are local monotonic microseconds, unrelated to host or wall-clock time.
class FrameTiming {
    using Time = std::int64_t;
public:
    void reset(int requestedFps) {
        period = requestedFps >= 24 && requestedFps <= 240 ? 1000000 / requestedFps : 0;
        lastArrival = lastDisplay = previousBurst = due = -1;
        moderateUntil = 0;
        latePairs = 0;
        late = false;
        smoothUntil = next = 0;
    }

    Time wait(Time now) {
        if (!period) return 0;
        if (due >= 0) return std::max<Time>(0, due - now);
        // A delayed pending frame may have just been shown even when its
        // original arrival is old. Do not erase that fresh presentation.
        const auto lastActivity = std::max(lastArrival, lastDisplay);
        if (lastActivity >= 0 && now - lastActivity > 3 * period) {
            // No debt after an idle desktop, suspend, or a long decoder stall.
            previousBurst = lastDisplay = -1;
            smoothUntil = 0;
            moderateUntil = 0;
            latePairs = 0;
            late = false;
        }
        // Two successive late/early pairs indicate jitter even when the
        // early frames are too far apart to count as a catch-up burst.
        // Smooth only the early side, and only briefly. Late frames never
        // wait for a full jitter buffer to fill.
        if (lastArrival >= 0) {
            const auto delta = now - lastArrival;
            if (late && delta >= period / 2 && delta < period * 4 / 5) {
                if (++latePairs >= 2) moderateUntil = now + 12 * period;
            } else if (delta <= period * 6 / 5) {
                latePairs = 0;
            }
            late = delta > period * 6 / 5 && delta < 2 * period;
        }
        if (lastArrival >= 0 && now - lastArrival < period / 2) {
            if (previousBurst >= 0 && now - previousBurst < 1500000)
                smoothUntil = now + 1000000;
            previousBurst = now;
        }
        lastArrival = now;
        if (lastDisplay < 0) return 0;
        // A single catch-up pair only needs minimum spacing. On repeated
        // bursts, preserve cadence briefly, never buffering a whole frame.
        due = lastDisplay + 3 * period / 4;
        if (now < smoothUntil) {
            const Time headroom = std::min<Time>(6500, 2 * period / 5);
            due = std::max(due, std::min(next, now + headroom));
        } else if (now < moderateUntil) {
            const Time headroom = std::min<Time>(4000, period / 4);
            due = std::max(due, std::min(next, now + headroom));
        }
        return std::max<Time>(0, due - now);
    }

    void displayed(Time now) {
        // Carry fractional timing across coarse timer wakeups. A late frame
        // establishes a new phase immediately rather than delaying another.
        next = (due >= 0 && now - due <= 1500 ? due : now) + period;
        lastDisplay = now;
        due = -1;
    }
private:
    Time period = 0, lastArrival = -1, lastDisplay = -1;
    Time previousBurst = -1, smoothUntil = 0, next = 0, due = -1, moderateUntil = 0;
    unsigned latePairs = 0;
    bool late = false;
};
