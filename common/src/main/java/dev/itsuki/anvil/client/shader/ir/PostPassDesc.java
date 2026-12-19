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
    ResolutionScale passScale,
    boolean deferBankFlip,
    int[] flipSlotsAfterPass
) {
    public static final int MAX_MRT_OUTPUTS = 4;

    public PostPassDesc(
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
        this(
            name,
            vertexSource,
            fragmentSource,
            vertexPath,
            fragmentPath,
            outputTargetSlots,
            inputSamplers,
            writesMainTarget,
            clearOnLoad,
            passScale,
            false,
            null
        );
    }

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
        if (deferBankFlip) {
            flipSlotsAfterPass = new int[0];
        } else if (flipSlotsAfterPass == null || flipSlotsAfterPass.length == 0) {
            flipSlotsAfterPass = Arrays.copyOf(outputTargetSlots, outputTargetSlots.length);
        } else {
            flipSlotsAfterPass = Arrays.copyOf(flipSlotsAfterPass, flipSlotsAfterPass.length);
            for (int slot : flipSlotsAfterPass) {
                if (slot < 0 || slot >= 16) {
                    throw new IllegalArgumentException("Pass '" + name + "' has invalid flip slot: " + slot);
                }
            }
        }
    }
}
