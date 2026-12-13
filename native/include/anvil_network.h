#ifndef ANVIL_NETWORK_H
#define ANVIL_NETWORK_H

#include <stdint.h>

#define ANVIL_NET_MAX_VARINT21_BYTES 3u
#define ANVIL_NET_MAX_VARINT21_VALUE 2097151u
#define ANVIL_NET_MAX_COMPRESSED_LEN 2097152u
#define ANVIL_NET_MAX_UNCOMPRESSED_LEN 8388608u

typedef struct AnvilNetDeflater AnvilNetDeflater;

typedef enum AnvilNetworkFaultMode {
    ANVIL_NET_FAULT_NONE = 0,
    ANVIL_NET_FAULT_CORRUPT_ADLER32 = 1,
    ANVIL_NET_FAULT_TRUNCATE_VARINT = 2,
} AnvilNetworkFaultMode;

typedef enum AnvilNetworkStatus {
    ANVIL_NET_FRAME_INCOMPLETE = 10,
    ANVIL_NET_ERR_VARINT_TOO_WIDE = 11,
    ANVIL_NET_ERR_ZERO_FRAME = 12,
    ANVIL_NET_ERR_CORRUPT_STREAM = 13,
} AnvilNetworkStatus;

typedef struct AnvilNetworkStats {
    uint64_t frames_decoded;
    uint64_t frames_prepended;
    uint64_t packets_compressed;
    uint64_t packets_decompressed;
    uint64_t payload_bytes_processed;
} AnvilNetworkStats;

int32_t anvil_net_deflater_create(
    AnvilEngine* engine,
    uint32_t fault_mode,
    AnvilNetDeflater** out_deflater
);

void anvil_net_deflater_destroy(AnvilNetDeflater* deflater);

int32_t anvil_net_deflater_set_fault_mode(
    AnvilNetDeflater* deflater,
    uint32_t fault_mode
);

int32_t anvil_net_zlib_compress(
    AnvilNetDeflater* deflater,
    const uint8_t* src,
    uint32_t src_len,
    uint8_t* dst,
    uint32_t dst_cap,
    uint32_t* out_written,
    AnvilNetworkStats* out_stats
);

int32_t anvil_net_zlib_decompress(
    const uint8_t* src,
    uint32_t src_len,
    uint8_t* dst,
    uint32_t expected_uncompressed_len,
    uint32_t fault_mode,
    AnvilNetworkStats* out_stats
);

int32_t anvil_net_varint21_try_frame(
    const uint8_t* src,
    uint32_t readable_len,
    uint32_t fault_mode,
    uint32_t* out_header_bytes,
    uint32_t* out_payload_len,
    AnvilNetworkStats* out_stats
);

int32_t anvil_net_varint21_write(
    uint32_t value,
    uint8_t* dst,
    uint32_t dst_cap,
    uint32_t* out_written,
    AnvilNetworkStats* out_stats
);

#endif
