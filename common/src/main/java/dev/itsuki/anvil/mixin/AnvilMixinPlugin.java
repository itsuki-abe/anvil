package dev.itsuki.anvil.mixin;

import dev.itsuki.anvil.AnvilBootstrap;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

public final class AnvilMixinPlugin implements IMixinConfigPlugin {
    private static boolean isClientMixinSide() {
        return MixinEnvironment.getDefaultEnvironment().getSide() == MixinEnvironment.Side.CLIENT
            && AnvilBootstrap.isClientEnvironment();
    }

    @Override
    public void onLoad(String mixinPackage) {
        AnvilBootstrap.initializeEarly();
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return ModuleRegistry.global().shouldApplyMixin(mixinClassName, isClientMixinSide());
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    @Override
    public List<String> getMixins() {
        return ModuleRegistry.global().discoverDynamicMixins(
            AnvilMixinPlugin.class.getClassLoader(),
            AnvilMixinPlugin.class,
            isClientMixinSide()
        );
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
