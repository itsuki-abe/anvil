#ifndef ANVIL_VERIFY_NETWORK_ABI_H
#define ANVIL_VERIFY_NETWORK_ABI_H

#include <assert.h>
#include <stddef.h>
#include "../../native/include/anvil.h"

static inline void verify_network_abi(void) {
    assert(ANVIL_NET_MAX_VARINT21_BYTES == 3u);
    assert(ANVIL_NET_MAX_VARINT21_VALUE == 2097151u);
    assert(ANVIL_NET_MAX_COMPRESSED_LEN == 2097152u);
    assert(ANVIL_NET_MAX_UNCOMPRESSED_LEN == 8388608u);

    assert(ANVIL_NET_FAULT_NONE == 0);
    assert(ANVIL_NET_FAULT_CORRUPT_ADLER32 == 1);
    assert(ANVIL_NET_FAULT_TRUNCATE_VARINT == 2);

    assert(ANVIL_NET_FRAME_INCOMPLETE == 10);
    assert(ANVIL_NET_ERR_VARINT_TOO_WIDE == 11);
    assert(ANVIL_NET_ERR_ZERO_FRAME == 12);
    assert(ANVIL_NET_ERR_CORRUPT_STREAM == 13);

    assert(sizeof(AnvilNetworkStats) == 40);
    assert(offsetof(AnvilNetworkStats, frames_decoded) == 0);
    assert(offsetof(AnvilNetworkStats, frames_prepended) == 8);
    assert(offsetof(AnvilNetworkStats, packets_compressed) == 16);
    assert(offsetof(AnvilNetworkStats, packets_decompressed) == 24);
    assert(offsetof(AnvilNetworkStats, payload_bytes_processed) == 32);
}

#endif
