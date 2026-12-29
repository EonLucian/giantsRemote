#include "../JavaRemoteViewportRaster.h"
#include <assert.h>
#include <stdio.h>
int main(void) {
    assert(JRViewportCheck(1024,768,1920,1440,1920,1440,1920,1440,1920,1440)==JRFitAligned);
    assert(JRViewportCheck(1180,820,2072,1440,2072,1440,2072,1440,2072,1440)==JRFitAligned);
    assert(JRViewportCheck(1024,768,1920,1440,1920,1440,1920,1440,0,0)==JRFitPending);
    assert(JRViewportCheck(1024,768,1920,1440,1920,1440,1920,1440,2560,1440)==JRFitUnsafe);
    assert(JRViewportCheck(1024,768,1920,1440,1920,1440,2560,1440,2560,1440)==JRFitLetterbox);
    assert(JRViewportCheck(768,1024,1920,1440,1920,1440,1920,1440,1920,1440)==JRFitLetterbox);
    assert(JRViewportCheck(1024,768,1920,1440,3840,1440,3840,1440,3200,1200)==JRFitAligned);
    assert(JRViewportCheck(1024,768,1920,1440,1920,1440,1440,1080,1440,1080)==JRFitAligned);
    assert(JRViewportCheck(1024,768,1920,1440,1920,1440,1440,0,1440,1080)==JRFitUnsafe);
    puts("PASS viewport fit, changed orientation, coded mismatch, same-aspect resize and multi-monitor");
}
