package dev.itsuki.anvil.harness.client;

import com.mojang.blaze3d.platform.NativeImage;

public final class ScreenshotParityValidator {
    private ScreenshotParityValidator() {}

    public record ParityMetrics(
        int width,
        int height,
        long totalPixels,
        long mismatchedPixels,
        int maxChannelDiff,
        double mse
    ) {}

    public static ParityMetrics computeMetrics(NativeImage expected, NativeImage actual) {
        if (expected == null || actual == null) {
            throw new AssertionError("Cannot compare null NativeImage screenshot");
        }
        if (expected.isClosed() || actual.isClosed()) {
            throw new AssertionError("Cannot compare closed NativeImage screenshot");
        }
        int width = expected.getWidth();
        int height = expected.getHeight();
        if (width <= 0 || height <= 0) {
            throw new AssertionError("Invalid screenshot dimensions: " + width + "x" + height);
        }
        if (width != actual.getWidth() || height != actual.getHeight()) {
            throw new AssertionError(
                "Screenshot dimension mismatch: expected " + width + "x" + height
                    + " but got " + actual.getWidth() + "x" + actual.getHeight()
            );
        }

        int[] expPixels = expected.getPixels();
        int[] actPixels = actual.getPixels();
        long totalPixels = (long) width * (long) height;
        if (expPixels.length != totalPixels || actPixels.length != totalPixels) {
            throw new AssertionError("Unexpected pixel array length for " + width + "x" + height);
        }

        long sumSq = 0L;
        long mismatched = 0L;
        int maxDiff = 0;

        for (int i = 0; i < expPixels.length; i++) {
            int e = expPixels[i];
            int a = actPixels[i];
            if (e != a) {
                mismatched++;
                int da = Math.abs(((e >>> 24) & 0xFF) - ((a >>> 24) & 0xFF));
                int dr = Math.abs(((e >>> 16) & 0xFF) - ((a >>> 16) & 0xFF));
                int dg = Math.abs(((e >>> 8) & 0xFF) - ((a >>> 8) & 0xFF));
                int db = Math.abs((e & 0xFF) - (a & 0xFF));
                sumSq += (long) da * da + (long) dr * dr + (long) dg * dg + (long) db * db;
                int localMax = Math.max(Math.max(da, dr), Math.max(dg, db));
                if (localMax > maxDiff) {
                    maxDiff = localMax;
                }
            }
        }

        double mse = (double) sumSq / ((double) totalPixels * 4.0);
        return new ParityMetrics(width, height, totalPixels, mismatched, maxDiff, mse);
    }

    public static double computeMse(NativeImage expected, NativeImage actual) {
        return computeMetrics(expected, actual).mse();
    }

    public static NativeImage toOpaqueRgbCopy(NativeImage source) {
        return source.mappedCopy(argb -> argb | 0xFF000000);
    }

    public static ParityMetrics assertExactParity(NativeImage expected, NativeImage actual, String label) {
        ParityMetrics metrics = computeMetrics(expected, actual);
        if (metrics.mse() != 0.0 || metrics.mismatchedPixels() != 0L || metrics.maxChannelDiff() != 0) {
            throw new AssertionError(
                "Screenshot parity failed for " + label
                    + ": mse=" + metrics.mse()
                    + ", mismatchedPixels=" + metrics.mismatchedPixels()
                    + "/" + metrics.totalPixels()
                    + ", maxChannelDiff=" + metrics.maxChannelDiff()
            );
        }
        return metrics;
    }

    public static ParityMetrics assertVisualDifference(NativeImage expected, NativeImage faulted, String faultLabel) {
        ParityMetrics metrics = computeMetrics(expected, faulted);
        if (!(metrics.mse() > 0.0) || metrics.mismatchedPixels() <= 0L) {
            throw new AssertionError(
                "Negative fault control " + faultLabel + " produced zero visual change (mse=" + metrics.mse() + ")"
            );
        }
        return metrics;
    }

    public static ParityMetrics verifySinglePixelMutationNegativeControl(NativeImage reference) {
        try (NativeImage mutated = new NativeImage(
            reference.format(),
            reference.getWidth(),
            reference.getHeight(),
            false
        )) {
            mutated.copyFrom(reference);
            int cx = reference.getWidth() / 2;
            int cy = reference.getHeight() / 2;
            int orig = mutated.getPixel(cx, cy);
            mutated.setPixel(cx, cy, orig ^ 0x00808080);

            ParityMetrics metrics = assertVisualDifference(reference, mutated, "single-pixel-mutation");
            if (metrics.mismatchedPixels() != 1L || metrics.maxChannelDiff() != 128) {
                throw new AssertionError(
                    "Unexpected single-pixel mutation metrics: " + metrics
                );
            }
            return metrics;
        }
    }
}
