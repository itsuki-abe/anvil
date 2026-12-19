package dev.itsuki.anvil.client.shader.ir;

import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public record CompiledShaderGraph(
    String packId,
    String displayName,
    PackFrontendKind frontendKind,
    List<TargetDesc> targets,
    List<ExternalTextureDesc> externalTextures,
    ShadowPassDesc shadowPass,
    List<PostPassDesc> postPasses,
    PostPassDesc finalPass,
    ShaderOptionSchema optionSchema,
    Map<String, Float> resolvedOptionValues,
    Map<String, String> resolvedStringOptions
) {
    public CompiledShaderGraph {
        Objects.requireNonNull(packId, "packId");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(frontendKind, "frontendKind");
        targets = targets == null ? List.of() : List.copyOf(targets);
        externalTextures = externalTextures == null ? List.of() : List.copyOf(externalTextures);
        postPasses = postPasses == null ? List.of() : List.copyOf(postPasses);
        optionSchema = optionSchema == null ? ShaderOptionSchema.empty() : optionSchema;
        resolvedOptionValues = resolvedOptionValues == null ? Map.of() : Map.copyOf(resolvedOptionValues);
        resolvedStringOptions = resolvedStringOptions == null ? Map.of() : Map.copyOf(resolvedStringOptions);
    }

    public TargetDesc targetBySlot(int slot) {
        for (TargetDesc t : targets) {
            if (t.slot() == slot) {
                return t;
            }
        }
        return null;
    }

    public Set<Integer> slotsNeedingDoubleBuffer() {
        Set<Integer> needed = new HashSet<>();
        Map<String, Integer> nameToSlot = new LinkedHashMap<>();
        for (TargetDesc t : targets) {
            nameToSlot.put(t.name(), t.slot());
            if (t.persistentHistory()) {
                needed.add(t.slot());
            }
        }
        Set<Integer> groupReadSlots = new HashSet<>();
        Set<Integer> groupWriteSlots = new HashSet<>();
        for (PostPassDesc pass : postPasses) {
            for (String s : pass.inputSamplers()) {
                Integer mapped = nameToSlot.get(s);
                if (mapped != null) {
                    groupReadSlots.add(mapped);
                } else if (s.startsWith("colortex")) {
                    try {
                        groupReadSlots.add(Integer.parseUnsignedInt(s.substring("colortex".length())));
                    } catch (NumberFormatException ignored) {
                    }
                } else if ("gcolor".equals(s)) {
                    groupReadSlots.add(0);
                } else if ("gdepth".equals(s)) {
                    groupReadSlots.add(1);
                } else if ("gnormal".equals(s)) {
                    groupReadSlots.add(2);
                } else if ("composite".equals(s)) {
                    groupReadSlots.add(3);
                }
            }
            for (int outSlot : pass.outputTargetSlots()) {
                groupWriteSlots.add(outSlot);
            }
            if (!pass.deferBankFlip()) {
                for (int outSlot : groupWriteSlots) {
                    if (groupReadSlots.contains(outSlot)) {
                        needed.add(outSlot);
                    }
                }
                groupReadSlots.clear();
                groupWriteSlots.clear();
            }
        }
        for (int outSlot : groupWriteSlots) {
            if (groupReadSlots.contains(outSlot)) {
                needed.add(outSlot);
            }
        }
        return needed;
    }

    public long estimateTotalTargetVramBytes(int baseWidth, int baseHeight) {
        Set<Integer> doubleBuf = slotsNeedingDoubleBuffer();
        long total = 0L;
        for (TargetDesc t : targets) {
            total += t.estimateBytes(baseWidth, baseHeight, doubleBuf.contains(t.slot()));
        }
        if (shadowPass != null && shadowPass.enabled()) {
            total += shadowPass.estimateBytes();
        }
        return total;
    }

    public String summary() {
        return packId + " [" + frontendKind + "] targets=" + targets.size()
            + " passes=" + postPasses.size()
            + " final=" + (finalPass != null)
            + " shadow=" + (shadowPass != null && shadowPass.enabled())
            + " slots=" + Arrays.toString(targets.stream().mapToInt(TargetDesc::slot).toArray());
    }
}
