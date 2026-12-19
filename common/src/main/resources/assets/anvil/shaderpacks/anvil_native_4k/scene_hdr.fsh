#version 450

layout(location = 0) in vec2 vTexCoord;

layout(binding = 1) uniform sampler2D colortex0;
layout(binding = 2) uniform sampler2D depthtex0;
layout(binding = 3) uniform sampler2D shadowtex0;
layout(binding = 4) uniform sampler2D noisetex;

layout(location = 0) out vec4 fragColor;

void main() {
    vec3 color = max(texture(colortex0, vTexCoord).rgb, vec3(0.0));
    float depth = texture(depthtex0, vTexCoord).r;

    vec3 linearColor = pow(color, vec3(2.2));
    float shadowFactor = 1.0;
#if SHADOW_ENABLED
    float dSample = texture(shadowtex0, vTexCoord).r;
    shadowFactor = depth < 0.9999 && depth > dSample + 0.002 ? 0.78 : 1.0;
#endif
    linearColor *= shadowFactor;

    float fogT = smoothstep(0.92, 1.0, depth) * ATMOSPHERIC_FOG * 0.32;
    vec3 hazeColor = vec3(0.48, 0.62, 0.85);
    float dither = (texture(noisetex, vTexCoord * 8.0).r - 0.5) * 0.002;
    linearColor = mix(linearColor, hazeColor, fogT) + dither;

    fragColor = vec4(max(linearColor, vec3(0.0)), 1.0);
}
