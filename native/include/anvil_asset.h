#ifndef ANVIL_ASSET_H
#define ANVIL_ASSET_H

#include <stdint.h>

typedef enum AnvilAssetFaultMode {
    ANVIL_ASSET_FAULT_NONE = 0,
    ANVIL_ASSET_FAULT_DROP_LAST_OBJECT_FIELD = 1,
    ANVIL_ASSET_FAULT_SKIP_STRING_UNESCAPE = 2,
} AnvilAssetFaultMode;

typedef enum AnvilJsonTapeTag {
    ANVIL_JSON_TAG_OBJECT_START = 0,
    ANVIL_JSON_TAG_OBJECT_END = 1,
    ANVIL_JSON_TAG_ARRAY_START = 2,
    ANVIL_JSON_TAG_ARRAY_END = 3,
    ANVIL_JSON_TAG_KEY_RAW = 4,
    ANVIL_JSON_TAG_KEY_UNESCAPED = 5,
    ANVIL_JSON_TAG_STR_RAW = 6,
    ANVIL_JSON_TAG_STR_UNESCAPED = 7,
    ANVIL_JSON_TAG_NUMBER = 8,
    ANVIL_JSON_TAG_BOOL_TRUE = 9,
    ANVIL_JSON_TAG_BOOL_FALSE = 10,
    ANVIL_JSON_TAG_NULL_VAL = 11,
} AnvilJsonTapeTag;

#define ANVIL_JSON_FLAG_ASCII 1u

typedef struct AnvilJsonParseConfig {
    uint32_t max_depth;
    uint32_t fault_mode;
    uint64_t flags;
} AnvilJsonParseConfig;

typedef struct AnvilAssetStats {
    uint64_t documents_parsed;
    uint64_t bytes_scanned;
    uint64_t tokens_emitted;
    uint64_t strings_unescaped;
} AnvilAssetStats;

int32_t anvil_asset_parse_json_utf8(
    const uint8_t* utf8_ptr,
    uint32_t utf8_len,
    const AnvilJsonParseConfig* cfg,
    uint64_t* out_tape,
    uint32_t tape_cap,
    uint32_t* out_tape_len,
    uint8_t* out_str_buf,
    uint32_t str_cap,
    uint32_t* out_str_len,
    AnvilAssetStats* out_stats
);

#endif
