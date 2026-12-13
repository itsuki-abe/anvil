#ifndef ANVIL_VERIFY_ASSET_ABI_H
#define ANVIL_VERIFY_ASSET_ABI_H

static inline void verify_asset_abi(void) {
    assert(sizeof(AnvilJsonParseConfig) == 16);
    assert(offsetof(AnvilJsonParseConfig, max_depth) == 0);
    assert(offsetof(AnvilJsonParseConfig, fault_mode) == 4);
    assert(offsetof(AnvilJsonParseConfig, flags) == 8);

    assert(sizeof(AnvilAssetStats) == 32);
    assert(offsetof(AnvilAssetStats, documents_parsed) == 0);
    assert(offsetof(AnvilAssetStats, bytes_scanned) == 8);
    assert(offsetof(AnvilAssetStats, tokens_emitted) == 16);
    assert(offsetof(AnvilAssetStats, strings_unescaped) == 24);

    assert(ANVIL_ASSET_FAULT_NONE == 0);
    assert(ANVIL_ASSET_FAULT_DROP_LAST_OBJECT_FIELD == 1);
    assert(ANVIL_ASSET_FAULT_SKIP_STRING_UNESCAPE == 2);

    const char sample[] = "{\"k\":\"v\\n\",\"n\":42}";
    AnvilJsonParseConfig cfg = { 255u, ANVIL_ASSET_FAULT_NONE, 0u };
    uint64_t tape[16];
    uint8_t str_buf[32];
    uint32_t tape_len = 0;
    uint32_t str_len = 0;
    AnvilAssetStats stats = { 0, 0, 0, 0 };
    int32_t rc = anvil_asset_parse_json_utf8(
        (const uint8_t*)sample,
        (uint32_t)(sizeof(sample) - 1u),
        &cfg,
        tape,
        16u,
        &tape_len,
        str_buf,
        32u,
        &str_len,
        &stats
    );
    assert(rc == ANVIL_OK);
    assert(tape_len == 6u);
    assert(str_len == 2u);
    assert(stats.documents_parsed == 1u);
}

#endif
