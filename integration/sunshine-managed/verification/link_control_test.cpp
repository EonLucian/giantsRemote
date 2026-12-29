// Exercise the production controller with deterministic delivery traces.
// No sockets, clocks, UI, GPU or simulated substitutes for the controller.
#include "../desktop-services/jrc_link_control.hpp"
#include <cassert>
#include <cstdio>
#include <string>

struct Trace {
    jrc::link_controller controller;
    jrc::link_report report {true,1000,1,0,0,0,0,40,0};
    int ms = 0;
    Trace(unsigned ratio=1000, uint32_t start=0) {
        report.initial=ratio;
        report.sequence=report.bytes=report.stamp=start;
        controller.sent=start;
        push();
    }
    void push() {
        assert(controller.observe(report,ms,20,1200));
        assert(controller.target>=10 && controller.target<=1000);
        assert(controller.fec>=-1 && controller.fec<=20);
    }
    void step(unsigned tx, unsigned delivered, unsigned rtt=40, unsigned fixed=0,
              unsigned failed=0, unsigned millis=100) {
        controller.sent+=tx;
        report.bytes+=delivered;
        report.repaired+=fixed;
        report.failed+=failed;
        report.stamp+=millis;
        report.sequence++;
        report.rtt=rtt;
        ms+=millis;
        push();
    }
    void clean(int frames) { while (frames--) step(250000,250000); }
};

static void wire_and_modes() {
    std::string wire(32,0);
    wire[0]=1; wire[1]=1; wire[2]=3; wire[3]=char(232); wire[7]=1;
    wire[12]=char(0xff); wire[27]=80; wire[31]=2;
    jrc::link_report parsed;
    assert(jrc::link_report::parse(wire,parsed) && parsed.initial==1000 && parsed.rtt==80 &&
           parsed.bytes==0xff000000 && parsed.sequence==1 && parsed.loss==2);
    for (int i=0;i<32;i++) assert(!jrc::link_report::parse(wire.substr(0,i),parsed));
    assert(!jrc::link_report::parse(wire+'x',parsed));
    for (int i : {0,1,2,24,31}) {
        auto corrupt=wire;
        corrupt[i]=char(0xff);
        assert(!jrc::link_report::parse(corrupt,parsed));
    }
    Trace a(1000,0xfffffffd);
    auto stale=a.report;
    a.clean(30);
    assert(a.controller.target==1000 && a.controller.enabled && a.controller.fec==10);
    assert(!a.controller.observe(stale,a.ms,20,1200));
    assert(!a.controller.observe(a.report,a.ms,20,1200));
    a.report.automatic=false; a.report.initial=420;
    a.step(250000,100,700,0,8);
    assert(!a.controller.enabled && !a.controller.pressure && a.controller.fec==-1);
    a.step(250000,100,700,0,8,1000);
    assert(a.controller.target==420);
    a.report.automatic=true; a.report.initial=700;
    a.step(250000,250000);
    assert(a.controller.target==700);
    a.report.initial=1000; a.step(250000,250000);
    assert(a.controller.target==700);
    std::puts("PASS wire bounds, wraparound, replay, manual freeze, automatic restart");
}

static void limited(int duration) {
    Trace t;
    t.clean(30);
    const int start=t.ms;
    int first=-1, within=-1;
    unsigned minimum=1000;
    // Model an active 20 Mbit/s video budget and 5 Mbit/s delivered data.
    // No claim about end-to-end latency, radio overhead or visual quality.
    for (int i=0;i<duration/100;i++) {
        const auto bytes=250*t.controller.target;
        const bool full=bytes>62500;
        t.step(bytes,std::min(62500u,bytes),full?130:40);
        if (first<0 && t.controller.target<1000) first=t.ms-start;
        if (within<0 && t.controller.target<=250) within=t.ms-start;
        minimum=std::min(minimum,t.controller.target);
    }
    assert(first>0 && within>0 && within<=1000 && minimum>=100);
    t.clean(240);
    assert(t.controller.target==1000 && t.controller.fec==10);
    std::printf("PASS 20 -> 5 Mbps for %d ms, first cut %d ms, within 5 Mbps %d ms, minimum %u/1000, recovered\n",
                duration,first,within,minimum);
}

int main() {
    wire_and_modes();
    limited(3000);
    limited(15000);
    Trace steady;
    steady.clean(35);
    for (int i=0;i<40;i++) steady.step(250000,250000,115);
    steady.clean(40);
    assert(steady.controller.target==1000 && !steady.controller.pressure);
    steady.step(250000,250000,40,8);
    assert(steady.controller.fec==20 && steady.controller.pressure);
    steady.clean(30);
    assert(steady.controller.fec==10 && steady.controller.target==1000);
    assert(jrc::link_controller::protection(0,true,true,false)==0);
    assert(jrc::link_controller::protection(90,true,true,false)==90);
    steady.step(250000,62500,160,6,3);
    assert(steady.controller.fec<=7 && steady.controller.pressure);
    std::puts("PASS delay-only route change, repair-only loss, bounded congestion FEC");
    for (auto gap : {1000,2000,3000}) {
        Trace a(500);
        for (int i=0;i<80;i++) a.step(1200,1200);
        assert(a.controller.target==500);
        a.step(0,0,250,0,0,gap);
        for (int i=0;i<gap/100;i++) a.step(125000,0,250);
        assert(a.controller.target==500);
        a.step(150000,150000,40,0,0,300);
        a.clean(180);
        assert(a.controller.target==1000);
    }
    std::puts("PASS idle desktop, lost reports, 1/2/3 s blackout, return without stale counters");
    Trace repeat;
    repeat.clean(20);
    unsigned changes=0;
    for (int i=0;i<160;i++) {
        const bool dip=i%40<3;
        const auto old=repeat.controller.target;
        repeat.step(250000,dip?62500:250000,dip?110:40);
        if (repeat.controller.target!=old) ++changes;
    }
    assert(changes>0 && changes<24);
    repeat.clean(180);
    assert(repeat.controller.target==1000);
    std::printf("PASS repeated 300 ms dips, %u rate changes, recovered\n",changes);
    Trace loss;
    loss.clean(20);
    loss.report.loss=256+12;
    loss.clean(1);
    assert(loss.controller.target==720);
    loss.clean(10);
    assert(loss.controller.target==720);
    loss.clean(100);
    assert(loss.controller.target==1000);
    std::puts("PASS one application per legacy loss interval");
    Trace gaps;
    gaps.clean(30);
    for (int i=0;i<10;++i) {
        gaps.step(250000,0);
        gaps.step(250000,200000,40,0,7);
        if (i%3==0) gaps.report.loss+=256;
        gaps.report.loss=(gaps.report.loss&~255u)|13u;
        gaps.clean(8);
        assert(gaps.controller.target==720 && gaps.controller.fec==20);
    }
    gaps.clean(90);
    assert(gaps.controller.target==1000);
    Trace shallow;
    shallow.clean(30);
    for(int i=0;i<3;i++) shallow.step(250000,62500,40,0,2);
    assert(shallow.controller.target<=250 && shallow.controller.fec<=7);
    std::puts("PASS repeated radio gaps without compounding cuts, shallow-buffer bottleneck without RTT growth");
    for (const unsigned congestedRtt : {40u,140u}) {
        Trace cliff;
        for (int i=0;i<30;i++) cliff.step(750000,750000);
        int first = 0, within = 0;
        unsigned budget = 0, peak = 0;
        int consecutive = 0, recovery = 0;
        for (int i=100;i<=15000;i+=100) {
            const auto tx = 750u * cliff.controller.target;
            cliff.step(tx,std::min(tx,37500u),tx>37500 ? congestedRtt : 40);
            if (!first && cliff.controller.target < 1000) first=i;
            if (!within && cliff.controller.target <= 50) {
                within=i;
                budget=60*cliff.controller.target;
            }
            if (within) {
                // An upward probe must not turn into a sustained overload.
                peak = std::max(peak, 60 * cliff.controller.target);
                consecutive = cliff.controller.target > 50 ? consecutive + 100 : 0;
                assert(peak <= 3200 && consecutive <= 600);
            }
        }
        assert(first && within && within<=1000);
        for (int i=0;i<360;i++) {
            const auto tx=750u * cliff.controller.target;
            cliff.step(tx,tx);
            if (!recovery && cliff.controller.target == 1000) recovery = (i+1)*100;
        }
        assert(cliff.controller.target == 1000 && recovery && recovery <= 18000);
        std::printf("PASS 60 -> 3 Mbps, RTT %u ms, first cut %d ms, within %d ms at %u Kbps, "
                    "probe peak %u Kbps, recovered in %d ms\n",
                    congestedRtt,first,within,budget,peak,recovery);
    }
}
