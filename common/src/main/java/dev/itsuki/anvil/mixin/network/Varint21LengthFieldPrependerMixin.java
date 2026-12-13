package dev.itsuki.anvil.mixin.network;

import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.network.NetworkNative;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.Varint21LengthFieldPrepender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Varint21LengthFieldPrepender.class)
public abstract class Varint21LengthFieldPrependerMixin {
    @Inject(
        method = "encode(Lio/netty/channel/ChannelHandlerContext;Lio/netty/buffer/ByteBuf;Lio/netty/buffer/ByteBuf;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$prependFrameNative(
        ChannelHandlerContext ctx,
        ByteBuf msg,
        ByteBuf out,
        CallbackInfo ci
    ) {
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.NETWORK_CODEC)) {
            return;
        }
        NetworkNative api = NetworkNative.global();
        if (api == null) {
            return;
        }
        api.prependVarint21Frame(msg, out);
        ci.cancel();
    }
}
