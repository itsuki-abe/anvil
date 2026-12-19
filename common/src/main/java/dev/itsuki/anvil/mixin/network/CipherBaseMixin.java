package dev.itsuki.anvil.mixin.network;

import dev.itsuki.anvil.network.AnvilPacketCipher;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import javax.crypto.Cipher;
import javax.crypto.ShortBufferException;
import net.minecraft.network.CipherBase;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(CipherBase.class)
public abstract class CipherBaseMixin {
    @Shadow
    @Final
    private Cipher cipher;

    @Inject(
        method = "encipher(Lio/netty/buffer/ByteBuf;Lio/netty/buffer/ByteBuf;)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$encipherZeroCopy(ByteBuf in, ByteBuf out, CallbackInfo ci) throws ShortBufferException {
        if (!AnvilPacketCipher.isFastPathEnabled()) {
            return;
        }
        if (AnvilPacketCipher.tryEncipher(this.cipher, in, out)) {
            ci.cancel();
        }
    }

    @Inject(
        method = "decipher(Lio/netty/channel/ChannelHandlerContext;Lio/netty/buffer/ByteBuf;)Lio/netty/buffer/ByteBuf;",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$decipherZeroCopy(
        ChannelHandlerContext ctx,
        ByteBuf in,
        CallbackInfoReturnable<ByteBuf> cir
    ) throws ShortBufferException {
        if (!AnvilPacketCipher.isFastPathEnabled()) {
            return;
        }
        ByteBuf out = AnvilPacketCipher.tryDecipher(this.cipher, ctx, in);
        if (out != null) {
            cir.setReturnValue(out);
        }
    }
}
