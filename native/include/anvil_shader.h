#ifndef ANVIL_SHADER_H
#define ANVIL_SHADER_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#ifndef ANVIL_ERR_CAPACITY_EXCEEDED
#define ANVIL_ERR_CAPACITY_EXCEEDED 4
#endif

typedef enum AnvilShaderFaultMode {
    ANVIL_SHADER_FAULT_NONE = 0,
    ANVIL_SHADER_FAULT_SKIP_INCLUDES = 1,
    ANVIL_SHADER_FAULT_DROP_RENDERTARGETS = 2,
    ANVIL_SHADER_FAULT_CULL_ALL_SHADOW_CASTERS = 3,
} AnvilShaderFaultMode;

typedef enum AnvilShaderStageKind {
    ANVIL_SHADER_STAGE_VERTEX = 0,
    ANVIL_SHADER_STAGE_FRAGMENT = 1,
} AnvilShaderStageKind;

#define ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL 1u
#define ANVIL_SHADER_FLAG_DIRECTIVE_RENDERTARGETS 1u
#define ANVIL_SHADER_FLAG_DIRECTIVE_DRAWBUFFERS 2u
#define ANVIL_SHADER_FLAG_SHADOW_HW_FILTERING 4u
#define ANVIL_SHADER_FLAG_LEGACY_LOWERED 8u

typedef struct AnvilShaderFileEntry {
    uint32_t path_offset;
    uint32_t path_len;
    uint32_t data_offset;
    uint32_t data_len;
} AnvilShaderFileEntry;

typedef struct AnvilShaderPreprocessConfig {
    uint32_t entry_file_index;
    uint32_t stage_kind;
    uint32_t max_include_depth;
    uint32_t target_glsl_version;
    uint32_t flags;
    uint32_t fault_mode;
} AnvilShaderPreprocessConfig;

typedef struct AnvilShaderDirectives {
    uint32_t drawbuffers_count;
    uint8_t render_targets[8];
    uint32_t rendertargets_mask;
    uint32_t shadow_map_resolution;
    uint32_t shadow_distance_f32_bits;
    uint32_t sun_path_rotation_f32_bits;
    uint32_t ambient_occlusion_level_f32_bits;
    uint32_t detected_source_version;
    uint32_t directive_flags;
    uint32_t includes_resolved;
    uint32_t reserved;
} AnvilShaderDirectives;

typedef struct AnvilShaderPropertySpan {
    uint32_t key_offset;
    uint32_t key_len;
    uint32_t val_offset;
    uint32_t val_len;
} AnvilShaderPropertySpan;

typedef struct AnvilShadowCascadeParams {
    double cam_x;
    double cam_y;
    double cam_z;
    double max_shadow_dist_sq;
    uint32_t planes_f32_bits[48];
    uint32_t plane_count;
    uint32_t fault_mode;
} AnvilShadowCascadeParams;

typedef struct AnvilShaderStats {
    uint64_t shaders_preprocessed;
    uint64_t bytes_scanned;
    uint64_t includes_expanded;
    uint64_t shadow_candidates_tested;
    uint64_t shadow_casters_emitted;
} AnvilShaderStats;

int32_t anvil_shader_parse_properties(
    const uint8_t* utf8_ptr,
    uint32_t utf8_len,
    uint8_t* norm_buf_ptr,
    uint32_t norm_buf_cap,
    uint32_t* out_norm_len,
    AnvilShaderPropertySpan* out_spans,
    uint32_t spans_cap,
    uint32_t* out_spans_count
);

int32_t anvil_shader_preprocess_glsl(
    const uint8_t* blob_utf8_ptr,
    uint32_t blob_utf8_len,
    const AnvilShaderFileEntry* files,
    uint32_t file_count,
    const AnvilShaderPreprocessConfig* cfg,
    uint8_t* out_glsl_utf8,
    uint32_t out_glsl_cap,
    uint32_t* out_glsl_len,
    AnvilShaderDirectives* out_directives,
    AnvilShaderStats* out_stats
);

int32_t anvil_cull_shadow_cascade(
    const AnvilShadowCascadeParams* params,
    const double* min_x,
    const double* min_y,
    const double* min_z,
    const double* max_x,
    const double* max_y,
    const double* max_z,
    uint32_t count,
    uint8_t* out_caster_flags,
    AnvilShaderStats* out_stats
);

#ifdef __cplusplus
}
#endif

#endif
