package dev.itsuki.anvil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.platform.NativeImage;
import dev.itsuki.anvil.harness.client.ScreenshotParityValidator;
import dev.itsuki.anvil.harness.client.ScreenshotParityValidator.ParityMetrics;
import org.junit.jupiter.api.Test;

final class ScreenshotParityValidatorTest {
    @Test
    void singlePixelMutationNegativeControlHandlesMidtoneTerrainPixels() {
        try (NativeImage img = new NativeImage(NativeImage.Format.RGBA, 16, 16, false)) {
            img.fillRect(0, 0, 16, 16, 0xFFB98056);
            ParityMetrics metrics = ScreenshotParityValidator.verifySinglePixelMutationNegativeControl(img);
            assertEquals(1L, metrics.mismatchedPixels());
            assertEquals(128, metrics.maxChannelDiff());
            assertTrue(metrics.mse() > 0.0);
        }
    }
}
