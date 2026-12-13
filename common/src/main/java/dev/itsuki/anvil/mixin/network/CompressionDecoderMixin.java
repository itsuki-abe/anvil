package dev.itsuki.anvil.mixin.network;

import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.network.NetworkNative;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import java.util.List;
import net.minecraft.network.CompressionDecoder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CompressionDecoder.class)
public abstract class CompressionDecoderMixin {
    @Shadow
    private int threshold;

    @Shadow
    private boolean validateDecompressed;

    @Inject(
        method = "decode(Lio/netty/channel/ChannelHandlerContext;Lio/netty/buffer/ByteBuf;Ljava/util/List;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$decodeNative(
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
        if (api.decodeCompressedPacket(ctx, in, this.threshold, this.validateDecompressed, out)) {
            ci.cancel();
        }
    }
}
