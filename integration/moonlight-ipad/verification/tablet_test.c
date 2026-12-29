#include "../JavaRemoteTablet.h"
#include <assert.h>
#include <stdio.h>
static int count, fail;
static struct { enum JRPadAction action; uint32_t id; float x, y; } logbook[32];
static int record(enum JRPadAction a, uint32_t p, float x, float y) {
    logbook[count].action = a;
    logbook[count].id = p;
    logbook[count].x = x;
    logbook[count++].y = y;
    return fail;
}
int main(void) {
    JRPadState s = {0};
    assert(JRPadSameAspect(1280,960,1600,1200));
    assert(!JRPadSameAspect(1280,720,1600,1200));
    assert(!JRPadSameAspect(0,720,0,720));
    assert(!JRPadSameAspect(NAN,720,1600,1200));
#define STEP(f,a,x,y) JRPadStep(&s,f,a,x,y,1280,960,record)
    STEP(1,JRPadDown,-1,0); STEP(1,JRPadDown,1280,959);
    STEP(1,JRPadDown,0,960); STEP(1,JRPadDown,NAN,0);
    STEP(1,JRPadMove,10,10); STEP(1,JRPadUp,10,10);
    assert(count == 0);
    STEP(100,JRPadDown,640,480); STEP(200,JRPadDown,0,0);
    STEP(100,JRPadDown,30,40); STEP(300,JRPadDown,0,0);
    assert(count == 2 && logbook[0].id != logbook[1].id);
    assert(logbook[0].x == 0.5f && logbook[0].y == 0.5f && logbook[0].id != 100);
    STEP(200,JRPadMove,600,300);
    assert(logbook[2].id == logbook[1].id && logbook[2].action == JRPadMove);
    STEP(100,JRPadMove,1290,20);
    assert(logbook[3].action == JRPadCancel && logbook[3].id == logbook[0].id);
    STEP(100,JRPadUp,20,20);
    assert(count == 4);
    STEP(200,JRPadUp,20,20);
    assert(logbook[4].id == logbook[1].id && logbook[4].action == JRPadUp);
    STEP(300,JRPadDown,2,2); STEP(400,JRPadDown,3,3);
    JRPadReset(&s,record); JRPadReset(&s,record);
    STEP(300,JRPadMove,0,0); STEP(400,JRPadUp,2,2);
    assert(count == 8 && logbook[7].action == JRPadCancelAll);
    assert(!s.contacts[0] && !s.contacts[1] && !s.fault);
    fail = -1;
    STEP(500,JRPadDown,1,1);
    assert(s.fault && !s.contacts[0] && !s.contacts[1] && logbook[9].action == JRPadCancelAll);
    fail = 0;
    STEP(500,JRPadMove,10,20); STEP(501,JRPadDown,10,20);
    assert(count == 10);
    puts("Tablet state: bounds, NDC, two IDs, cancel, no replay and failed send passed");
}
