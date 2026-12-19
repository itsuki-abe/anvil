#version 450

layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec2 aTexCoord;
layout(location = 2) in vec4 aColor;

layout(std140, binding = 0) uniform AnvilIrisBuiltins {
    mat4 modelViewMatrix;
    mat4 projectionMatrix;
    mat4 mvpMatrix;
    mat3 normalMatrix;
    vec4 chunkOffset;
    vec4 cameraPosAndTime;
    vec4 fogParams;
    vec4 screenParams;
    vec4 reserved0;
    vec4 reserved1;
    vec4 reserved2;
    vec4 reserved3;
    vec4 reserved4;
    vec4 reserved5;
    vec4 reserved6;
    vec4 reserved7;
    vec4 reserved8;
    vec4 reserved9;
    vec4 reserved10;
    vec4 reserved11;
};

layout(location = 0) out vec2 vTexCoord;
layout(location = 1) out vec4 vColor;

void main() {
    vTexCoord = aTexCoord;
    vColor = aColor;
    vec4 worldPos = vec4(aPosition + chunkOffset.xyz, 1.0);
    gl_Position = mvpMatrix * worldPos;
}
