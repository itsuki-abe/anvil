#version 450

layout(location = 0) in vec2 vTexCoord;

layout(binding = 1) uniform sampler2D colortex0;
layout(binding = 2) uniform sampler2D colortex1;
layout(binding = 3) uniform sampler2D colortex2;
layout(binding = 4) uniform sampler2D depthtex0;

layout(location = 0) out vec4 fragColor;

vec3 tonemapAces(vec3 x) {
    const float a = 2.51;
    const float b = 0.03;
    const float c = 2.43;
    const float d = 0.59;
    const float e = 0.14;
    return clamp((x * (a * x + b)) / (x * (c * x + d) + e), 0.0, 1.0);
}

vec3 tonemapFilmic(vec3 x) {
    vec3 num = x * (0.22 * x + 0.03) + 0.002;
    vec3 den = x * (0.22 * x + 0.30) + 0.06;
    return clamp(num / den - 0.0333333, 0.0, 1.0);
}

void main() {
    vec2 texel = 1.0 / vec2(textureSize(colortex0, 0));
    vec3 base = texture(colortex0, vTexCoord).rgb;

    if (SHARPENING > 0.001) {
        vec3 n = texture(colortex0, clamp(vTexCoord + vec2(0.0, texel.y), vec2(0.0), vec2(1.0))).rgb;
        vec3 s = texture(colortex0, clamp(vTexCoord - vec2(0.0, texel.y), vec2(0.0), vec2(1.0))).rgb;
        vec3 e = texture(colortex0, clamp(vTexCoord + vec2(texel.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
        vec3 w = texture(colortex0, clamp(vTexCoord - vec2(texel.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
        vec3 blur = (n + s + e + w) * 0.25;
        base = max(base + (base - blur) * (SHARPENING * 0.6), vec3(0.0));
    }

    float depth = texture(depthtex0, vTexCoord).r;
    float ao = depth < 0.9999 ? texture(colortex1, vTexCoord).r : 1.0;
    vec3 bloom = texture(colortex2, vTexCoord).rgb;

    vec3 color = base * ao + bloom * BLOOM_STRENGTH;

#if TONEMAP_CURVE == 1
    color = tonemapAces(color);
#elif TONEMAP_CURVE == 2
    color = tonemapFilmic(color);
#else
    color = clamp(color, 0.0, 1.0);
#endif

    color = pow(color, vec3(1.0 / 2.2));
    fragColor = vec4(color, 1.0);
}
