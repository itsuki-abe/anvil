package dev.itsuki.anvil.mixin.client.chunkrender;

import com.mojang.blaze3d.vertex.VertexSorting;
import dev.itsuki.anvil.client.chunkrender.AnvilTerrainMesher;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.util.List;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SectionCompiler.class)
public abstract class SectionCompilerMixin {
    @Shadow
    @Final
    private boolean ambientOcclusion;

    @Shadow
    @Final
    private boolean cutoutLeaves;

    @Shadow
    @Final
    private BlockStateModelSet blockModelSet;

    @Shadow
    @Final
    private FluidStateModelSet fluidModelSet;

    @Shadow
    @Final
    private BlockColors blockColors;

    @Inject(
        method = "compile(Lnet/minecraft/core/SectionPos;Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;)Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;",
        at = @At("HEAD"),
        cancellable = true
    )
    private void anvil$compileVanilla(
        SectionPos sectionPos,
        RenderSectionRegion region,
        VertexSorting vertexSorting,
        SectionBufferBuilderPack builders,
        CallbackInfoReturnable<SectionCompiler.Results> cir
    ) {
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CHUNK_RENDER)) {
            return;
        }
        SectionCompiler.Results res = AnvilTerrainMesher.tryCompileSection(
            this.ambientOcclusion,
            this.cutoutLeaves,
            this.blockModelSet,
            this.fluidModelSet,
            this.blockColors,
            sectionPos,
            region,
            vertexSorting,
            builders,
            List.of()
        );
        if (res != null) {
            cir.setReturnValue(res);
        }
    }

    @Inject(
        method = "compile(Lnet/minecraft/core/SectionPos;Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;Ljava/util/List;)Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;",
        at = @At("HEAD"),
        cancellable = true,
        require = 0
    )
    private void anvil$compileNeoForge(
        SectionPos sectionPos,
        RenderSectionRegion region,
        VertexSorting vertexSorting,
        SectionBufferBuilderPack builders,
        List<?> additionalRenderers,
        CallbackInfoReturnable<SectionCompiler.Results> cir
    ) {
        if (!ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CHUNK_RENDER)) {
            return;
        }
        SectionCompiler.Results res = AnvilTerrainMesher.tryCompileSection(
            this.ambientOcclusion,
            this.cutoutLeaves,
            this.blockModelSet,
            this.fluidModelSet,
            this.blockColors,
            sectionPos,
            region,
            vertexSorting,
            builders,
            additionalRenderers
        );
        if (res != null) {
            cir.setReturnValue(res);
        }
    }
}
