#ifndef ANVIL_VERIFY_SHADER_V4_ABI_H
#define ANVIL_VERIFY_SHADER_V4_ABI_H

#include <assert.h>
#include <stddef.h>
#include <stdint.h>

_Static_assert(ANVIL_GLSL_TYPE_UNKNOWN == 0, "ANVIL_GLSL_TYPE_UNKNOWN");
_Static_assert(ANVIL_GLSL_TYPE_FLOAT == 1, "ANVIL_GLSL_TYPE_FLOAT");
_Static_assert(ANVIL_GLSL_TYPE_MAT4 == 19, "ANVIL_GLSL_TYPE_MAT4");
_Static_assert(ANVIL_SHADER_UNSUPPORTED_GEOMETRY == 1u, "ANVIL_SHADER_UNSUPPORTED_GEOMETRY");
_Static_assert(ANVIL_SHADER_UNSUPPORTED_TESSELLATION == 2u, "ANVIL_SHADER_UNSUPPORTED_TESSELLATION");
_Static_assert(ANVIL_SHADER_UNSUPPORTED_COMPUTE == 4u, "ANVIL_SHADER_UNSUPPORTED_COMPUTE");
_Static_assert(ANVIL_SHADER_UNSUPPORTED_EXT == 8u, "ANVIL_SHADER_UNSUPPORTED_EXT");

_Static_assert(sizeof(AnvilShaderUniformVar) == 24, "AnvilShaderUniformVar size");
_Static_assert(_Alignof(AnvilShaderUniformVar) == 4, "AnvilShaderUniformVar align");
_Static_assert(offsetof(AnvilShaderUniformVar, name_offset) == 0, "AnvilShaderUniformVar.name_offset");
_Static_assert(offsetof(AnvilShaderUniformVar, name_len) == 4, "AnvilShaderUniformVar.name_len");
_Static_assert(offsetof(AnvilShaderUniformVar, glsl_type_id) == 8, "AnvilShaderUniformVar.glsl_type_id");
_Static_assert(offsetof(AnvilShaderUniformVar, std140_offset) == 12, "AnvilShaderUniformVar.std140_offset");
_Static_assert(offsetof(AnvilShaderUniformVar, std140_size) == 16, "AnvilShaderUniformVar.std140_size");
_Static_assert(offsetof(AnvilShaderUniformVar, array_count) == 20, "AnvilShaderUniformVar.array_count");

_Static_assert(sizeof(AnvilShaderProgramLayoutV4) == 24, "AnvilShaderProgramLayoutV4 size");
_Static_assert(_Alignof(AnvilShaderProgramLayoutV4) == 4, "AnvilShaderProgramLayoutV4 align");
_Static_assert(offsetof(AnvilShaderProgramLayoutV4, pack_ubo_total_bytes) == 0, "AnvilShaderProgramLayoutV4.pack_ubo_total_bytes");
_Static_assert(offsetof(AnvilShaderProgramLayoutV4, uniform_var_count) == 4, "AnvilShaderProgramLayoutV4.uniform_var_count");
_Static_assert(offsetof(AnvilShaderProgramLayoutV4, sampled_colortex_mask) == 8, "AnvilShaderProgramLayoutV4.sampled_colortex_mask");
_Static_assert(offsetof(AnvilShaderProgramLayoutV4, sampled_depthtex_mask) == 12, "AnvilShaderProgramLayoutV4.sampled_depthtex_mask");
_Static_assert(offsetof(AnvilShaderProgramLayoutV4, sampled_shadowtex_mask) == 16, "AnvilShaderProgramLayoutV4.sampled_shadowtex_mask");
_Static_assert(offsetof(AnvilShaderProgramLayoutV4, unsupported_feature_flags) == 20, "AnvilShaderProgramLayoutV4.unsupported_feature_flags");

static inline void verify_shader_v4_abi(void) {
    assert(ANVIL_SHADER_V4_FLAG_FULLSCREEN_PASS == 256u);
    assert(ANVIL_SHADER_V4_FLAG_LOWER_SHADOW_SAMPLER == 512u);
    assert(ANVIL_SHADER_V4_FLAG_PULLED_TERRAIN_PASS == 1024u);
    assert(ANVIL_IRIS_BUILTINS_STD140_BYTES == 480u);
    assert(ANVIL_GLSL_TYPE_FLOAT == 1);
    assert(ANVIL_GLSL_TYPE_MAT4 == 19);
    assert(ANVIL_SHADER_UNSUPPORTED_GEOMETRY == 1u);
    assert(ANVIL_SHADER_UNSUPPORTED_EXT == 8u);
    assert(anvil_shader_preprocess_glsl_v4(NULL, 0u, NULL, 0u, NULL, NULL, 0u, NULL, NULL, NULL, NULL, 0u, NULL, 0u, NULL) == ANVIL_ERR_INVALID_ARG);
}

#endif
