#version 450

layout(location = 0) in vec2 vTexCoord;

layout(binding = 1) uniform sampler2D depthtex0;
layout(binding = 2) uniform sampler2D noisetex;

layout(location = 0) out float fragAo;

void main() {
    float centerDepth = texture(depthtex0, vTexCoord).r;
    if (centerDepth >= 0.9999) {
        fragAo = 1.0;
        return;
    }
    vec2 texel = 1.0 / vec2(textureSize(depthtex0, 0));
    float angle = texture(noisetex, vTexCoord * 12.0).r * 6.2831853;
    float s = sin(angle);
    float c = cos(angle);
    mat2 rot = mat2(c, -s, s, c);

    float occ = 0.0;
    vec2 offsets[4] = vec2[4](
        vec2(2.0, 0.0),
        vec2(-2.0, 0.0),
        vec2(0.0, 2.0),
        vec2(0.0, -2.0)
    );
    for (int i = 0; i < 4; i++) {
        vec2 uv = clamp(vTexCoord + (rot * offsets[i]) * texel, vec2(0.0), vec2(1.0));
        float sampleDepth = texture(depthtex0, uv).r;
        float diff = centerDepth - sampleDepth;
        occ += clamp((diff - 0.0005) * 180.0, 0.0, 1.0);
    }
    float ao = 1.0 - (occ * 0.25) * AO_STRENGTH;
    fragAo = clamp(ao, 0.25, 1.0);
}
