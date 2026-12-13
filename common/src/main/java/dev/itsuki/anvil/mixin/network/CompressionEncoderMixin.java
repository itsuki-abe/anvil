package dev.itsuki.anvil.mixin.network;

import dev.itsuki.anvil.AnvilBootstrap;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.network.AnvilChannelCompressor;
import dev.itsuki.anvil.network.NetworkNative;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToByteEncoder;
import net.minecraft.network.CompressionEncoder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CompressionEncoder.class)
public abstract class CompressionEncoderMixin extends MessageToByteEncoder<ByteBuf> {
    @Shadow
    private int threshold;

    @Unique
    private AnvilChannelCompressor anvil$compressor;

    @Inject(
        method = "encode(Lio/netty/channel/ChannelHandlerContext;Lio/netty/buffer/ByteBuf;Lio/netty/buffer/ByteBuf;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$encodeNative(ChannelHandlerContext ctx, ByteBuf uncompressed, ByteBuf out, CallbackInfo ci) {
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.NETWORK_CODEC)) {
            return;
        }
        long engineAddr = AnvilBootstrap.engineHandle();
        NetworkNative api = NetworkNative.global();
        if (engineAddr == 0L || api == null) {
            return;
        }
        AnvilChannelCompressor compressor = this.anvil$compressor;
        if (compressor == null) {
            compressor = new AnvilChannelCompressor();
            this.anvil$compressor = compressor;
        }
        if (compressor.encode(api, engineAddr, uncompressed, this.threshold, out)) {
            ci.cancel();
        }
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) throws Exception {
        AnvilChannelCompressor compressor = this.anvil$compressor;
        if (compressor != null) {
            compressor.releaseChannelResources();
        }
        super.handlerRemoved(ctx);
    }
}
