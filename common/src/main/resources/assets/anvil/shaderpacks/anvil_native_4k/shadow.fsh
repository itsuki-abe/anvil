#version 450

layout(location = 0) in vec2 vTexCoord;
layout(location = 1) in vec4 vColor;

layout(binding = 1) uniform sampler2D anvil_sampler_texture;

layout(location = 0) out vec4 fragColor;

void main() {
    vec4 tex = texture(anvil_sampler_texture, vTexCoord) * vColor;
    if (tex.a < 0.1) {
        discard;
    }
    fragColor = tex;
}
