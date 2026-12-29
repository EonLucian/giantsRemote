// Isolated receiver timing test: no Qt, runtime, network or OS display.
#include "../ui/FrameTiming.hpp"
#include <cstdio>

#define CHECK(test) do { if (!(test)) { std::fprintf(stderr, "%d: %s\n", __LINE__, #test); return 1; } } while (false)

int main() {
    FrameTiming pace;
    for (int fps : {24, 30, 60, 90, 120, 144, 240}) {
        pace.reset(fps);
        for (int i = 0; i < 10 * fps; ++i) {
            const auto at = std::int64_t(i) * 1000000 / fps;
            CHECK(pace.wait(at) == 0);
            pace.displayed(at);
        }
    }

    pace.reset(60);
    CHECK(pace.wait(0) == 0);
    pace.displayed(0);
    CHECK(pace.wait(5000) == 7499); // early catch-up pair has an outstanding due time
    CHECK(pace.wait(6000) == 6499); // duplicate notification does not push it back
    CHECK(pace.wait(100000) == 0); // stalled event loop: show the newest frame at once
    pace.displayed(100000);
    CHECK(pace.wait(101000) == 11499); // interrupted pacing still separates the next pair
    CHECK(pace.wait(105000) == 7499);
    CHECK(pace.wait(112499) == 0);
    pace.displayed(112499);
    CHECK(pace.wait(300000) == 0); // genuine idle period must not add playback debt
    pace.displayed(300000);
    CHECK(pace.wait(316666) == 0);

    pace.reset(60);
    auto deliver = [&](std::int64_t t) {
        const auto delay = pace.wait(t);
        pace.displayed(t + delay);
        return delay;
    };
    CHECK(deliver(0) == 0 && deliver(21000) == 0);
    CHECK(deliver(33333) < 1000 && deliver(54333) == 0);
    CHECK(deliver(66666) == 4000);
    CHECK(deliver(200000) == 0 && deliver(216666) == 0);
    // 60 -> 3 -> 60 delivered FPS. The first new sample after each long
    // gap is due immediately. No attempts to replay the missing frames.
    pace.reset(60);
    for (int i=0;i<60;i++) CHECK(deliver(i*16667LL) == 0);
    for (int i=1;i<=15;i++) CHECK(deliver(59*16667LL+i*333333LL) == 0);
    for (int i=1;i<=60;i++) CHECK(deliver((59+i)*16667LL+15*333333LL) == 0);
    std::puts("PASS 60 -> 3 -> 60 FPS: no playback debt or delayed recovery");
    pace.reset(0);
    CHECK(pace.wait(1) == 0);
    pace.displayed(1);
    CHECK(pace.wait(2) == 0);
    std::puts("PASS: pacing after lateness, expiry, duplicate notifications and 7 steady rates");
}
