// Included in ControlStream.c after the atomic loss report declaration.
// The RTP writer, ping worker, control receiver and UI have separate ownership.
static atomic_uint jrBytes, jrRepaired, jrFailed, jrPreference, jrFeedback;
static uint32_t jrSequence, jrLastReply;
static uint32_t jrPriorPreference, jrLastManual;
static bool jrSupportsFeedback(void) {
    return IS_SUNSHINE() && encryptedControlStream &&
           (SunshineFeatureFlags & 0x01000000u) && (SunshineFeatureFlags & 0x08000000u) &&
           (EncryptionFeaturesEnabled & SS_ENC_CONTROL_V2);
}
static void jrResetFeedback(void) {
    jrSequence = jrLastReply = jrPriorPreference = jrLastManual = 0;
    atomic_store(&jrBytes, 0); atomic_store(&jrRepaired, 0); atomic_store(&jrFailed, 0);
    atomic_store(&jrPreference, 0); atomic_store(&jrFeedback, 0);
}
void jrAccountVideo(uint32_t bytes, uint32_t repaired, uint32_t failed) {
    if (bytes) atomic_fetch_add_explicit(&jrBytes, bytes, memory_order_relaxed);
    if (repaired) atomic_fetch_add_explicit(&jrRepaired, repaired, memory_order_relaxed);
    if (failed) atomic_fetch_add_explicit(&jrFailed, failed, memory_order_relaxed);
}

// Return 0 to run the original peer-compatible controller. A nonzero
// value carries the target ratio, plus bit 10 for transfer backpressure.
int LiJavaRemoteResponsiveRate(int automatic, int initial) {
    if (!jrSupportsFeedback()) return 0;
    const unsigned mode = automatic ? 0x8000u : 0;
    const unsigned prior = atomic_load(&jrPreference);
    // An established automatic stream can be capped below the initial
    // 10% floor. Never send this cap back as a new startup preference.
    const int minimum = automatic ? ((prior & 0x8000u) ? 10 : 100) : 200;
    if (initial < minimum || initial > 1000) return 0;
    unsigned wanted = mode | (unsigned)initial;
    if (automatic && (prior & 0x8000u)) wanted = prior; // host owns subsequent changes
    atomic_store(&jrPreference, wanted);
    const unsigned result = atomic_load(&jrFeedback);
    if (!automatic || !result || (result & 0x8000u) != mode) return initial | (result & 1024u);
    return (int)(result & 2047u);
}
static void jrPut32(uint8_t* p, uint32_t v) {
    p[0]=(uint8_t)(v>>24); p[1]=(uint8_t)(v>>16); p[2]=(uint8_t)(v>>8); p[3]=(uint8_t)v;
}
static void jrReadFeedback(const uint8_t* p) {
    const uint32_t seq = ((uint32_t)p[0]<<24) | ((uint32_t)p[1]<<16) | ((uint32_t)p[2]<<8) | p[3];
    const unsigned ratio = (p[4]<<8) | p[5];
    if (seq == jrLastReply || seq-jrLastReply >= 0x80000000u || ratio<(p[7] ? 10u : 100u) || ratio>1000 ||
        p[6]>1 || p[7]>1) return;
    jrLastReply=seq;
    atomic_store(&jrFeedback, ratio | (p[6] ? 1024u:0) | (p[7] ? 0x8000u:0));
}
static bool jrBuildFeedback(uint8_t* p) {
    const unsigned choice=atomic_load(&jrPreference);
    if (!choice) return false;
    const uint32_t now=(uint32_t)PltGetMillis();
    if (!(choice & 0x8000u) && choice==jrPriorPreference && now-jrLastManual<1000u) return false;
    jrLastManual=now;
    jrPriorPreference=choice;
    uint32_t rtt=0, variance=0;
    if (!LiGetEstimatedRttInfo(&rtt,&variance)) rtt=0;
    p[0]=1; p[1]=(uint8_t)(choice>>15); p[2]=(uint8_t)((choice & 1023u)>>8); p[3]=(uint8_t)choice;
    jrPut32(p+4,++jrSequence); jrPut32(p+8,now);
    jrPut32(p+12,atomic_load_explicit(&jrBytes,memory_order_relaxed));
    jrPut32(p+16,atomic_load_explicit(&jrRepaired,memory_order_relaxed));
    jrPut32(p+20,atomic_load_explicit(&jrFailed,memory_order_relaxed));
    jrPut32(p+24,rtt); jrPut32(p+28,LiJavaRemoteLossReport());
    return true;
}
