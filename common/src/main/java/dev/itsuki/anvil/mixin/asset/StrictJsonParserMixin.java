package dev.itsuki.anvil.mixin.asset;

import com.google.gson.JsonElement;
import dev.itsuki.anvil.asset.AnvilAssetParser;
import java.io.Reader;
import net.minecraft.util.StrictJsonParser;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(StrictJsonParser.class)
public abstract class StrictJsonParserMixin {
    @Inject(
        method = "parse(Ljava/io/Reader;)Lcom/google/gson/JsonElement;",
        at = @At("HEAD"),
        cancellable = true
    )
    private static void anvilParseReader(Reader reader, CallbackInfoReturnable<JsonElement> cir) {
        JsonElement result = AnvilAssetParser.tryParseHookedReader(reader);
        if (result != null) {
            cir.setReturnValue(result);
        }
    }

    @Inject(
        method = "parse(Ljava/lang/String;)Lcom/google/gson/JsonElement;",
        at = @At("HEAD"),
        cancellable = true
    )
    private static void anvilParseString(String json, CallbackInfoReturnable<JsonElement> cir) {
        JsonElement result = AnvilAssetParser.tryParseHookedString(json);
        if (result != null) {
            cir.setReturnValue(result);
        }
    }
}
