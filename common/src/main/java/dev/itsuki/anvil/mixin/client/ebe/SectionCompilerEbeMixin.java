package dev.itsuki.anvil.mixin.client.ebe;

import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import com.mojang.blaze3d.vertex.VertexSorting;
import dev.itsuki.anvil.client.ebe.AnvilEbeBakedMeshEmitter;
import dev.itsuki.anvil.client.ebe.AnvilEbeController;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SectionCompiler.class)
public abstract class SectionCompilerEbeMixin {
    @Shadow
    private SectionBufferBuilder getOrBeginLayer(
        Map<ChunkSectionLayer, SectionBufferBuilder> builders,
        SectionBufferBuilderPack pack,
        ChunkSectionLayer layer
    ) {
        throw new AssertionError();
    }

    @Unique
    private static final ThreadLocal<CompileState> ANVIL_EBE_COMPILE_STATE = new ThreadLocal<>();

    @Unique
    private static final class CompileState {
        final SectionPos sectionPos;
        final RenderSectionRegion region;
        final SectionBufferBuilderPack pack;
        final List<BlockEntity> staticCandidates = new ArrayList<>();

        CompileState(SectionPos sectionPos, RenderSectionRegion region, SectionBufferBuilderPack pack) {
            this.sectionPos = sectionPos;
            this.region = region;
            this.pack = pack;
        }
    }

    @Inject(
        method = "compile(Lnet/minecraft/core/SectionPos;Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;)Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;",
        at = @At("HEAD")
    )
    private void anvil$ebeBeginCompile(
        SectionPos sectionPos,
        RenderSectionRegion region,
        VertexSorting vertexSorting,
        SectionBufferBuilderPack builders,
        CallbackInfoReturnable<SectionCompiler.Results> cir
    ) {
        if (AnvilEbeController.isActive()) {
            AnvilEbeBakedMeshEmitter.invalidateSection(sectionPos.asLong());
            ANVIL_EBE_COMPILE_STATE.set(new CompileState(sectionPos, region, builders));
        } else {
            ANVIL_EBE_COMPILE_STATE.remove();
        }
    }

    @Inject(
        method = "handleBlockEntity(Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;Lnet/minecraft/world/level/block/entity/BlockEntity;)V",
        at = @At("HEAD")
    )
    private <E extends BlockEntity> void anvil$ebeCollectBlockEntity(
        SectionCompiler.Results results,
        E blockEntity,
        CallbackInfo ci
    ) {
        CompileState state = ANVIL_EBE_COMPILE_STATE.get();
        if (state != null && AnvilEbeController.isStaticCandidate(blockEntity)) {
            state.staticCandidates.add(blockEntity);
        }
    }

    @Redirect(
        method = "compile(Lnet/minecraft/core/SectionPos;Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;)Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;",
        at = @At(
            value = "INVOKE",
            target = "Ljava/util/Map;entrySet()Ljava/util/Set;"
        )
    )
    private Set<Map.Entry<ChunkSectionLayer, SectionBufferBuilder>> anvil$ebeEmitBakedQuads(
        Map<ChunkSectionLayer, SectionBufferBuilder> layerBuilders
    ) {
        CompileState state = ANVIL_EBE_COMPILE_STATE.get();
        if (state != null && !state.staticCandidates.isEmpty()) {
            SectionBufferBuilder solidBuilder = null;
            for (BlockEntity be : state.staticCandidates) {
                if (AnvilEbeController.isCurrentlyStatic(be) && !AnvilEbeController.isInDynamicHandoff(be.getBlockPos())) {
                    if (solidBuilder == null) {
                        solidBuilder = this.getOrBeginLayer(layerBuilders, state.pack, ChunkSectionLayer.SOLID);
                    }
                    AnvilEbeBakedMeshEmitter.emitBlockEntityIntoSection(state.sectionPos, state.region, solidBuilder, be);
                }
            }
        }
        return layerBuilders.entrySet();
    }

    @Inject(
        method = "compile(Lnet/minecraft/core/SectionPos;Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;)Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;",
        at = @At("RETURN")
    )
    private void anvil$ebeEndCompile(
        SectionPos sectionPos,
        RenderSectionRegion region,
        VertexSorting vertexSorting,
        SectionBufferBuilderPack builders,
        CallbackInfoReturnable<SectionCompiler.Results> cir
    ) {
        ANVIL_EBE_COMPILE_STATE.remove();
    }
}
