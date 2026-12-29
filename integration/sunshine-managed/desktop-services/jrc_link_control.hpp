#pragma once
#include <algorithm>
#include <atomic>
#include <cstdint>
#include <string_view>

namespace jrc {
  // Fields on the wire are big endian. Cumulative counters make lost
  // reports harmless. Sequence and clock are scoped to one control stream.
  struct link_report {
    bool automatic {};
    unsigned initial {};
    uint32_t sequence {}, stamp {}, bytes {}, repaired {}, failed {}, rtt {}, loss {};
    static bool parse(std::string_view data, link_report &out) {
      if (data.size() != 32 || data[0] != 1 || uint8_t(data[1]) > 1) return false;
      auto u32 = [&](int at) {
        uint32_t n = 0;
        for (int i = at; i < at + 4; ++i) n = n * 256 + uint8_t(data[i]);
        return n;
      };
      out = {data[1] != 0, u32(0) & 65535, u32(4), u32(8), u32(12), u32(16),
             u32(20), u32(24), u32(28)};
      return out.initial >= (out.automatic ? 100u : 200u) && out.initial <= 1000 &&
             out.rtt <= 10000 && (out.loss & 255) <= 100;
    }
  };

  struct link_controller {
    // Only the network worker writes sent, using data shards including
    // padding, not parity, the encryption prefix or reconstructed bytes.
    std::atomic<uint32_t> sent {0};
    std::atomic<bool> enabled {false};
    std::atomic<int> fec {-1};
    std::atomic<bool> pressure {false};
    unsigned target = 1000, replied = 0;
    bool automatic = false;
    // The remaining fields belong exclusively to the control thread.
    link_report previous {};
    uint32_t tx {}, previous_loss {};
    int64_t last = -1, changed = -10000, warn_until = 0, repair_until = 0, probe_after = 0;
    int64_t reply_after = 0, warm_until = 0;
    int64_t burst_until = 0, congestion_until = 0;
    unsigned stress = 0, clean = 0, strikes = 0, failed_probe = 0, stable = 0;
    unsigned deep_limit = 0;
    double base = 0, smooth = 0, previous_delay = 0;
    struct sample { uint32_t tx, rx, ms; };
    sample window[3] {};
    unsigned count = 0;

    static int protection(int maximum, bool busy, bool recovery, bool warm) {
      if (maximum <= 0 || maximum > 80) return maximum;
      if (busy) return std::max(1, maximum / 3);
      if (recovery || warm) return maximum;
      return std::max(1, maximum / 2);
    }

    // No shared wall clock. One monotonic timestamp on the client for
    // delivery rate, one on the host for cooldowns and stale burst rejection.
    bool observe(link_report in, int64_t now, int maximum_fec, unsigned packet_bytes) {
      const bool first = last < 0;
      uint32_t seq = in.sequence - previous.sequence;
      if (!first && (!seq || seq >= 0x80000000u || now < last)) return false;
      const auto elapsed = now - last;
      const bool mode = first || in.automatic != automatic;
      const uint32_t sent_now = sent.load(std::memory_order_relaxed);
      const uint32_t tx_delta = sent_now - tx, rx_delta = in.bytes - previous.bytes;
      const uint32_t fixed = in.repaired - previous.repaired, lost = in.failed - previous.failed;
      const uint32_t dt = in.stamp - previous.stamp;
      const bool fresh_loss = in.loss && in.loss != previous_loss;
      const unsigned loss = fresh_loss ? in.loss & 255 : 0;
      if (in.loss) previous_loss = in.loss;
      previous = in;
      last = now;
      tx = sent_now;
      automatic = in.automatic;
      if (mode || !automatic) target = in.initial;
      if (mode || !automatic || dt < 50 || dt > 650 || elapsed < 35 || elapsed > 850 ||
          fixed > 1000000 || lost > 2000 || tx_delta > 160000000 || rx_delta > 160000000) {
        base = smooth = previous_delay = in.rtt;
        clean = stress = stable = count = strikes = failed_probe = deep_limit = 0;
        burst_until = congestion_until = 0;
        if (mode) {
          warn_until = repair_until = 0;
          changed = now - 1000;
          probe_after = now + 1000;
        }
        warm_until = now + 2000;
        enabled.store(automatic, std::memory_order_relaxed);
        pressure.store(false, std::memory_order_relaxed);
        fec.store(-1, std::memory_order_relaxed);
        return true;
      }
      if (in.rtt) {
        if (!base) base = smooth = previous_delay = in.rtt;
        smooth = smooth * .65 + in.rtt * .35;
        base = std::min(base, smooth);
      }
      const auto extra = smooth - base;
      const auto slope = smooth - previous_delay;
      previous_delay = smooth;
      const bool damaged = lost || loss >= 2;
      const bool repaired = fixed >= 2 && uint64_t(fixed) * packet_bytes * 50 >= rx_delta;
      if (damaged || repaired) repair_until = now + 2200;
      if (damaged || repaired || (extra > 18 && slope > 2)) warn_until = now + 1300;

      window[2] = window[1]; window[1] = window[0]; window[0] = {tx_delta,rx_delta,dt};
      count = std::min(count + 1, 3u);
      uint64_t sent_bytes = 0, received_bytes = 0, span = 0;
      bool sustained = count == 3;
      // At a small fraction of the original bitrate, a normal additive
      // probe can exceed the entire remaining headroom. Check for a smaller
      // deficit only when testing a previously measured deep bottleneck.
      const bool probing = deep_limit && target > deep_limit;
      const unsigned threshold = probing ? 96 : 80;
      for (unsigned i = 0; i < count; ++i) {
        sent_bytes += window[i].tx;
        received_bytes += window[i].rx;
        span += window[i].ms;
        sustained = sustained && window[i].tx >= 3u * packet_bytes &&
          uint64_t(window[i].rx) * 100 < uint64_t(window[i].tx) * threshold;
      }
      const double delivered = double(received_bytes) / std::max(1.0,double(sent_bytes));
      const bool active = sent_bytes >= uint64_t(packet_bytes) * 8 && span >= 150;
      const bool rising = extra >= 12 && slope >= 2;
      // Periodic radio gaps lose bursts at any bitrate. Require persistent
      // under-delivery or increasing delay before cutting on consecutive gaps.
      const bool bottleneck = active && ((delivered < .91 && (rising || extra >= 32 || sustained)) ||
                                        (probing && sustained));
      const bool severe = active && delivered < .72 && (extra >= 12 || sustained);
      if (bottleneck || severe) warn_until = now + 1500;
      pressure.store(now < warn_until, std::memory_order_relaxed);
      // A new route can have a higher, steady RTT without a delivery deficit.
      if (!damaged && !repaired && !bottleneck && delivered >= .94 && slope >= -2 && slope <= 2) {
        if (++stable >= 12 && extra > 12) base = smooth;
      } else stable = 0;
      if (bottleneck || severe) congestion_until = now + 900;
      const bool busy = now < congestion_until;
      fec.store(protection(maximum_fec,busy,now < repair_until,now < warm_until), std::memory_order_relaxed);
      if (!active || !received_bytes) {
        // No delivery evidence during a blackout or a quiet desktop.
        stress = clean = 0;
        return true;
      }
      const bool bad = bottleneck || severe || lost >= 2 || loss >= 8;
      stress = bad ? std::min(8u, stress + 1) : 0;
      clean = !bad && !repaired && !damaged && extra < 16 && now >= warn_until ?
        std::min(80u,clean + 1) : 0;
      if (now - changed < 500) return true;
      if ((stress >= 2 && bottleneck) || stress >= 3 || severe || loss >= 8 || lost >= 5) {
        if (!bottleneck && !severe) {
          // One conservative reduction per loss episode. A late three-second
          // loss report can describe the same gap as the fast frame counters.
          const bool repeat = now < burst_until;
          burst_until = now + 3400;
          if (repeat) return true;
        }
        // Do not cut based on a single fall in content complexity or RTT spike.
        // The startup minimum is not a bandwidth estimate. Allow a deeper
        // cut only with delivery evidence, preserving room for wire overhead.
        const double factor = bottleneck || severe ? std::clamp(delivered * (delivered < .20 ? .80 : .90), .01, .89) :
                              loss >= 8 || lost >= 5 ? .72 : .86;
        const unsigned floor = bottleneck || severe ? 10u : std::min(target,100u);
        unsigned next = std::max(floor,unsigned(target * factor));
        if (next < target) {
          if (bottleneck || severe) {
            const auto estimate = unsigned(target * delivered + .5);
            deep_limit = estimate <= 100 ? std::max(10u, estimate) : 0;
          }
          strikes = failed_probe && target <= failed_probe * 115 / 100 && target >= failed_probe * 80 / 100 ?
            std::min(3u,strikes+1) : 0;
          failed_probe = target;
          target = next;
          probe_after = now + 1250 + 1000 * strikes;
          changed = now;
          count = clean = stress = 0;
        }
      } else if (target < 1000 && now >= probe_after && clean >= 6 && now-changed >= 800) {
        const bool near_limit = failed_probe && target >= failed_probe * 80 / 100 && target <= failed_probe * 110 / 100;
        if (probing) deep_limit = 0; // The small probe survived a clean interval.
        if (deep_limit) {
          const unsigned step = target + std::max(1u, deep_limit / 8);
          // The probe has to clear the delivery noise threshold. A
          // one-unit overshoot could appear clean despite a saturated link.
          target = step <= deep_limit ? step : deep_limit + (deep_limit + 8) / 16;
        } else {
          target = std::min(1000u, target + std::max(15u, target / (near_limit ? 12 : 5)));
        }
        changed = now;
        count = clean = 0;
      }
      return true;
    }
  };
}
