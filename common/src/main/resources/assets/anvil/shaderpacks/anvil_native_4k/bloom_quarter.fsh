#version 450

layout(location = 0) in vec2 vTexCoord;

layout(binding = 1) uniform sampler2D colortex0;

layout(location = 0) out vec4 fragBloom;

void main() {
    vec2 texel = 1.0 / vec2(textureSize(colortex0, 0));
    vec3 c0 = texture(colortex0, clamp(vTexCoord + vec2(-1.0, -1.0) * texel, vec2(0.0), vec2(1.0))).rgb;
    vec3 c1 = texture(colortex0, clamp(vTexCoord + vec2(1.0, -1.0) * texel, vec2(0.0), vec2(1.0))).rgb;
    vec3 c2 = texture(colortex0, clamp(vTexCoord + vec2(-1.0, 1.0) * texel, vec2(0.0), vec2(1.0))).rgb;
    vec3 c3 = texture(colortex0, clamp(vTexCoord + vec2(1.0, 1.0) * texel, vec2(0.0), vec2(1.0))).rgb;
    vec3 avg = (c0 + c1 + c2 + c3) * 0.25;
    float lum = dot(avg, vec3(0.2126, 0.7152, 0.0722));
    float soft = clamp((lum - 0.65) / 0.55, 0.0, 1.0);
    fragBloom = vec4(avg * soft * soft, 1.0);
}
