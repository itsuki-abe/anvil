#ifndef ANVIL_VERIFY_SHADER_ABI_H
#define ANVIL_VERIFY_SHADER_ABI_H

#include <assert.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>

_Static_assert(sizeof(AnvilShaderFileEntry) == 16, "AnvilShaderFileEntry size");
_Static_assert(offsetof(AnvilShaderFileEntry, path_offset) == 0, "AnvilShaderFileEntry.path_offset");
_Static_assert(offsetof(AnvilShaderFileEntry, path_len) == 4, "AnvilShaderFileEntry.path_len");
_Static_assert(offsetof(AnvilShaderFileEntry, data_offset) == 8, "AnvilShaderFileEntry.data_offset");
_Static_assert(offsetof(AnvilShaderFileEntry, data_len) == 12, "AnvilShaderFileEntry.data_len");

_Static_assert(sizeof(AnvilShaderPreprocessConfig) == 24, "AnvilShaderPreprocessConfig size");
_Static_assert(offsetof(AnvilShaderPreprocessConfig, entry_file_index) == 0, "AnvilShaderPreprocessConfig.entry_file_index");
_Static_assert(offsetof(AnvilShaderPreprocessConfig, stage_kind) == 4, "AnvilShaderPreprocessConfig.stage_kind");
_Static_assert(offsetof(AnvilShaderPreprocessConfig, max_include_depth) == 8, "AnvilShaderPreprocessConfig.max_include_depth");
_Static_assert(offsetof(AnvilShaderPreprocessConfig, target_glsl_version) == 12, "AnvilShaderPreprocessConfig.target_glsl_version");
_Static_assert(offsetof(AnvilShaderPreprocessConfig, flags) == 16, "AnvilShaderPreprocessConfig.flags");
_Static_assert(offsetof(AnvilShaderPreprocessConfig, fault_mode) == 20, "AnvilShaderPreprocessConfig.fault_mode");

_Static_assert(sizeof(AnvilShaderDirectives) == 48, "AnvilShaderDirectives size");
_Static_assert(offsetof(AnvilShaderDirectives, drawbuffers_count) == 0, "AnvilShaderDirectives.drawbuffers_count");
_Static_assert(offsetof(AnvilShaderDirectives, render_targets) == 4, "AnvilShaderDirectives.render_targets");
_Static_assert(offsetof(AnvilShaderDirectives, rendertargets_mask) == 12, "AnvilShaderDirectives.rendertargets_mask");
_Static_assert(offsetof(AnvilShaderDirectives, shadow_map_resolution) == 16, "AnvilShaderDirectives.shadow_map_resolution");
_Static_assert(offsetof(AnvilShaderDirectives, shadow_distance_f32_bits) == 20, "AnvilShaderDirectives.shadow_distance_f32_bits");
_Static_assert(offsetof(AnvilShaderDirectives, sun_path_rotation_f32_bits) == 24, "AnvilShaderDirectives.sun_path_rotation_f32_bits");
_Static_assert(offsetof(AnvilShaderDirectives, ambient_occlusion_level_f32_bits) == 28, "AnvilShaderDirectives.ambient_occlusion_level_f32_bits");
_Static_assert(offsetof(AnvilShaderDirectives, detected_source_version) == 32, "AnvilShaderDirectives.detected_source_version");
_Static_assert(offsetof(AnvilShaderDirectives, directive_flags) == 36, "AnvilShaderDirectives.directive_flags");
_Static_assert(offsetof(AnvilShaderDirectives, includes_resolved) == 40, "AnvilShaderDirectives.includes_resolved");
_Static_assert(offsetof(AnvilShaderDirectives, reserved) == 44, "AnvilShaderDirectives.reserved");

_Static_assert(sizeof(AnvilShaderPropertySpan) == 16, "AnvilShaderPropertySpan size");
_Static_assert(offsetof(AnvilShaderPropertySpan, key_offset) == 0, "AnvilShaderPropertySpan.key_offset");
_Static_assert(offsetof(AnvilShaderPropertySpan, key_len) == 4, "AnvilShaderPropertySpan.key_len");
_Static_assert(offsetof(AnvilShaderPropertySpan, val_offset) == 8, "AnvilShaderPropertySpan.val_offset");
_Static_assert(offsetof(AnvilShaderPropertySpan, val_len) == 12, "AnvilShaderPropertySpan.val_len");

_Static_assert(sizeof(AnvilShadowCascadeParams) == 232, "AnvilShadowCascadeParams size");
_Static_assert(offsetof(AnvilShadowCascadeParams, cam_x) == 0, "AnvilShadowCascadeParams.cam_x");
_Static_assert(offsetof(AnvilShadowCascadeParams, cam_y) == 8, "AnvilShadowCascadeParams.cam_y");
_Static_assert(offsetof(AnvilShadowCascadeParams, cam_z) == 16, "AnvilShadowCascadeParams.cam_z");
_Static_assert(offsetof(AnvilShadowCascadeParams, max_shadow_dist_sq) == 24, "AnvilShadowCascadeParams.max_shadow_dist_sq");
_Static_assert(offsetof(AnvilShadowCascadeParams, planes_f32_bits) == 32, "AnvilShadowCascadeParams.planes_f32_bits");
_Static_assert(offsetof(AnvilShadowCascadeParams, plane_count) == 224, "AnvilShadowCascadeParams.plane_count");
_Static_assert(offsetof(AnvilShadowCascadeParams, fault_mode) == 228, "AnvilShadowCascadeParams.fault_mode");

_Static_assert(sizeof(AnvilShaderStats) == 40, "AnvilShaderStats size");
_Static_assert(offsetof(AnvilShaderStats, shaders_preprocessed) == 0, "AnvilShaderStats.shaders_preprocessed");
_Static_assert(offsetof(AnvilShaderStats, bytes_scanned) == 8, "AnvilShaderStats.bytes_scanned");
_Static_assert(offsetof(AnvilShaderStats, includes_expanded) == 16, "AnvilShaderStats.includes_expanded");
_Static_assert(offsetof(AnvilShaderStats, shadow_candidates_tested) == 24, "AnvilShaderStats.shadow_candidates_tested");
_Static_assert(offsetof(AnvilShaderStats, shadow_casters_emitted) == 32, "AnvilShaderStats.shadow_casters_emitted");

static inline void verify_shader_abi(void) {
    assert(ANVIL_ERR_CAPACITY_EXCEEDED == ANVIL_ERR_BUFFER_TOO_SMALL);
    assert(ANVIL_SHADER_FAULT_NONE == 0);
    assert(ANVIL_SHADER_FAULT_SKIP_INCLUDES == 1);
    assert(ANVIL_SHADER_FAULT_DROP_RENDERTARGETS == 2);
    assert(ANVIL_SHADER_FAULT_CULL_ALL_SHADOW_CASTERS == 3);
    assert(ANVIL_SHADER_STAGE_VERTEX == 0);
    assert(ANVIL_SHADER_STAGE_FRAGMENT == 1);
    assert(ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL == 1u);
    assert(ANVIL_SHADER_FLAG_DIRECTIVE_RENDERTARGETS == 1u);
    assert(ANVIL_SHADER_FLAG_DIRECTIVE_DRAWBUFFERS == 2u);
    assert(ANVIL_SHADER_FLAG_SHADOW_HW_FILTERING == 4u);
    assert(ANVIL_SHADER_FLAG_LEGACY_LOWERED == 8u);
    assert(anvil_shader_parse_properties(NULL, 1, NULL, 0, NULL, NULL, 0, NULL) == ANVIL_ERR_INVALID_ARG);
    assert(anvil_shader_preprocess_glsl(NULL, 0, NULL, 0, NULL, NULL, 0, NULL, NULL, NULL) == ANVIL_ERR_INVALID_ARG);
    assert(anvil_cull_shadow_cascade(NULL, NULL, NULL, NULL, NULL, NULL, NULL, 1, NULL, NULL) == ANVIL_ERR_INVALID_ARG);

    const char* props = "shadowMapResolution=2048\n";
    uint8_t norm_buf[64];
    uint32_t norm_len = 0;
    AnvilShaderPropertySpan span;
    uint32_t spans_count = 0;
    assert(anvil_shader_parse_properties((const uint8_t*)props, (uint32_t)strlen(props), norm_buf, 64, &norm_len, &span, 1, &spans_count) == ANVIL_OK);
    assert(spans_count == 1u);
}

#endif
