package dev.itsuki.anvil.mixin.client.culling;

import dev.itsuki.anvil.client.culling.AnvilFastQuitManager;
import dev.itsuki.anvil.client.platform.ClientPlatformHooks;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.WorldStem;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MinecraftFastQuitMixin {
    @Redirect(
        method = "disconnect(Lnet/minecraft/client/gui/screens/Screen;ZZ)V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/server/IntegratedServer;isShutdown()Z"
        )
    )
    private boolean anvil$skipBlockingIntegratedServerWait(IntegratedServer server) {
        if (AnvilFastQuitManager.isFastQuitLoaded()
            || !ClientPlatformHooks.current().supportsAsyncFastQuit()
            || AnvilFastQuitManager.isBypassed()) {
            return server.isShutdown();
        }
        AnvilFastQuitManager.global().registerSavingServer(server);
        return true;
    }

    @Inject(method = "doWorldLoad", at = @At("HEAD"))
    private void anvil$awaitPendingSaveOnWorldLoad(
        LevelStorageSource.LevelStorageAccess access,
        PackRepository packRepository,
        WorldStem worldStem,
        Optional<GameRules> gameRules,
        boolean newWorld,
        CallbackInfo ci
    ) {
        if (!AnvilFastQuitManager.isFastQuitLoaded()) {
            AnvilFastQuitManager.global().awaitAll();
        }
    }

    @Inject(method = "prepareForMultiplayer()V", at = @At("HEAD"))
    private void anvil$awaitAllSavesBeforeMultiplayer(CallbackInfo ci) {
        if (!AnvilFastQuitManager.isFastQuitLoaded()) {
            AnvilFastQuitManager.global().awaitAll();
        }
    }

    @Inject(method = "stop()V", at = @At("HEAD"))
    private void anvil$awaitAllSavesOnStop(CallbackInfo ci) {
        if (!AnvilFastQuitManager.isFastQuitLoaded()) {
            AnvilFastQuitManager.global().awaitAll();
        }
    }

    @Inject(method = "close()V", at = @At("HEAD"))
    private void anvil$awaitAllSavesOnClose(CallbackInfo ci) {
        if (!AnvilFastQuitManager.isFastQuitLoaded()) {
            AnvilFastQuitManager.global().awaitAll();
        }
    }
}
