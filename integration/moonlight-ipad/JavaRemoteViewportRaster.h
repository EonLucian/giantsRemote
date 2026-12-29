#ifndef JAVA_REMOTE_VIEWPORT_RASTER_H
#define JAVA_REMOTE_VIEWPORT_RASTER_H
#include <math.h>

typedef struct { int width, height; } JRViewportRaster;
static inline JRViewportRaster JRViewportForSuperScreen(double width, double height) {
    if (!isfinite(width) || !isfinite(height) || width < 1 || height < 1)
        return (JRViewportRaster){0, 0};
    double shorter=fmin(width,height), longer=fmax(width,height);
    if (longer / shorter > 2.0) return (JRViewportRaster){0, 0};
    double scale=fmin(1440.0 / shorter, 2560.0 / longer);
    return (JRViewportRaster){2*(int)round(width*scale/2),2*(int)round(height*scale/2)};
}
// One margin calculation for decoded raster, host canvas and viewport. Aspect
// matching is symmetric enough for threshold decisions and permits small
// even-pixel rounding while rejecting a 4:3/16:9 discrepancy.
static inline double JRAspectMargin(double outerW, double outerH, double innerW, double innerH) {
    if (!isfinite(outerW) || !isfinite(outerH) || !isfinite(innerW) || !isfinite(innerH) ||
        outerW < 1 || outerH < 1 || innerW < 1 || innerH < 1) return INFINITY;
    double scale=fmin(outerW/innerW,outerH/innerH);
    return fmax(outerW-innerW*scale,outerH-innerH*scale)*0.5;
}

typedef enum { JRFitPending, JRFitUnsafe, JRFitLetterbox, JRFitAligned } JRViewportFit;
static inline JRViewportFit JRViewportCheck(double viewportW, double viewportH, double selectedW, double selectedH,
                                            double canvasW, double canvasH, double expectedW, double expectedH,
                                            double sampleW, double sampleH) {
    if (!isfinite(JRAspectMargin(viewportW,viewportH,selectedW,selectedH)) ||
        !isfinite(JRAspectMargin(canvasW,canvasH,expectedW,expectedH))) return JRFitUnsafe;
    if (sampleW == 0 && sampleH == 0) return JRFitPending;
    if (JRAspectMargin(expectedW,expectedH,sampleW,sampleH) > 2.0) return JRFitUnsafe;
    // Existing hosts may legitimately send a padded canvas. Keep the
    // established fit path, but do not label that stream as matched.
    return JRAspectMargin(sampleW,sampleH,canvasW,canvasH) <= 2.0 &&
           JRAspectMargin(viewportW,viewportH,selectedW,selectedH) <= 1.0 ? JRFitAligned : JRFitLetterbox;
}
#endif
