package dev.itsuki.anvil.mixin.client.gui;

import dev.itsuki.anvil.client.gui.AnvilGuiBridge;
import dev.itsuki.anvil.client.gui.AnvilVideoSettingsScreen;
import dev.itsuki.anvil.platform.PlatformBridge;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(OptionsSubScreen.class)
public abstract class VideoSettingsScreenMixin extends Screen {
    @Shadow
    @Final
    protected Screen lastScreen;

    @Shadow
    @Final
    protected Options options;

    protected VideoSettingsScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init()V", at = @At("HEAD"), cancellable = true)
    private void anvil$redirectVideoSettings(CallbackInfo ci) {
        if (!((Object) this instanceof VideoSettingsScreen)) {
            return;
        }
        if (AnvilGuiBridge.isForcingVanillaVideoSettings()) {
            return;
        }
        if (PlatformBridge.current().isModLoaded("sodium") || PlatformBridge.current().isModLoaded("embeddium")) {
            return;
        }
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(new AnvilVideoSettingsScreen(this.lastScreen, this.minecraft, this.options));
            ci.cancel();
        }
    }

    @Inject(method = "init()V", at = @At("RETURN"))
    private void anvil$addSodiumFallbackButton(CallbackInfo ci) {
        if (!((Object) this instanceof VideoSettingsScreen)) {
            return;
        }
        boolean hasExternalVideo = PlatformBridge.current().isModLoaded("sodium")
            || PlatformBridge.current().isModLoaded("embeddium");
        if (!hasExternalVideo && !AnvilGuiBridge.isForcingVanillaVideoSettings()) {
            return;
        }
        int btnW = Math.min(100, Math.max(72, this.width / 4));
        this.addRenderableWidget(
            Button.builder(
                Component.translatableWithFallback("anvil.gui.anvil_settings", "Anvil Settings..."),
                b -> {
                    if (this.minecraft != null) {
                        this.minecraft.gui.setScreen(new AnvilVideoSettingsScreen(this, this.minecraft, this.options));
                    }
                }
            ).bounds(this.width - btnW - 8, 6, btnW, 20).build()
        );
    }
}
