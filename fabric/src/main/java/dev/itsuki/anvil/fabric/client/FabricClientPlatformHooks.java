package dev.itsuki.anvil.fabric.client;

import dev.itsuki.anvil.client.chunkrender.ChunkRenderLayouts;
import dev.itsuki.anvil.client.platform.VanillaClientPlatformHooks;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.fabricmc.fabric.api.client.renderer.v1.Renderer;
import net.fabricmc.fabric.api.client.rendering.v1.BlockColorRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.BlockTintsFactory;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

public final class FabricClientPlatformHooks extends VanillaClientPlatformHooks {
    private static volatile int cachedIndigoState = -1;

    public FabricClientPlatformHooks() {}

    private static boolean isIndigoDefaultHybrid() {
        int st = cachedIndigoState;
        if (st >= 0) {
            return st == 1;
        }
        boolean active = detectIndigoDefaultHybrid();
        cachedIndigoState = active ? 1 : 0;
        return active;
    }

    private static boolean detectIndigoDefaultHybrid() {
        try {
            Renderer renderer = Renderer.get();
            if (renderer == null
                || !"net.fabricmc.fabric.impl.client.indigo.renderer.IndigoRenderer".equals(renderer.getClass().getName())) {
                return false;
            }
            Class<?> indigoCls = Class.forName("net.fabricmc.fabric.impl.client.indigo.Indigo");
            Object aoMode = indigoCls.getField("AMBIENT_OCCLUSION_MODE").get(null);
            if (!(aoMode instanceof Enum<?> aoEnum) || !"HYBRID".equals(aoEnum.name())) {
                return false;
            }
            boolean fixOffset = indigoCls.getField("FIX_SMOOTH_LIGHTING_OFFSET").getBoolean(null);
            boolean fixMean = indigoCls.getField("FIX_MEAN_LIGHT_CALCULATION").getBoolean(null);
            boolean fixExt = indigoCls.getField("FIX_EXTERIOR_VERTEX_LIGHTING").getBoolean(null);
            boolean fixLum = indigoCls.getField("FIX_LUMINOUS_AO_SHADE").getBoolean(null);
            return fixOffset && fixMean && fixExt && !fixLum;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public int activeTerrainLighterMode() {
        return isIndigoDefaultHybrid()
            ? ChunkRenderLayouts.ANVIL_MESH_LIGHTER_FABRIC_INDIGO
            : ChunkRenderLayouts.ANVIL_MESH_LIGHTER_VANILLA;
    }

    @Override
    public boolean resolveBlockUseAo(boolean globalAo, BlockStateModelPart firstPart, int selfLightEmission) {
        if (isIndigoDefaultHybrid()) {
            return globalAo && selfLightEmission == 0;
        }
        return super.resolveBlockUseAo(globalAo, firstPart, selfLightEmission);
    }

    @Override
    public boolean resolvePartUseAo(boolean blockUseAo, BlockStateModelPart part, int selfLightEmission) {
        if (isIndigoDefaultHybrid()) {
            return blockUseAo && part.useAmbientOcclusion();
        }
        return super.resolvePartUseAo(blockUseAo, part, selfLightEmission);
    }

    @Override
    public int resolveDynamicBlockTint(BlockState state, BlockAndTintGetter region, BlockPos pos, int tintIndex) {
        BlockTintsFactory factory = BlockColorRegistry.getFactory(state);
        if (factory == null) {
            return -1;
        }
        IntArrayList values = new IntArrayList(2);
        factory.collect(state, region, pos, values);
        return tintIndex >= 0 && tintIndex < values.size() ? values.getInt(tintIndex) : -1;
    }
}
