package dev.itsuki.anvil.client.gui;

import dev.itsuki.anvil.config.AnvilConfig;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;
import java.util.function.ToIntFunction;
import net.minecraft.client.Options;

public final class AnvilOptionEntry {
    public enum Tab {
        GENERAL("General"),
        QUALITY("Quality"),
        PERFORMANCE("Performance"),
        ADVANCED("Advanced"),
        EXTRAS("Extras & HUD");

        private final String displayName;

        Tab(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }
    }

    public enum ControlKind {
        BOOLEAN,
        ENUM,
        INT_SLIDER,
        FLOAT_SLIDER
    }

    public interface Context {
        AnvilConfig.Builder draft();
        Options options();
        void markDirty(boolean chunkRebuild);
    }

    private final Tab tab;
    private final String label;
    private final String tooltip;
    private final String searchBlob;
    private final ControlKind kind;
    private final boolean chunkRebuild;
    private final Function<Context, Boolean> boolGetter;
    private final BiConsumer<Context, Boolean> boolSetter;
    private final Function<Context, String> valueFormatter;
    private final BiConsumer<Context, Integer> enumCycler;
    private final ToIntFunction<Context> intGetter;
    private final BiConsumer<Context, Integer> intSetter;
    private final int intMin;
    private final int intMax;
    private final int intStep;
    private final ToDoubleFunction<Context> doubleGetter;
    private final BiConsumer<Context, Double> doubleSetter;
    private final double doubleMin;
    private final double doubleMax;
    private final double doubleStep;
    private final Function<Number, String> numberFormatter;

    private AnvilOptionEntry(
        Tab tab,
        String label,
        String tooltip,
        ControlKind kind,
        boolean chunkRebuild,
        Function<Context, Boolean> boolGetter,
        BiConsumer<Context, Boolean> boolSetter,
        Function<Context, String> valueFormatter,
        BiConsumer<Context, Integer> enumCycler,
        ToIntFunction<Context> intGetter,
        BiConsumer<Context, Integer> intSetter,
        int intMin,
        int intMax,
        int intStep,
        ToDoubleFunction<Context> doubleGetter,
        BiConsumer<Context, Double> doubleSetter,
        double doubleMin,
        double doubleMax,
        double doubleStep,
        Function<Number, String> numberFormatter
    ) {
        this.tab = tab;
        this.label = label;
        this.tooltip = tooltip;
        this.searchBlob = (label + " " + tooltip + " " + tab.displayName()).toLowerCase(Locale.ROOT);
        this.kind = kind;
        this.chunkRebuild = chunkRebuild;
        this.boolGetter = boolGetter;
        this.boolSetter = boolSetter;
        this.valueFormatter = valueFormatter;
        this.enumCycler = enumCycler;
        this.intGetter = intGetter;
        this.intSetter = intSetter;
        this.intMin = intMin;
        this.intMax = intMax;
        this.intStep = intStep;
        this.doubleGetter = doubleGetter;
        this.doubleSetter = doubleSetter;
        this.doubleMin = doubleMin;
        this.doubleMax = doubleMax;
        this.doubleStep = doubleStep;
        this.numberFormatter = numberFormatter;
    }

    public static AnvilOptionEntry bool(
        Tab tab,
        String label,
        String tooltip,
        boolean chunkRebuild,
        Function<Context, Boolean> getter,
        BiConsumer<Context, Boolean> setter
    ) {
        return new AnvilOptionEntry(
            tab, label, tooltip, ControlKind.BOOLEAN, chunkRebuild,
            getter, setter, null, null,
            null, null, 0, 0, 1,
            null, null, 0.0D, 0.0D, 0.0D, null
        );
    }

    public static AnvilOptionEntry cycle(
        Tab tab,
        String label,
        String tooltip,
        boolean chunkRebuild,
        Function<Context, String> formatter,
        BiConsumer<Context, Integer> cycler
    ) {
        return new AnvilOptionEntry(
            tab, label, tooltip, ControlKind.ENUM, chunkRebuild,
            null, null, formatter, cycler,
            null, null, 0, 0, 1,
            null, null, 0.0D, 0.0D, 0.0D, null
        );
    }

    public static AnvilOptionEntry intSlider(
        Tab tab,
        String label,
        String tooltip,
        boolean chunkRebuild,
        int min,
        int max,
        int step,
        ToIntFunction<Context> getter,
        BiConsumer<Context, Integer> setter,
        Function<Number, String> formatter
    ) {
        return new AnvilOptionEntry(
            tab, label, tooltip, ControlKind.INT_SLIDER, chunkRebuild,
            null, null, null, null,
            getter, setter, min, max, Math.max(1, step),
            null, null, 0.0D, 0.0D, 0.0D, formatter
        );
    }

    public static AnvilOptionEntry doubleSlider(
        Tab tab,
        String label,
        String tooltip,
        boolean chunkRebuild,
        double min,
        double max,
        double step,
        ToDoubleFunction<Context> getter,
        BiConsumer<Context, Double> setter,
        Function<Number, String> formatter
    ) {
        return new AnvilOptionEntry(
            tab, label, tooltip, ControlKind.FLOAT_SLIDER, chunkRebuild,
            null, null, null, null,
            null, null, 0, 0, 1,
            getter, setter, min, max, step, formatter
        );
    }

    public Tab tab() {
        return tab;
    }

    public String label() {
        return label;
    }

    public String tooltip() {
        return tooltip;
    }

    public ControlKind kind() {
        return kind;
    }

    public boolean chunkRebuild() {
        return chunkRebuild;
    }

    public boolean matchesQuery(String queryLower) {
        return queryLower == null || queryLower.isEmpty() || searchBlob.contains(queryLower);
    }

    public boolean getBool(Context ctx) {
        return Boolean.TRUE.equals(boolGetter.apply(ctx));
    }

    public void toggleBool(Context ctx) {
        boolean next = !getBool(ctx);
        boolSetter.accept(ctx, next);
        ctx.markDirty(chunkRebuild);
    }

    public String getEnumText(Context ctx) {
        return valueFormatter.apply(ctx);
    }

    public void cycleEnum(Context ctx, int delta) {
        enumCycler.accept(ctx, delta);
        ctx.markDirty(chunkRebuild);
    }

    public int intMin() {
        return intMin;
    }

    public int intMax() {
        return intMax;
    }

    public int getInt(Context ctx) {
        return intGetter.applyAsInt(ctx);
    }

    public double normalizedInt(Context ctx) {
        if (intMax <= intMin) {
            return 0.0D;
        }
        int clamped = Math.max(intMin, Math.min(intMax, getInt(ctx)));
        return (double) (clamped - intMin) / (double) (intMax - intMin);
    }

    public void setIntFromNormalized(Context ctx, double norm) {
        double clampedNorm = Math.max(0.0D, Math.min(1.0D, norm));
        double raw = intMin + clampedNorm * (intMax - intMin);
        int snapped = intMin + (int) Math.round((raw - intMin) / intStep) * intStep;
        int finalVal = Math.max(intMin, Math.min(intMax, snapped));
        intSetter.accept(ctx, finalVal);
        ctx.markDirty(chunkRebuild);
    }

    public String formatInt(Context ctx) {
        int val = getInt(ctx);
        return numberFormatter != null ? numberFormatter.apply(val) : Integer.toString(val);
    }

    public double getDouble(Context ctx) {
        return doubleGetter.applyAsDouble(ctx);
    }

    public double normalizedDouble(Context ctx) {
        if (doubleMax <= doubleMin) {
            return 0.0D;
        }
        double clamped = Math.max(doubleMin, Math.min(doubleMax, getDouble(ctx)));
        return (clamped - doubleMin) / (doubleMax - doubleMin);
    }

    public void setDoubleFromNormalized(Context ctx, double norm) {
        double clampedNorm = Math.max(0.0D, Math.min(1.0D, norm));
        double raw = doubleMin + clampedNorm * (doubleMax - doubleMin);
        double snapped = doubleStep > 0.0D
            ? doubleMin + Math.round((raw - doubleMin) / doubleStep) * doubleStep
            : raw;
        double finalVal = Math.max(doubleMin, Math.min(doubleMax, snapped));
        doubleSetter.accept(ctx, finalVal);
        ctx.markDirty(chunkRebuild);
    }

    public String formatDouble(Context ctx) {
        double val = getDouble(ctx);
        return numberFormatter != null ? numberFormatter.apply(val) : String.format(Locale.ROOT, "%.2f", val);
    }
}
