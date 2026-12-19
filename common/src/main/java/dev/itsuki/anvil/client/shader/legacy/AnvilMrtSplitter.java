package dev.itsuki.anvil.client.shader.legacy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class AnvilMrtSplitter {
    public static final int MAX_COLOR_ATTACHMENTS = 4;

    private static final Pattern LOC_OUT_PATTERN = Pattern.compile(
        "^(\\s*)layout\\s*\\(\\s*location\\s*=\\s*(\\d+)\\s*\\)\\s+out\\s+([A-Za-z_][A-Za-z0-9_]*)\\s+([A-Za-z_][A-Za-z0-9_]*(?:\\s*\\[[^\\]]*\\])?)\\s*;\\s*$"
    );

    private AnvilMrtSplitter() {}

    public record MrtSlice(
        int sliceIndex,
        int[] targetSlots,
        String vertexGlsl,
        String fragmentGlsl
    ) {}

    public static List<MrtSlice> split(String vertexGlsl, String fragmentGlsl, int[] targetSlots) {
        if (targetSlots == null || targetSlots.length <= MAX_COLOR_ATTACHMENTS) {
            int[] copy = targetSlots != null ? targetSlots.clone() : new int[0];
            return List.of(new MrtSlice(0, copy, vertexGlsl, fragmentGlsl));
        }

        int total = targetSlots.length;
        int sliceCount = (total + MAX_COLOR_ATTACHMENTS - 1) / MAX_COLOR_ATTACHMENTS;
        List<MrtSlice> slices = new ArrayList<>(sliceCount);

        for (int s = 0; s < sliceCount; s++) {
            int start = s * MAX_COLOR_ATTACHMENTS;
            int end = Math.min(total, start + MAX_COLOR_ATTACHMENTS);
            int[] chunkSlots = Arrays.copyOfRange(targetSlots, start, end);
            String rewrittenFrag = rewriteFragmentOutputs(fragmentGlsl, start, end);
            slices.add(new MrtSlice(s, chunkSlots, vertexGlsl, rewrittenFrag));
        }

        return List.copyOf(slices);
    }

    private static String rewriteFragmentOutputs(String fragmentGlsl, int startLoc, int endLocExclusive) {
        if (fragmentGlsl == null || fragmentGlsl.isEmpty()) {
            return fragmentGlsl;
        }
        String[] lines = fragmentGlsl.split("\n", -1);
        StringBuilder out = new StringBuilder(fragmentGlsl.length() + 128);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            Matcher m = LOC_OUT_PATTERN.matcher(line);
            if (m.matches()) {
                String indent = m.group(1);
                int loc = Integer.parseInt(m.group(2));
                String type = m.group(3);
                String nameAndArray = m.group(4);
                if (loc >= startLoc && loc < endLocExclusive) {
                    int remappedLoc = loc - startLoc;
                    out.append(indent)
                        .append("layout(location = ")
                        .append(remappedLoc)
                        .append(") out ")
                        .append(type)
                        .append(' ')
                        .append(nameAndArray)
                        .append(';');
                } else {
                    out.append(indent)
                        .append(type)
                        .append(' ')
                        .append(nameAndArray)
                        .append(';');
                }
            } else {
                out.append(line);
            }
            if (i + 1 < lines.length) {
                out.append('\n');
            }
        }
        return out.toString();
    }
}
