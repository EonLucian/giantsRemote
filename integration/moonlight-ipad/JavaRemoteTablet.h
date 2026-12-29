#pragma once
#include <math.h>
#include <stdint.h>
#include <stdbool.h>
#include <stddef.h>

// Pure C so the exact contact-state machine can be tested without UIKit.
// Never expose local UITouch addresses to the host; send monotonic opaque IDs.
enum JRPadAction { JRPadDown, JRPadMove, JRPadUp, JRPadCancel, JRPadCancelAll };
typedef int (*JRPadSend)(enum JRPadAction, uint32_t, float, float);
typedef struct {
    uintptr_t contacts[2];
    uint32_t id[2], next;
    bool fault;
} JRPadState;

static inline bool JRPadSameAspect(double w, double h, double screenW, double screenH) {
    return w > 0 && h > 0 && screenW > 0 && screenH > 0 &&
        isfinite(w) && isfinite(h) && isfinite(screenW) && isfinite(screenH) &&
        fabs(w * screenH - h * screenW) <= fmax(screenW, screenH) * 0.01;
}

static inline void JRPadReset(JRPadState *pad, JRPadSend send) {
    if ((pad->contacts[0] || pad->contacts[1]) && send(JRPadCancelAll, 0, 0, 0))
        pad->fault = true;
    pad->contacts[0] = pad->contacts[1] = 0;
}

static inline void JRPadStep(JRPadState *pad, uintptr_t finger, enum JRPadAction action,
                             double x, double y, double width, double height, JRPadSend send) {
    if (!finger || pad->fault) return;
    bool inside = isfinite(width) && isfinite(height) && x >= 0 && x < width && y >= 0 && y < height;
    int slot = pad->contacts[0] == finger ? 0 : (pad->contacts[1] == finger ? 1 : -1);
    if (action == JRPadDown) {
        if (slot != -1 || !inside || (pad->contacts[0] && pad->contacts[1])) return;
        slot = pad->contacts[0] ? 1 : 0;
        pad->contacts[slot] = finger;
        if (!++pad->next) ++pad->next;
        if (pad->next == pad->id[1 - slot] && !++pad->next) ++pad->next;
        pad->id[slot] = pad->next;
    } else if (slot == -1) return; // no replay after a reset; require a new down
    if (!inside) action = JRPadCancel; // never clamp an out-of-picture tap onto an edge
    float nx = action == JRPadCancel ? 0 : (float)(x / width);
    float ny = action == JRPadCancel ? 0 : (float)(y / height);
    if (send(action, pad->id[slot], nx, ny)) {
        JRPadReset(pad, send);
        pad->fault = true;
    } else if (action == JRPadUp || action == JRPadCancel) pad->contacts[slot] = 0;
}
