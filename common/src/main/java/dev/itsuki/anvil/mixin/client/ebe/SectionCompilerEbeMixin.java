package dev.itsuki.anvil.mixin.client.ebe;

import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import dev.itsuki.anvil.client.ebe.AnvilEbeBakedMeshEmitter;
import dev.itsuki.anvil.client.ebe.AnvilEbeController;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SectionCompiler.class)
public abstract class SectionCompilerEbeMixin {
    @Unique
    private static final ThreadLocal<CompileState> ANVIL_EBE_COMPILE_STATE = new ThreadLocal<>();

    @Unique
    private static final class CompileState {
        final SectionPos sectionPos;
        final RenderSectionRegion region;
        final SectionBufferBuilderPack pack;
        final List<BlockEntity> staticCandidates = new ArrayList<>();
        SectionBufferBuilder solidBuilder;
        boolean emitted;
        int depth = 1;

        CompileState(SectionPos sectionPos, RenderSectionRegion region, SectionBufferBuilderPack pack) {
            this.sectionPos = sectionPos;
            this.region = region;
            this.pack = pack;
        }
    }

    @Unique
    private static void anvil$beginCompileState(
        SectionPos sectionPos,
        RenderSectionRegion region,
        SectionBufferBuilderPack builders
    ) {
        CompileState existing = ANVIL_EBE_COMPILE_STATE.get();
        if (existing != null) {
            existing.depth++;
            return;
        }
        if (AnvilEbeController.isActive()) {
            AnvilEbeBakedMeshEmitter.invalidateSection(sectionPos.asLong());
            ANVIL_EBE_COMPILE_STATE.set(new CompileState(sectionPos, region, builders));
        } else {
            ANVIL_EBE_COMPILE_STATE.remove();
        }
    }

    @Unique
    private static void anvil$finishCompileState(CallbackInfoReturnable<SectionCompiler.Results> cir) {
        CompileState state = ANVIL_EBE_COMPILE_STATE.get();
        if (state == null) {
            return;
        }
        state.depth--;
        if (state.depth > 0) {
            return;
        }
        ANVIL_EBE_COMPILE_STATE.remove();
        if (!state.emitted && !state.staticCandidates.isEmpty()) {
            SectionBufferBuilder solidBuilder = new SectionBufferBuilder(
                state.pack.buffer(ChunkSectionLayer.SOLID),
                PrimitiveTopology.QUADS,
                ChunkSectionLayer.SOLID
            );
            int emittedCount = anvil$emitCandidates(state, solidBuilder);
            if (emittedCount > 0) {
                MeshData meshData = solidBuilder.build();
                if (meshData != null) {
                    SectionCompiler.Results results = cir.getReturnValue();
                    if (results != null) {
                        results.renderedLayers.put(ChunkSectionLayer.SOLID, meshData);
                    }
                }
            }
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
        anvil$beginCompileState(sectionPos, region, builders);
    }

    @Inject(
        method = "getOrBeginLayer(Ljava/util/Map;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;)Lcom/mojang/blaze3d/vertex/SectionBufferBuilder;",
        at = @At("RETURN")
    )
    private void anvil$ebeCaptureSolidBuilder(
        Map<ChunkSectionLayer, SectionBufferBuilder> layerBuilders,
        SectionBufferBuilderPack pack,
        ChunkSectionLayer layer,
        CallbackInfoReturnable<SectionBufferBuilder> cir
    ) {
        if (layer == ChunkSectionLayer.SOLID) {
            CompileState state = ANVIL_EBE_COMPILE_STATE.get();
            if (state != null) {
                state.solidBuilder = cir.getReturnValue();
            }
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
            target = "Lcom/mojang/blaze3d/vertex/SectionBufferBuilder;build()Lcom/mojang/blaze3d/vertex/MeshData;"
        ),
        require = 0
    )
    private MeshData anvil$ebeEmitBeforeSolidBuild(SectionBufferBuilder builder) {
        CompileState state = ANVIL_EBE_COMPILE_STATE.get();
        if (state != null && !state.emitted && builder == state.solidBuilder && !state.staticCandidates.isEmpty()) {
            anvil$emitCandidates(state, builder);
            state.emitted = true;
        }
        return builder.build();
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
        anvil$finishCompileState(cir);
    }

    @Inject(
        method = "compile(Lnet/minecraft/core/SectionPos;Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;Ljava/util/List;)Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;",
        at = @At("HEAD"),
        remap = false,
        require = 0
    )
    private void anvil$ebeBeginCompileNeoForge(
        SectionPos sectionPos,
        RenderSectionRegion region,
        VertexSorting vertexSorting,
        SectionBufferBuilderPack builders,
        List<?> additionalRenderers,
        CallbackInfoReturnable<SectionCompiler.Results> cir
    ) {
        anvil$beginCompileState(sectionPos, region, builders);
    }

    @Redirect(
        method = "compile(Lnet/minecraft/core/SectionPos;Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;Ljava/util/List;)Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;",
        at = @At(
            value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/SectionBufferBuilder;build()Lcom/mojang/blaze3d/vertex/MeshData;"
        ),
        remap = false,
        require = 0
    )
    private MeshData anvil$ebeEmitBeforeSolidBuildNeoForge(SectionBufferBuilder builder) {
        return anvil$ebeEmitBeforeSolidBuild(builder);
    }

    @Inject(
        method = "compile(Lnet/minecraft/core/SectionPos;Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;Ljava/util/List;)Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;",
        at = @At("RETURN"),
        remap = false,
        require = 0
    )
    private void anvil$ebeEndCompileNeoForge(
        SectionPos sectionPos,
        RenderSectionRegion region,
        VertexSorting vertexSorting,
        SectionBufferBuilderPack builders,
        List<?> additionalRenderers,
        CallbackInfoReturnable<SectionCompiler.Results> cir
    ) {
        anvil$finishCompileState(cir);
    }

    @Unique
    private static int anvil$emitCandidates(CompileState state, SectionBufferBuilder solidBuilder) {
        if (!AnvilEbeController.isActive()) {
            return 0;
        }
        int count = 0;
        for (BlockEntity be : state.staticCandidates) {
            if (AnvilEbeController.isCurrentlyStatic(be) && !AnvilEbeController.isInDynamicHandoff(be.getBlockPos())) {
                if (AnvilEbeBakedMeshEmitter.emitBlockEntityIntoSection(state.sectionPos, state.region, solidBuilder, be)) {
                    count++;
                }
            }
        }
        return count;
    }
}
