package dev.itsuki.anvil.client.shader;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemoryLayout.PathElement;
import java.lang.foreign.StructLayout;
import java.lang.foreign.ValueLayout;

public final class ShaderLayouts {
    public static final int ANVIL_SHADER_FAULT_NONE = 0;
    public static final int ANVIL_SHADER_FAULT_SKIP_INCLUDES = 1;
    public static final int ANVIL_SHADER_FAULT_DROP_RENDERTARGETS = 2;
    public static final int ANVIL_SHADER_FAULT_CULL_ALL_SHADOW_CASTERS = 3;

    public static final int ANVIL_SHADER_STAGE_VERTEX = 0;
    public static final int ANVIL_SHADER_STAGE_FRAGMENT = 1;

    public static final int ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL = 1;
    public static final int ANVIL_SHADER_FLAG_DIRECTIVE_RENDERTARGETS = 1;
    public static final int ANVIL_SHADER_FLAG_DIRECTIVE_DRAWBUFFERS = 2;
    public static final int ANVIL_SHADER_FLAG_SHADOW_HW_FILTERING = 4;
    public static final int ANVIL_SHADER_FLAG_LEGACY_LOWERED = 8;

    public static final int ANVIL_SHADER_V4_FLAG_FULLSCREEN_PASS = 256;
    public static final int ANVIL_SHADER_V4_FLAG_LOWER_SHADOW_SAMPLER = 512;
    public static final int ANVIL_SHADER_V4_FLAG_PULLED_TERRAIN_PASS = 1024;
    public static final int ANVIL_IRIS_BUILTINS_STD140_BYTES = 480;

    public static final int ANVIL_GLSL_TYPE_FLOAT = 1;
    public static final int ANVIL_GLSL_TYPE_VEC2 = 2;
    public static final int ANVIL_GLSL_TYPE_VEC3 = 3;
    public static final int ANVIL_GLSL_TYPE_VEC4 = 4;
    public static final int ANVIL_GLSL_TYPE_INT = 5;
    public static final int ANVIL_GLSL_TYPE_IVEC2 = 6;
    public static final int ANVIL_GLSL_TYPE_IVEC3 = 7;
    public static final int ANVIL_GLSL_TYPE_IVEC4 = 8;
    public static final int ANVIL_GLSL_TYPE_UINT = 9;
    public static final int ANVIL_GLSL_TYPE_UVEC2 = 10;
    public static final int ANVIL_GLSL_TYPE_UVEC3 = 11;
    public static final int ANVIL_GLSL_TYPE_UVEC4 = 12;
    public static final int ANVIL_GLSL_TYPE_BOOL = 13;
    public static final int ANVIL_GLSL_TYPE_BVEC2 = 14;
    public static final int ANVIL_GLSL_TYPE_BVEC3 = 15;
    public static final int ANVIL_GLSL_TYPE_BVEC4 = 16;
    public static final int ANVIL_GLSL_TYPE_MAT2 = 17;
    public static final int ANVIL_GLSL_TYPE_MAT3 = 18;
    public static final int ANVIL_GLSL_TYPE_MAT4 = 19;

    public static final int ANVIL_SHADER_UNSUPPORTED_GEOMETRY = 1;
    public static final int ANVIL_SHADER_UNSUPPORTED_TESSELLATION = 2;
    public static final int ANVIL_SHADER_UNSUPPORTED_COMPUTE = 4;
    public static final int ANVIL_SHADER_UNSUPPORTED_EXT = 8;

    public static final StructLayout FILE_ENTRY_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_INT.withName("path_offset"),
        ValueLayout.JAVA_INT.withName("path_len"),
        ValueLayout.JAVA_INT.withName("data_offset"),
        ValueLayout.JAVA_INT.withName("data_len")
    );

    public static final StructLayout PREPROCESS_CONFIG_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_INT.withName("entry_file_index"),
        ValueLayout.JAVA_INT.withName("stage_kind"),
        ValueLayout.JAVA_INT.withName("max_include_depth"),
        ValueLayout.JAVA_INT.withName("target_glsl_version"),
        ValueLayout.JAVA_INT.withName("flags"),
        ValueLayout.JAVA_INT.withName("fault_mode")
    );

    public static final StructLayout DIRECTIVES_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_INT.withName("drawbuffers_count"),
        MemoryLayout.sequenceLayout(8, ValueLayout.JAVA_BYTE).withName("render_targets"),
        ValueLayout.JAVA_INT.withName("rendertargets_mask"),
        ValueLayout.JAVA_INT.withName("shadow_map_resolution"),
        ValueLayout.JAVA_INT.withName("shadow_distance_f32_bits"),
        ValueLayout.JAVA_INT.withName("sun_path_rotation_f32_bits"),
        ValueLayout.JAVA_INT.withName("ambient_occlusion_level_f32_bits"),
        ValueLayout.JAVA_INT.withName("detected_source_version"),
        ValueLayout.JAVA_INT.withName("directive_flags"),
        ValueLayout.JAVA_INT.withName("includes_resolved"),
        ValueLayout.JAVA_INT.withName("reserved")
    );

    public static final StructLayout PROPERTY_SPAN_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_INT.withName("key_offset"),
        ValueLayout.JAVA_INT.withName("key_len"),
        ValueLayout.JAVA_INT.withName("val_offset"),
        ValueLayout.JAVA_INT.withName("val_len")
    );

    public static final StructLayout SHADOW_CASCADE_PARAMS_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_DOUBLE.withName("cam_x"),
        ValueLayout.JAVA_DOUBLE.withName("cam_y"),
        ValueLayout.JAVA_DOUBLE.withName("cam_z"),
        ValueLayout.JAVA_DOUBLE.withName("max_shadow_dist_sq"),
        MemoryLayout.sequenceLayout(48, ValueLayout.JAVA_INT).withName("planes_f32_bits"),
        ValueLayout.JAVA_INT.withName("plane_count"),
        ValueLayout.JAVA_INT.withName("fault_mode")
    );

    public static final StructLayout SHADER_STATS_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_LONG.withName("shaders_preprocessed"),
        ValueLayout.JAVA_LONG.withName("bytes_scanned"),
        ValueLayout.JAVA_LONG.withName("includes_expanded"),
        ValueLayout.JAVA_LONG.withName("shadow_candidates_tested"),
        ValueLayout.JAVA_LONG.withName("shadow_casters_emitted")
    );

    public static final StructLayout UNIFORM_VAR_LAYOUT = MemoryLayout.structLayout(
        ValueLayout.JAVA_INT.withName("name_offset"),
        ValueLayout.JAVA_INT.withName("name_len"),
        ValueLayout.JAVA_INT.withName("glsl_type_id"),
        ValueLayout.JAVA_INT.withName("std140_offset"),
        ValueLayout.JAVA_INT.withName("std140_size"),
        ValueLayout.JAVA_INT.withName("array_count")
    );

    public static final StructLayout PROGRAM_LAYOUT_V4 = MemoryLayout.structLayout(
        ValueLayout.JAVA_INT.withName("pack_ubo_total_bytes"),
        ValueLayout.JAVA_INT.withName("uniform_var_count"),
        ValueLayout.JAVA_INT.withName("sampled_colortex_mask"),
        ValueLayout.JAVA_INT.withName("sampled_depthtex_mask"),
        ValueLayout.JAVA_INT.withName("sampled_shadowtex_mask"),
        ValueLayout.JAVA_INT.withName("unsupported_feature_flags")
    );

    public static final FunctionDescriptor FN_SHADER_PARSE_PROPERTIES = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_SHADER_PREPROCESS_GLSL = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_SHADER_PREPROCESS_GLSL_V4 = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS
    );

    public static final FunctionDescriptor FN_CULL_SHADOW_CASCADE = FunctionDescriptor.of(
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_INT,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS
    );

    static {
        verifyLayouts();
    }

    public static void verifyLayouts() {
        requireEq(16L, FILE_ENTRY_LAYOUT.byteSize(), "AnvilShaderFileEntry size");
        requireEq(0L, offset(FILE_ENTRY_LAYOUT, "path_offset"), "AnvilShaderFileEntry.path_offset");
        requireEq(4L, offset(FILE_ENTRY_LAYOUT, "path_len"), "AnvilShaderFileEntry.path_len");
        requireEq(8L, offset(FILE_ENTRY_LAYOUT, "data_offset"), "AnvilShaderFileEntry.data_offset");
        requireEq(12L, offset(FILE_ENTRY_LAYOUT, "data_len"), "AnvilShaderFileEntry.data_len");

        requireEq(24L, PREPROCESS_CONFIG_LAYOUT.byteSize(), "AnvilShaderPreprocessConfig size");
        requireEq(0L, offset(PREPROCESS_CONFIG_LAYOUT, "entry_file_index"), "AnvilShaderPreprocessConfig.entry_file_index");
        requireEq(4L, offset(PREPROCESS_CONFIG_LAYOUT, "stage_kind"), "AnvilShaderPreprocessConfig.stage_kind");
        requireEq(8L, offset(PREPROCESS_CONFIG_LAYOUT, "max_include_depth"), "AnvilShaderPreprocessConfig.max_include_depth");
        requireEq(12L, offset(PREPROCESS_CONFIG_LAYOUT, "target_glsl_version"), "AnvilShaderPreprocessConfig.target_glsl_version");
        requireEq(16L, offset(PREPROCESS_CONFIG_LAYOUT, "flags"), "AnvilShaderPreprocessConfig.flags");
        requireEq(20L, offset(PREPROCESS_CONFIG_LAYOUT, "fault_mode"), "AnvilShaderPreprocessConfig.fault_mode");

        requireEq(48L, DIRECTIVES_LAYOUT.byteSize(), "AnvilShaderDirectives size");
        requireEq(0L, offset(DIRECTIVES_LAYOUT, "drawbuffers_count"), "AnvilShaderDirectives.drawbuffers_count");
        requireEq(4L, offset(DIRECTIVES_LAYOUT, "render_targets"), "AnvilShaderDirectives.render_targets");
        requireEq(12L, offset(DIRECTIVES_LAYOUT, "rendertargets_mask"), "AnvilShaderDirectives.rendertargets_mask");
        requireEq(16L, offset(DIRECTIVES_LAYOUT, "shadow_map_resolution"), "AnvilShaderDirectives.shadow_map_resolution");
        requireEq(20L, offset(DIRECTIVES_LAYOUT, "shadow_distance_f32_bits"), "AnvilShaderDirectives.shadow_distance_f32_bits");
        requireEq(24L, offset(DIRECTIVES_LAYOUT, "sun_path_rotation_f32_bits"), "AnvilShaderDirectives.sun_path_rotation_f32_bits");
        requireEq(28L, offset(DIRECTIVES_LAYOUT, "ambient_occlusion_level_f32_bits"), "AnvilShaderDirectives.ambient_occlusion_level_f32_bits");
        requireEq(32L, offset(DIRECTIVES_LAYOUT, "detected_source_version"), "AnvilShaderDirectives.detected_source_version");
        requireEq(36L, offset(DIRECTIVES_LAYOUT, "directive_flags"), "AnvilShaderDirectives.directive_flags");
        requireEq(40L, offset(DIRECTIVES_LAYOUT, "includes_resolved"), "AnvilShaderDirectives.includes_resolved");
        requireEq(44L, offset(DIRECTIVES_LAYOUT, "reserved"), "AnvilShaderDirectives.reserved");

        requireEq(16L, PROPERTY_SPAN_LAYOUT.byteSize(), "AnvilShaderPropertySpan size");
        requireEq(0L, offset(PROPERTY_SPAN_LAYOUT, "key_offset"), "AnvilShaderPropertySpan.key_offset");
        requireEq(4L, offset(PROPERTY_SPAN_LAYOUT, "key_len"), "AnvilShaderPropertySpan.key_len");
        requireEq(8L, offset(PROPERTY_SPAN_LAYOUT, "val_offset"), "AnvilShaderPropertySpan.val_offset");
        requireEq(12L, offset(PROPERTY_SPAN_LAYOUT, "val_len"), "AnvilShaderPropertySpan.val_len");

        requireEq(232L, SHADOW_CASCADE_PARAMS_LAYOUT.byteSize(), "AnvilShadowCascadeParams size");
        requireEq(0L, offset(SHADOW_CASCADE_PARAMS_LAYOUT, "cam_x"), "AnvilShadowCascadeParams.cam_x");
        requireEq(8L, offset(SHADOW_CASCADE_PARAMS_LAYOUT, "cam_y"), "AnvilShadowCascadeParams.cam_y");
        requireEq(16L, offset(SHADOW_CASCADE_PARAMS_LAYOUT, "cam_z"), "AnvilShadowCascadeParams.cam_z");
        requireEq(24L, offset(SHADOW_CASCADE_PARAMS_LAYOUT, "max_shadow_dist_sq"), "AnvilShadowCascadeParams.max_shadow_dist_sq");
        requireEq(32L, offset(SHADOW_CASCADE_PARAMS_LAYOUT, "planes_f32_bits"), "AnvilShadowCascadeParams.planes_f32_bits");
        requireEq(224L, offset(SHADOW_CASCADE_PARAMS_LAYOUT, "plane_count"), "AnvilShadowCascadeParams.plane_count");
        requireEq(228L, offset(SHADOW_CASCADE_PARAMS_LAYOUT, "fault_mode"), "AnvilShadowCascadeParams.fault_mode");

        requireEq(40L, SHADER_STATS_LAYOUT.byteSize(), "AnvilShaderStats size");
        requireEq(0L, offset(SHADER_STATS_LAYOUT, "shaders_preprocessed"), "AnvilShaderStats.shaders_preprocessed");
        requireEq(8L, offset(SHADER_STATS_LAYOUT, "bytes_scanned"), "AnvilShaderStats.bytes_scanned");
        requireEq(16L, offset(SHADER_STATS_LAYOUT, "includes_expanded"), "AnvilShaderStats.includes_expanded");
        requireEq(24L, offset(SHADER_STATS_LAYOUT, "shadow_candidates_tested"), "AnvilShaderStats.shadow_candidates_tested");
        requireEq(32L, offset(SHADER_STATS_LAYOUT, "shadow_casters_emitted"), "AnvilShaderStats.shadow_casters_emitted");

        requireEq(24L, UNIFORM_VAR_LAYOUT.byteSize(), "AnvilShaderUniformVar size");
        requireEq(4L, UNIFORM_VAR_LAYOUT.byteAlignment(), "AnvilShaderUniformVar align");
        requireEq(0L, offset(UNIFORM_VAR_LAYOUT, "name_offset"), "AnvilShaderUniformVar.name_offset");
        requireEq(4L, offset(UNIFORM_VAR_LAYOUT, "name_len"), "AnvilShaderUniformVar.name_len");
        requireEq(8L, offset(UNIFORM_VAR_LAYOUT, "glsl_type_id"), "AnvilShaderUniformVar.glsl_type_id");
        requireEq(12L, offset(UNIFORM_VAR_LAYOUT, "std140_offset"), "AnvilShaderUniformVar.std140_offset");
        requireEq(16L, offset(UNIFORM_VAR_LAYOUT, "std140_size"), "AnvilShaderUniformVar.std140_size");
        requireEq(20L, offset(UNIFORM_VAR_LAYOUT, "array_count"), "AnvilShaderUniformVar.array_count");

        requireEq(24L, PROGRAM_LAYOUT_V4.byteSize(), "AnvilShaderProgramLayoutV4 size");
        requireEq(4L, PROGRAM_LAYOUT_V4.byteAlignment(), "AnvilShaderProgramLayoutV4 align");
        requireEq(0L, offset(PROGRAM_LAYOUT_V4, "pack_ubo_total_bytes"), "AnvilShaderProgramLayoutV4.pack_ubo_total_bytes");
        requireEq(4L, offset(PROGRAM_LAYOUT_V4, "uniform_var_count"), "AnvilShaderProgramLayoutV4.uniform_var_count");
        requireEq(8L, offset(PROGRAM_LAYOUT_V4, "sampled_colortex_mask"), "AnvilShaderProgramLayoutV4.sampled_colortex_mask");
        requireEq(12L, offset(PROGRAM_LAYOUT_V4, "sampled_depthtex_mask"), "AnvilShaderProgramLayoutV4.sampled_depthtex_mask");
        requireEq(16L, offset(PROGRAM_LAYOUT_V4, "sampled_shadowtex_mask"), "AnvilShaderProgramLayoutV4.sampled_shadowtex_mask");
        requireEq(20L, offset(PROGRAM_LAYOUT_V4, "unsupported_feature_flags"), "AnvilShaderProgramLayoutV4.unsupported_feature_flags");
    }

    private static long offset(StructLayout layout, String field) {
        return layout.byteOffset(PathElement.groupElement(field));
    }

    private static void requireEq(long expected, long actual, String label) {
        if (expected != actual) {
            throw new AssertionError("ABI layout mismatch on " + label + ": expected " + expected + ", got " + actual);
        }
    }

    private ShaderLayouts() {}
}
