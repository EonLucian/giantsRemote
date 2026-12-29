#pragma once
#include <math.h>

#ifdef __OBJC__
BOOL GRHardware444Available(void);
#endif

// Regular colour, calibrated to the desktop client's 16:9 presets. The
// final canvas may include multiple panels or be capped by the codec.
static inline int JRStartingKbps(int requestedHeight, int fps, int width, int height) {
    if (requestedHeight != 720 && requestedHeight != 1080 && requestedHeight != 1440)
        requestedHeight = 1440;
    if (fps <= 0) fps = 60;
    const double base = requestedHeight == 720 ? 10 : requestedHeight == 1080 ? 20 : 40;
    const double multiplier = fps / 60.0;
    const double rate = round(base * (multiplier > 1.0 ? sqrt(multiplier) : multiplier)) * 1000.0;
    const double pixels = (requestedHeight * 16 / 9) * requestedHeight;
    const double factor = width > 0 && height > 0 ? fmax(1., width * (double)height / pixels) : 1.;
    return (int)lround(fmin(100000., fmax(2000., rate * factor)));
}

static inline int GRChromaBudget(int kbps,int full) {
    // Keep the same negotiated ceiling as the Windows 4:4:4 preset.
    return full ? (kbps >= 50000 ? 100000 : kbps*2) : kbps;
}

static inline int GRCanRequest444(int width,int height,int fps) {
    return width>=128 && height>=128 && width<=2560 && height<=2560 &&
           width*height<=2560*1440 && fps>0 && fps<=60;
}

// A 2×720p canvas can fit the pixel limit. Only request full chroma
// for one display or the explicitly selected tile of a larger desktop.
static inline int GRSingleDisplay444(int overview,int displayCount,int hasKey) {
    return !overview && (displayCount==1 || (displayCount>1 && hasKey));
}

// A fixed user choice stays in Mbps even if an earlier, automatic encoder
// change finishes late. The host accepts 20–100% of the active budget.
static inline int JRManualPermille(double mbps, int kbps) {
    if (kbps <= 0 || !(mbps > 0)) return 1000;
    return (int)lround(fmin(1000., fmax(200., mbps * 1000000. / kbps)));
}
