package dev.itsuki.anvil.client.shader.ir;

import dev.itsuki.anvil.client.shader.AnvilShaderOptionParser.OptionKind;
import dev.itsuki.anvil.client.shader.AnvilShaderOptionParser.ParsedPackOptions;
import dev.itsuki.anvil.client.shader.AnvilShaderOptionParser.ShaderOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

public record ShaderOptionSchema(
    List<OptionEntry> options,
    Map<String, Map<String, String>> presets,
    String defaultPreset,
    Map<String, String> labelsEnUs,
    Map<String, String> labelsJaJp
) {
    public enum Kind {
        BOOL,
        ENUM,
        INT,
        FLOAT
    }

    public record OptionEntry(
        String key,
        Kind kind,
        String defaultValue,
        List<String> allowedValues,
        float minValue,
        float maxValue,
        float step,
        boolean slider
    ) {
        public OptionEntry {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(kind, "kind");
            defaultValue = defaultValue == null ? "" : defaultValue;
            allowedValues = allowedValues == null ? List.of() : List.copyOf(allowedValues);
        }
    }

    public ShaderOptionSchema {
        options = options == null ? List.of() : List.copyOf(options);
        Map<String, Map<String, String>> copyPresets = new LinkedHashMap<>();
        if (presets != null) {
            for (Map.Entry<String, Map<String, String>> e : presets.entrySet()) {
                copyPresets.put(e.getKey(), Collections.unmodifiableMap(new LinkedHashMap<>(e.getValue())));
            }
        }
        presets = Collections.unmodifiableMap(copyPresets);
        defaultPreset = defaultPreset == null ? "" : defaultPreset;
        labelsEnUs = labelsEnUs == null ? Map.of() : Map.copyOf(labelsEnUs);
        labelsJaJp = labelsJaJp == null ? Map.of() : Map.copyOf(labelsJaJp);
    }

    public static ShaderOptionSchema empty() {
        return new ShaderOptionSchema(List.of(), Map.of(), "", Map.of(), Map.of());
    }

    public static ShaderOptionSchema fromLegacyOptions(ParsedPackOptions legacy) {
        if (legacy == null) {
            return empty();
        }
        List<OptionEntry> entries = new ArrayList<>(legacy.options().size());
        for (ShaderOption opt : legacy.options().values()) {
            Kind k = switch (opt.kind()) {
                case BOOLEAN -> Kind.BOOL;
                case INT -> Kind.INT;
                case FLOAT -> Kind.FLOAT;
                case STRING_OR_ENUM -> Kind.ENUM;
            };
            float min = 0.0f;
            float max = 1.0f;
            float step = 0.1f;
            if ((k == Kind.INT || k == Kind.FLOAT) && !opt.allowedValues().isEmpty()) {
                min = Float.POSITIVE_INFINITY;
                max = Float.NEGATIVE_INFINITY;
                for (String av : opt.allowedValues()) {
                    try {
                        float fv = Float.parseFloat(av);
                        if (fv < min) {
                            min = fv;
                        }
                        if (fv > max) {
                            max = fv;
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
                if (!Float.isFinite(min) || !Float.isFinite(max)) {
                    min = 0.0f;
                    max = 1.0f;
                }
                step = k == Kind.INT ? 1.0f : Math.max(0.01f, (max - min) / 20.0f);
            }
            entries.add(new OptionEntry(opt.key(), k, opt.defaultValue(), opt.allowedValues(), min, max, step, opt.slider()));
        }
        String firstPreset = legacy.profiles().isEmpty() ? "" : legacy.profiles().keySet().iterator().next();
        return new ShaderOptionSchema(entries, legacy.profiles(), firstPreset, legacy.langEnUs(), legacy.langJaJp());
    }

    public OptionEntry find(String key) {
        for (OptionEntry e : options) {
            if (e.key().equals(key)) {
                return e;
            }
        }
        return null;
    }

    public String label(String key, String languageCode) {
        boolean ja = languageCode != null && languageCode.toLowerCase(Locale.ROOT).startsWith("ja");
        String fullKey = "option." + key;
        if (ja && labelsJaJp.containsKey(fullKey)) {
            return labelsJaJp.get(fullKey);
        }
        if (labelsEnUs.containsKey(fullKey)) {
            return labelsEnUs.get(fullKey);
        }
        return key;
    }

    public Map<String, String> resolveStringValues(String presetName, Map<String, String> overrides) {
        Map<String, String> resolved = new LinkedHashMap<>();
        for (OptionEntry e : options) {
            resolved.put(e.key(), e.defaultValue());
        }
        String presetKey = (presetName != null && !presetName.isBlank()) ? presetName : defaultPreset;
        if (!presetKey.isBlank() && presets.containsKey(presetKey)) {
            resolved.putAll(presets.get(presetKey));
        }
        if (overrides != null) {
            for (Map.Entry<String, String> e : overrides.entrySet()) {
                if (find(e.getKey()) != null) {
                    resolved.put(e.getKey(), e.getValue());
                }
            }
        }
        return Collections.unmodifiableMap(resolved);
    }

    public Map<String, Float> resolveFloatValues(String presetName, Map<String, String> overrides) {
        Map<String, String> strMap = resolveStringValues(presetName, overrides);
        Map<String, Float> floats = new LinkedHashMap<>();
        for (OptionEntry e : options) {
            String val = strMap.getOrDefault(e.key(), e.defaultValue());
            float num = 0.0f;
            if (e.kind() == Kind.BOOL) {
                num = ("true".equalsIgnoreCase(val) || "1".equals(val)) ? 1.0f : 0.0f;
            } else if (e.kind() == Kind.ENUM) {
                int idx = e.allowedValues().indexOf(val);
                num = idx >= 0 ? (float) idx : 0.0f;
            } else {
                try {
                    num = Float.parseFloat(val);
                } catch (NumberFormatException ignored) {
                    num = 0.0f;
                }
            }
            floats.put(e.key(), num);
        }
        return Collections.unmodifiableMap(floats);
    }

    public String detectActivePreset(Map<String, String> overrides) {
        for (Map.Entry<String, Map<String, String>> entry : presets.entrySet()) {
            Map<String, String> preset = entry.getValue();
            if (preset.isEmpty()) {
                continue;
            }
            boolean match = true;
            for (Map.Entry<String, String> kv : preset.entrySet()) {
                OptionEntry opt = find(kv.getKey());
                String effective = overrides != null && overrides.containsKey(kv.getKey())
                    ? overrides.get(kv.getKey())
                    : (opt != null ? opt.defaultValue() : "");
                if (!Objects.equals(effective, kv.getValue())) {
                    match = false;
                    break;
                }
            }
            if (match) {
                return entry.getKey();
            }
        }
        return "Custom";
    }
}
