// C11. Use the exact feedback implementation shared by iPad and Qt.
#include <assert.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdbool.h>
#include <stdio.h>
#include <string.h>
#define IS_SUNSHINE() 1
#define SS_ENC_CONTROL_V2 4
static bool encryptedControlStream=true;
static uint32_t SunshineFeatureFlags=0x08000000, EncryptionFeaturesEnabled=4, now;
static uint64_t PltGetMillis(void) { return now; }
static bool LiGetEstimatedRttInfo(uint32_t* rtt,uint32_t* variance) {
    *rtt=37; *variance=3; return true;
}
static uint32_t LiJavaRemoteLossReport(void) { return 0x0118; }
#include "../JavaRemoteFeedback.inc"

int main(void) {
    uint8_t b[32]={0};
    jrResetFeedback();
    assert(!LiJavaRemoteResponsiveRate(1,1000) && !jrBuildFeedback(b));
    SunshineFeatureFlags |= 0x01000000;
    encryptedControlStream=false;
    assert(!LiJavaRemoteResponsiveRate(1,1000));
    encryptedControlStream=true;
    assert(!LiJavaRemoteResponsiveRate(1,99) && !LiJavaRemoteResponsiveRate(0,199));
    assert(LiJavaRemoteResponsiveRate(1,1000)==1000);
    jrAccountVideo(1200,0,0); jrAccountVideo(1200,0,1); jrAccountVideo(0,3,0);
    now=100;
    assert(jrBuildFeedback(b));
    const uint8_t expected[32]={1,1,3,232, 0,0,0,1, 0,0,0,100, 0,0,9,96,
                                0,0,0,3, 0,0,0,1, 0,0,0,37, 0,0,1,24};
    assert(!memcmp(b,expected,sizeof(b)));
    now+=100;
    assert(jrBuildFeedback(b) && b[7]==2);
    uint8_t reply[8]={0,0,0,2, 1,244, 1,1};
    jrReadFeedback(reply);
    assert(LiJavaRemoteResponsiveRate(1,1000)==(500|1024));
    reply[3]=1; reply[5]=1; jrReadFeedback(reply);
    assert(LiJavaRemoteResponsiveRate(1,1000)==(500|1024));
    reply[3]=3; reply[4]=10; jrReadFeedback(reply);
    assert(LiJavaRemoteResponsiveRate(1,1000)==(500|1024));
    reply[3]=4; reply[4]=0; reply[5]=45; jrReadFeedback(reply);
    assert(LiJavaRemoteResponsiveRate(1,500)==(45|1024));
    assert(LiJavaRemoteResponsiveRate(1,45)==(45|1024));
    assert(jrBuildFeedback(b) && b[2]==3 && b[3]==232);
    reply[3]=5; reply[5]=9; jrReadFeedback(reply);
    assert(LiJavaRemoteResponsiveRate(1,45)==(45|1024));
    assert((LiJavaRemoteResponsiveRate(0,200)&1023)==200);
    assert(jrBuildFeedback(b) && !b[1] && b[3]==200);
    now+=900; assert(!jrBuildFeedback(b));
    now+=100; assert(jrBuildFeedback(b));
    assert((LiJavaRemoteResponsiveRate(0,450)&1023)==450 && jrBuildFeedback(b));
    jrResetFeedback();
    assert(!jrBuildFeedback(b) && LiJavaRemoteResponsiveRate(1,800)==800);
    assert(jrBuildFeedback(b) && b[7]==1 && !b[15] && !b[19] && !b[23]);
    puts("PASS negotiated C feedback, network byte order, replay, manual throttle and session reset");
}
