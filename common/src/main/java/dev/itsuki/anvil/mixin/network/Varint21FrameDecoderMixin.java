package dev.itsuki.anvil.mixin.network;

import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.network.NetworkNative;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import java.util.List;
import net.minecraft.network.BandwidthDebugMonitor;
import net.minecraft.network.Varint21FrameDecoder;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Varint21FrameDecoder.class)
public abstract class Varint21FrameDecoderMixin {
    @Shadow
    @Final
    private BandwidthDebugMonitor monitor;

    @Inject(
        method = "decode(Lio/netty/channel/ChannelHandlerContext;Lio/netty/buffer/ByteBuf;Ljava/util/List;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$decodeFrameNative(
        ChannelHandlerContext ctx,
        ByteBuf in,
        List<Object> out,
        CallbackInfo ci
    ) {
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.NETWORK_CODEC)) {
            return;
        }
        NetworkNative api = NetworkNative.global();
        if (api == null) {
            return;
        }
        api.tryDecodeVarint21Frame(in, this.monitor, out);
        ci.cancel();
    }
}
