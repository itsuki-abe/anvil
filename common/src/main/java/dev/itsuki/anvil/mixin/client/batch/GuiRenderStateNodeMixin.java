package dev.itsuki.anvil.mixin.client.batch;

import dev.itsuki.anvil.client.batch.AnvilTrackedBoundsList;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.util.List;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.client.renderer.state.gui.GuiItemRenderState;
import net.minecraft.client.renderer.state.gui.GuiTextRenderState;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.minecraft.client.renderer.state.gui.GuiRenderState$Node")
public abstract class GuiRenderStateNodeMixin {
    @Shadow
    public List<GuiElementRenderState> elementStates;

    @Shadow
    public List<GuiItemRenderState> itemStates;

    @Shadow
    public List<GuiTextRenderState> textStates;

    @Shadow
    public List<PictureInPictureRenderState> picturesInPictureStates;

    @Unique
    private static boolean anvil$isGuiBoundsActive() {
        return ModuleRegistry.isModuleActive(AnvilModuleId.BATCH_IMMEDIATE) && !Boolean.getBoolean("anvil.forceJavaFallback");
    }

    @Inject(method = "addGuiElement", at = @At("HEAD"))
    private void anvil$initElementStates(GuiElementRenderState state, CallbackInfo ci) {
        if (this.elementStates == null && anvil$isGuiBoundsActive()) {
            this.elementStates = new AnvilTrackedBoundsList<>();
        }
    }

    @Inject(method = "addItem", at = @At("HEAD"))
    private void anvil$initItemStates(GuiItemRenderState state, CallbackInfo ci) {
        if (this.itemStates == null && anvil$isGuiBoundsActive()) {
            this.itemStates = new AnvilTrackedBoundsList<>();
        }
    }

    @Inject(method = "addText", at = @At("HEAD"))
    private void anvil$initTextStates(GuiTextRenderState state, CallbackInfo ci) {
        if (this.textStates == null && anvil$isGuiBoundsActive()) {
            this.textStates = new AnvilTrackedBoundsList<>();
        }
    }

    @Inject(method = "addPicturesInPictureState", at = @At("HEAD"))
    private void anvil$initPipStates(PictureInPictureRenderState state, CallbackInfo ci) {
        if (this.picturesInPictureStates == null && anvil$isGuiBoundsActive()) {
            this.picturesInPictureStates = new AnvilTrackedBoundsList<>();
        }
    }
}
