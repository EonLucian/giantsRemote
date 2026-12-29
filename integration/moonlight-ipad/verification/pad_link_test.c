#include "../JavaRemotePadLink.h"
#include <stdio.h>
#include <assert.h>

int main(void) {
    const char *current = "20261226080000", *next = "20261226080001";
    const char *hash = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    assert(GRPadNewer(current,next,hash,GR_PAD_MAX_IPA));
    assert(!GRPadNewer(current,current,hash,1));
    assert(!GRPadNewer(next,current,hash,1));
    assert(!GRPadNewer(current,next,hash,GR_PAD_MAX_IPA+1));
    assert(!GRPadNewer(current,next,hash,0));
    assert(!GRPadNewer(current,next,"bad",123));
    assert(!GRPadNewer(current,"2026122608000x",hash,123));
    assert(!GRPadNewer(NULL,next,hash,123));
    assert(GRPadAddress(0x64400001) && GRPadAddress(0x647ffffe));
    assert(GRPadAddress(0x0a000001) && GRPadAddress(0xc0a80101) && GRPadAddress(0xac1f0001));
    assert(!GRPadAddress(0x64800001) && !GRPadAddress(0x7f000001) && !GRPadAddress(0x08080808));
    assert(!GRPadAddress(0xac200001) && !GRPadAddress(0xa9fe0001));
    assert(GRPadInput(0,0.99,0.5));
    assert(!GRPadInput(NAN,0,0) && !GRPadInput(0,1,0) && !GRPadInput(0,0,1.5));
    puts("PASS iPad release limits, private routes, rollback and remote input bounds");
}
