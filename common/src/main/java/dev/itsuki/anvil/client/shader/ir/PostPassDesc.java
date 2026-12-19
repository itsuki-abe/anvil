package dev.itsuki.anvil.client.shader.ir;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

public record PostPassDesc(
    String name,
    String vertexSource,
    String fragmentSource,
    String vertexPath,
    String fragmentPath,
    int[] outputTargetSlots,
    List<String> inputSamplers,
    boolean writesMainTarget,
    boolean clearOnLoad,
    ResolutionScale passScale
) {
    public static final int MAX_MRT_OUTPUTS = 4;

    public PostPassDesc {
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("PostPassDesc name must not be blank");
        }
        outputTargetSlots = outputTargetSlots == null ? new int[0] : Arrays.copyOf(outputTargetSlots, outputTargetSlots.length);
        if (outputTargetSlots.length > MAX_MRT_OUTPUTS) {
            throw new IllegalArgumentException(
                "Pass '" + name + "' declares " + outputTargetSlots.length + " MRT outputs (max " + MAX_MRT_OUTPUTS + ")"
            );
        }
        for (int slot : outputTargetSlots) {
            if (slot < 0 || slot >= 16) {
                throw new IllegalArgumentException("Pass '" + name + "' has invalid target slot: " + slot);
            }
        }
        inputSamplers = inputSamplers == null ? List.of() : List.copyOf(inputSamplers);
        passScale = passScale == null ? ResolutionScale.full() : passScale;
    }
}
