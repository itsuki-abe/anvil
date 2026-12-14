#ifndef ANVIL_SHADER_V4_H
#define ANVIL_SHADER_V4_H

#include <stdint.h>
#include "anvil_shader.h"

#ifdef __cplusplus
extern "C" {
#endif

#define ANVIL_SHADER_V4_FLAG_FULLSCREEN_PASS 256u
#define ANVIL_SHADER_V4_FLAG_LOWER_SHADOW_SAMPLER 512u
#define ANVIL_SHADER_V4_FLAG_PULLED_TERRAIN_PASS 1024u
#define ANVIL_IRIS_BUILTINS_STD140_BYTES 480u

typedef enum AnvilGlslTypeId {
    ANVIL_GLSL_TYPE_UNKNOWN = 0,
    ANVIL_GLSL_TYPE_FLOAT = 1,
    ANVIL_GLSL_TYPE_VEC2 = 2,
    ANVIL_GLSL_TYPE_VEC3 = 3,
    ANVIL_GLSL_TYPE_VEC4 = 4,
    ANVIL_GLSL_TYPE_INT = 5,
    ANVIL_GLSL_TYPE_IVEC2 = 6,
    ANVIL_GLSL_TYPE_IVEC3 = 7,
    ANVIL_GLSL_TYPE_IVEC4 = 8,
    ANVIL_GLSL_TYPE_UINT = 9,
    ANVIL_GLSL_TYPE_UVEC2 = 10,
    ANVIL_GLSL_TYPE_UVEC3 = 11,
    ANVIL_GLSL_TYPE_UVEC4 = 12,
    ANVIL_GLSL_TYPE_BOOL = 13,
    ANVIL_GLSL_TYPE_BVEC2 = 14,
    ANVIL_GLSL_TYPE_BVEC3 = 15,
    ANVIL_GLSL_TYPE_BVEC4 = 16,
    ANVIL_GLSL_TYPE_MAT2 = 17,
    ANVIL_GLSL_TYPE_MAT3 = 18,
    ANVIL_GLSL_TYPE_MAT4 = 19,
} AnvilGlslTypeId;

#define ANVIL_SHADER_UNSUPPORTED_GEOMETRY 1u
#define ANVIL_SHADER_UNSUPPORTED_TESSELLATION 2u
#define ANVIL_SHADER_UNSUPPORTED_COMPUTE 4u
#define ANVIL_SHADER_UNSUPPORTED_EXT 8u

typedef struct AnvilShaderUniformVar {
    uint32_t name_offset;
    uint32_t name_len;
    uint32_t glsl_type_id;
    uint32_t std140_offset;
    uint32_t std140_size;
    uint32_t array_count;
} AnvilShaderUniformVar;

typedef struct AnvilShaderProgramLayoutV4 {
    uint32_t pack_ubo_total_bytes;
    uint32_t uniform_var_count;
    uint32_t sampled_colortex_mask;
    uint32_t sampled_depthtex_mask;
    uint32_t sampled_shadowtex_mask;
    uint32_t unsupported_feature_flags;
} AnvilShaderProgramLayoutV4;

int32_t anvil_shader_preprocess_glsl_v4(
    const uint8_t* blob_utf8_ptr,
    uint32_t blob_utf8_len,
    const AnvilShaderFileEntry* files,
    uint32_t file_count,
    const AnvilShaderPreprocessConfig* cfg,
    uint8_t* out_glsl_utf8,
    uint32_t out_glsl_cap,
    uint32_t* out_glsl_len,
    AnvilShaderDirectives* out_directives,
    AnvilShaderProgramLayoutV4* out_layout,
    AnvilShaderUniformVar* out_uniforms,
    uint32_t out_uniforms_cap,
    uint8_t* out_uniform_names_utf8,
    uint32_t out_uniform_names_cap,
    AnvilShaderStats* out_stats
);

#ifdef __cplusplus
}
#endif

#endif
