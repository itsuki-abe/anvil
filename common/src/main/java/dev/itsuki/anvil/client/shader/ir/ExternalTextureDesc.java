package dev.itsuki.anvil.client.shader.ir;

import java.util.Objects;

public record ExternalTextureDesc(
    String uniformName,
    String resourcePath,
    Kind kind,
    int width,
    int height,
    boolean linearFilter,
    boolean repeatWrap
) {
    public enum Kind {
        PNG_RESOURCE,
        PROCEDURAL_NOISE_256
    }

    public ExternalTextureDesc {
        Objects.requireNonNull(uniformName, "uniformName");
        if (uniformName.isBlank()) {
            throw new IllegalArgumentException("External texture uniform name must not be blank");
        }
        Objects.requireNonNull(kind, "kind");
        if (resourcePath == null) {
            resourcePath = "";
        }
    }
}
