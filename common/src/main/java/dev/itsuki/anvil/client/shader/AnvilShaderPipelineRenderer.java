package dev.itsuki.anvil.client.shader;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.ShaderSource;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.util.ShaderCompileException;
import dev.itsuki.anvil.client.shader.AnvilCompiledShaderpack.PreprocessedStage;
import dev.itsuki.anvil.client.shader.AnvilShaderProgramLayoutV4Snapshot.ReflectedUniformVar;
import dev.itsuki.anvil.client.shader.AnvilShaderpackLoader.PreprocessOutcomeV4;
import dev.itsuki.anvil.client.shader.ir.CompiledShaderGraph;
import dev.itsuki.anvil.client.shader.ir.ExternalTextureDesc;
import dev.itsuki.anvil.client.shader.ir.PostPassDesc;
import dev.itsuki.anvil.client.shader.ir.ResolutionScale;
import dev.itsuki.anvil.client.shader.ir.ShadowPassDesc;
import dev.itsuki.anvil.client.shader.ir.TargetDesc;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.MappableRingBuffer;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.joml.Vector4fc;

public final class AnvilShaderPipelineRenderer implements AutoCloseable {
    static final int COLOR_SLOT_COUNT = 16;
    static final int SHADOW_COLOR_SLOT_COUNT = 2;
    static final int NOISE_TEXTURE_SIZE = 256;
    private static final long NOISE_TEXTURE_SEED = 0x51A7E290F0B1C3D5L;

    private static final int TEXTURE_USAGE_ALL = 15;
    private static final int UBO_RING_USAGE = 130;
    private static final int MIN_SHADOW_RES = 256;
    private static final int MAX_SHADOW_RES = 2048;
    private static final int DEFAULT_SHADOW_RES = 1024;
    private static final float DEFAULT_SHADOW_DIST = 128.0f;
    private static final float DEFAULT_SUN_PATH_ROT = -35.0f;
    private static final float DEFAULT_SHADOW_BIAS = 0.0025f;
    private static final Identifier BLOCK_ATLAS_ID = Identifier.withDefaultNamespace("textures/atlas/blocks.png");
    private static final int CHUNK_SECTION_STD140_BYTES = 32;
    private static final Vector4fc ZERO_COLOR = new Vector4f(0.0f, 0.0f, 0.0f, 0.0f);
    private static final Vector4fc BLACK_OPAQUE = new Vector4f(0.0f, 0.0f, 0.0f, 1.0f);
    private static final Vector4fc DEFAULT_NORMAL_COLOR = new Vector4f(0.5f, 0.5f, 1.0f, 1.0f);
    private static final ChunkSectionLayer[] SHADOW_CASTER_LAYERS = new ChunkSectionLayer[] {
        ChunkSectionLayer.SOLID,
        ChunkSectionLayer.CUTOUT
    };

    private static final LongAdder GPU_SHADED_FRAMES = new LongAdder();
    private static final LongAdder GPU_SHADOW_PASSES = new LongAdder();
    private static final LongAdder GPU_COMPOSITE_PASSES = new LongAdder();
    private static final LongAdder GPU_FINAL_PASSES = new LongAdder();
    private static volatile int lastFrameShadowCandidates;
    private static volatile int lastFrameShadowCasters;

    private record CompiledPassProgram(
        String name,
        RenderPassLayout passLayout,
        CompiledRenderPipeline pipeline,
        AnvilShaderProgramLayoutV4Snapshot packLayout,
        Set<String> samplerUniforms,
        boolean usesPackUniforms,
        int[] targetSlots,
        boolean usesBuiltins,
        boolean deferBankFlip,
        int[] flipSlotsAfterPass
    ) implements AutoCloseable {
        CompiledPassProgram(
            String name,
            RenderPassLayout passLayout,
            CompiledRenderPipeline pipeline,
            AnvilShaderProgramLayoutV4Snapshot packLayout,
            Set<String> samplerUniforms,
            boolean usesPackUniforms,
            int[] targetSlots,
            boolean usesBuiltins
        ) {
            this(name, passLayout, pipeline, packLayout, samplerUniforms, usesPackUniforms, targetSlots, usesBuiltins, false, targetSlots);
        }
        CompiledPassProgram(
            String name,
            RenderPassLayout passLayout,
            CompiledRenderPipeline pipeline,
            AnvilShaderProgramLayoutV4Snapshot packLayout,
            Set<String> samplerUniforms,
            boolean usesPackUniforms,
            int[] targetSlots
        ) {
            this(name, passLayout, pipeline, packLayout, samplerUniforms, usesPackUniforms, targetSlots, true, false, targetSlots);
        }
        @Override
        public void close() {
            if (!pipeline.isClosed()) {
                pipeline.close();
            }
        }
    }

    private record ShadowDrawGroupKey(GpuBuffer vertexBuffer, GpuBuffer indexBuffer, IndexType indexType) {}

    private static final class ShadowDrawGroup {
        final GpuBufferSlice vertexSlice;
        final GpuBuffer indexBuffer;
        final IndexType indexType;
        final List<RenderPass.Draw<GpuBufferSlice[]>> draws = new ArrayList<>();

        ShadowDrawGroup(GpuBufferSlice vertexSlice, GpuBuffer indexBuffer, IndexType indexType) {
            this.vertexSlice = vertexSlice;
            this.indexBuffer = indexBuffer;
            this.indexType = indexType;
        }
    }

    private final int shadowResolution;
    private final float shadowDistance;
    private final float sunPathRotationDegrees;
    private final int uboAlignment;
    private final int builtinsAlignedStride;
    private final GpuFormat[] colorFormats;
    private final ResolutionScale[] targetScales = new ResolutionScale[COLOR_SLOT_COUNT];
    private final boolean[] doubleBufferSlots = new boolean[COLOR_SLOT_COUNT];
    private int activeColorSlotMask = 1;

    private final CompiledPassProgram shadowProgram;
    private final List<CompiledPassProgram> compositePrograms;
    private final CompiledPassProgram finalProgram;

    private GpuTexture shadowDepthTexture;
    private GpuTextureView shadowDepthView;
    private final GpuTexture[] shadowColorTextures = new GpuTexture[SHADOW_COLOR_SLOT_COUNT];
    private final GpuTextureView[] shadowColorViews = new GpuTextureView[SHADOW_COLOR_SLOT_COUNT];
    private GpuTexture fallbackBlackTexture;
    private GpuTextureView fallbackBlackView;
    private GpuTexture noiseTexture;
    private GpuTextureView noiseTextureView;
    private final Map<String, GpuTexture> customTextures = new LinkedHashMap<>();
    private final Map<String, GpuTextureView> customTextureViews = new LinkedHashMap<>();

    private int colorWidth;
    private int colorHeight;
    private final GpuTexture[] colorBankA = new GpuTexture[COLOR_SLOT_COUNT];
    private final GpuTextureView[] colorViewA = new GpuTextureView[COLOR_SLOT_COUNT];
    private final GpuTexture[] colorBankB = new GpuTexture[COLOR_SLOT_COUNT];
    private final GpuTextureView[] colorViewB = new GpuTextureView[COLOR_SLOT_COUNT];
    private final int[] readBank = new int[COLOR_SLOT_COUNT];

    private int frameCounter;
    private float smoothedWetness;
    private long lastLevelClock = -1L;

    private final MappableRingBuffer passUniformRing;
    private MappableRingBuffer shadowSectionRing;
    private int shadowSectionCapacity;

    private SectionRenderDispatcher.RenderSection[] candSections = new SectionRenderDispatcher.RenderSection[256];
    private double[] candMinX = new double[256];
    private double[] candMinY = new double[256];
    private double[] candMinZ = new double[256];
    private double[] candMaxX = new double[256];
    private double[] candMaxY = new double[256];
    private double[] candMaxZ = new double[256];
    private byte[] casterFlags = new byte[256];
    private final float[] shadowPlanes12 = new float[48];

    private final Matrix4f fullscreenOrthoProj = new Matrix4f(
        2.0f, 0.0f, 0.0f, 0.0f,
        0.0f, 2.0f, 0.0f, 0.0f,
        0.0f, 0.0f, 1.0f, 0.0f,
        -1.0f, -1.0f, 0.0f, 1.0f
    );
    private final Matrix4f identityMat = new Matrix4f();
    private final Matrix4f gbufferModelView = new Matrix4f();
    private final Matrix4f gbufferModelViewInv = new Matrix4f();
    private final Matrix4f gbufferProj = new Matrix4f();
    private final Matrix4f gbufferProjInv = new Matrix4f();
    private final Matrix4f shadowModelView = new Matrix4f();
    private final Matrix4f shadowModelViewInv = new Matrix4f();
    private final Matrix4f shadowProjectionDevice = new Matrix4f();
    private final Matrix4f shadowProjectionZ01 = new Matrix4f();
    private final Matrix4f shadowProjectionZ01Inv = new Matrix4f();
    private final Matrix4f shadowDeviceMvp = new Matrix4f();
    private final Matrix4f shadowMvpZ01 = new Matrix4f();
    private final Vector3f sunWorldDir = new Vector3f();
    private final Vector3f sunViewPos = new Vector3f();
    private final Vector3f upViewPos = new Vector3f();

    private boolean closed;

    private AnvilShaderPipelineRenderer(
        int shadowResolution,
        float shadowDistance,
        float sunPathRotationDegrees,
        int uboAlignment,
        GpuFormat[] colorFormats,
        CompiledPassProgram shadowProgram,
        List<CompiledPassProgram> compositePrograms,
        CompiledPassProgram finalProgram,
        GpuTexture shadowDepthTexture,
        GpuTextureView shadowDepthView,
        GpuTexture fallbackBlackTexture,
        GpuTextureView fallbackBlackView,
        GpuTexture noiseTexture,
        GpuTextureView noiseTextureView,
        MappableRingBuffer passUniformRing
    ) {
        this.shadowResolution = shadowResolution;
        this.shadowDistance = shadowDistance;
        this.sunPathRotationDegrees = sunPathRotationDegrees;
        this.uboAlignment = uboAlignment;
        this.colorFormats = colorFormats;
        Arrays.fill(this.targetScales, ResolutionScale.full());
        Arrays.fill(this.doubleBufferSlots, true);
        this.builtinsAlignedStride = alignUp(ShaderLayouts.ANVIL_IRIS_BUILTINS_STD140_BYTES, uboAlignment);
        this.shadowProgram = shadowProgram;
        this.compositePrograms = compositePrograms;
        this.finalProgram = finalProgram;
        this.shadowDepthTexture = shadowDepthTexture;
        this.shadowDepthView = shadowDepthView;
        this.fallbackBlackTexture = fallbackBlackTexture;
        this.fallbackBlackView = fallbackBlackView;
        this.noiseTexture = noiseTexture;
        this.noiseTextureView = noiseTextureView;
        this.passUniformRing = passUniformRing;
    }

    public static void resetGpuCounters() {
        GPU_SHADED_FRAMES.reset();
        GPU_SHADOW_PASSES.reset();
        GPU_COMPOSITE_PASSES.reset();
        GPU_FINAL_PASSES.reset();
        lastFrameShadowCandidates = 0;
        lastFrameShadowCasters = 0;
    }

    public static long shadedFramesRendered() {
        return GPU_SHADED_FRAMES.sum();
    }

    public static long shadowPassesExecuted() {
        return GPU_SHADOW_PASSES.sum();
    }

    public static long compositePassesExecuted() {
        return GPU_COMPOSITE_PASSES.sum();
    }

    public static long finalPassesExecuted() {
        return GPU_FINAL_PASSES.sum();
    }

    public static int lastFrameShadowCandidates() {
        return lastFrameShadowCandidates;
    }

    public static int lastFrameShadowCasters() {
        return lastFrameShadowCasters;
    }

    static GpuFormat parseGpuFormat(String raw) {
        if (raw == null || raw.isBlank()) {
            return GpuFormat.RGBA8_UNORM;
        }
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        return switch (norm) {
            case "RGBA8", "RGBA8_UNORM", "RGBA" -> GpuFormat.RGBA8_UNORM;
            case "RGBA8_SNORM" -> GpuFormat.RGBA8_SNORM;
            case "RGBA16", "RGBA16_UNORM" -> GpuFormat.RGBA16_UNORM;
            case "RGBA16_SNORM" -> GpuFormat.RGBA16_SNORM;
            case "RGBA16F", "RGBA16_FLOAT" -> GpuFormat.RGBA16_FLOAT;
            case "RGBA32F", "RGBA32_FLOAT" -> GpuFormat.RGBA32_FLOAT;
            case "RGB10_A2", "RGB10A2", "RGB10A2_UNORM" -> GpuFormat.RGB10A2_UNORM;
            case "R11F_G11F_B10F", "RG11B10F", "RG11B10_FLOAT" -> GpuFormat.RG11B10_FLOAT;
            case "R8", "R8_UNORM" -> GpuFormat.R8_UNORM;
            case "RG8", "RG8_UNORM" -> GpuFormat.RG8_UNORM;
            case "R16F", "R16_FLOAT" -> GpuFormat.R16_FLOAT;
            case "RG16F", "RG16_FLOAT" -> GpuFormat.RG16_FLOAT;
            case "R32F", "R32_FLOAT" -> GpuFormat.R32_FLOAT;
            case "RG32F", "RG32_FLOAT" -> GpuFormat.RG32_FLOAT;
            default -> GpuFormat.RGBA8_UNORM;
        };
    }

    static GpuFormat[] resolveColortexFormats(AnvilShaderpackSource source, Map<String, String> properties) {
        GpuFormat[] formats = new GpuFormat[COLOR_SLOT_COUNT];
        Arrays.fill(formats, GpuFormat.RGBA8_UNORM);
        Map<String, String> constants = source != null
            ? AnvilShaderOptionParser.parse(source).formatConstants()
            : Map.of();
        for (int i = 0; i < COLOR_SLOT_COUNT; i++) {
            String key = "colortex" + i + "Format";
            String val = properties != null ? properties.get(key) : null;
            if (val == null) {
                val = constants.get(key);
            }
            if (val != null) {
                formats[i] = parseGpuFormat(val);
            }
        }
        return formats;
    }

    static List<String> discoverPassStems(AnvilCompiledShaderpack pack) {
        List<String> stems = new ArrayList<>(48);
        addIfResolvedPair(pack, stems, "begin");
        for (int i = 1; i <= 7; i++) {
            addIfResolvedPair(pack, stems, "begin" + i);
        }
        addIfResolvedPair(pack, stems, "prepare");
        for (int i = 1; i <= 7; i++) {
            addIfResolvedPair(pack, stems, "prepare" + i);
        }
        addIfResolvedPair(pack, stems, "deferred");
        for (int i = 1; i <= 15; i++) {
            addIfResolvedPair(pack, stems, "deferred" + i);
        }
        addIfResolvedPair(pack, stems, "composite");
        for (int i = 1; i <= 15; i++) {
            addIfResolvedPair(pack, stems, "composite" + i);
        }
        return stems;
    }

    private static void addIfResolvedPair(AnvilCompiledShaderpack pack, List<String> out, String baseName) {
        String resolved = AnvilShaderPipelineController.resolveStageStem(pack, baseName);
        if (resolved != null) {
            out.add(resolved);
        }
    }

    static byte[] generateDeterministicNoiseRgba(int size) {
        byte[] bytes = new byte[size * size * 4];
        Random rng = new Random(NOISE_TEXTURE_SEED);
        rng.nextBytes(bytes);
        return bytes;
    }

    static AnvilShaderPipelineRenderer compile(
        AnvilShaderpackSource source,
        AnvilCompiledShaderpack pack
    ) throws ShaderCompileException {
        RenderSystem.assertOnRenderThread();
        GpuDevice device = RenderSystem.getDevice();
        int uboAlign = Math.max(256, device.getDeviceInfo().limits().minUniformOffsetAlignment());

        int shadowRes = resolveShadowResolution(pack);
        float shadowDist = resolveShadowDistance(pack);
        float sunRot = resolveSunPathRotation(pack);
        GpuFormat[] colorFormats = resolveColortexFormats(source, pack.properties());

        ShaderNative api = ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.SHADER_PIPELINE)
            ? ShaderNative.globalOrNull()
            : null;
        int faultMode = AnvilShaderpackLoader.faultMode();

        CompiledPassProgram shadowProg = null;
        List<CompiledPassProgram> composites = new ArrayList<>();
        CompiledPassProgram finalProg = null;
        GpuTexture shadowTex = null;
        GpuTextureView shadowView = null;
        GpuTexture blackTex = null;
        GpuTextureView blackView = null;
        GpuTexture noiseTex = null;
        GpuTextureView noiseView = null;
        MappableRingBuffer passRing = null;

        try {
            try {
                shadowProg = compileShadowProgram(source, pack, api, faultMode);
            } catch (Exception ignored) {
                shadowProg = null;
            }

            List<String> passStems = discoverPassStems(pack);
            for (String stem : passStems) {
                PreprocessedStage vsh = pack.stages().get(stem + ".vsh");
                PreprocessedStage fsh = pack.stages().get(stem + ".fsh");
                String slug = stem.substring(stem.lastIndexOf('/') + 1);
                int[] targets = resolveTargetSlots(fsh.directives());
                RenderPassLayout layout = buildPassLayout(slug, targets, colorFormats);
                composites.add(compileFullscreenProgram(
                    source,
                    slug,
                    vsh,
                    fsh,
                    api,
                    faultMode,
                    layout,
                    targets
                ));
            }

            String finalStem = AnvilShaderPipelineController.resolveStageStem(pack, "final");
            PreprocessedStage finalVsh = finalStem != null ? pack.stages().get(finalStem + ".vsh") : null;
            PreprocessedStage finalFsh = finalStem != null ? pack.stages().get(finalStem + ".fsh") : null;
            if (finalVsh != null && finalFsh != null) {
                finalProg = compileFullscreenProgram(
                    source,
                    "final",
                    finalVsh,
                    finalFsh,
                    api,
                    faultMode,
                    RenderPassLayouts.COLOR_ONLY,
                    new int[] { 0 }
                );
            }

            if (composites.isEmpty() && finalProg == null) {
                throw new ShaderCompileException("Pack defines no executable post pass");
            }

            shadowTex = device.createTexture(
                () -> "Anvil shadowtex0",
                TEXTURE_USAGE_ALL,
                GpuFormat.D32_FLOAT,
                shadowRes,
                shadowRes,
                1,
                1
            );
            shadowView = device.createTextureView(shadowTex);

            blackTex = device.createTexture(
                () -> "Anvil fallback black",
                TEXTURE_USAGE_ALL,
                GpuFormat.RGBA8_UNORM,
                1,
                1,
                1,
                1
            );
            blackView = device.createTextureView(blackTex);
            CommandEncoder initEncoder = device.createCommandEncoder();
            initEncoder.clearColorTexture(blackTex, BLACK_OPAQUE);

            noiseTex = device.createTexture(
                () -> "Anvil noisetex",
                TEXTURE_USAGE_ALL,
                GpuFormat.RGBA8_UNORM,
                NOISE_TEXTURE_SIZE,
                NOISE_TEXTURE_SIZE,
                1,
                1
            );
            noiseView = device.createTextureView(noiseTex);
            byte[] noiseBytes = generateDeterministicNoiseRgba(NOISE_TEXTURE_SIZE);
            ByteBuffer noiseBuf = ByteBuffer.allocateDirect(noiseBytes.length);
            noiseBuf.put(noiseBytes).flip();
            initEncoder.writeToTexture(noiseTex, noiseBuf, 0, 0, 0, NOISE_TEXTURE_SIZE, NOISE_TEXTURE_SIZE, 0);

            int builtinsStride = alignUp(ShaderLayouts.ANVIL_IRIS_BUILTINS_STD140_BYTES, uboAlign);
            int totalUboBytes = builtinsStride + packAlignedBytes(shadowProg, uboAlign);
            for (CompiledPassProgram cp : composites) {
                totalUboBytes += builtinsStride + packAlignedBytes(cp, uboAlign);
            }
            if (finalProg != null) {
                totalUboBytes += builtinsStride + packAlignedBytes(finalProg, uboAlign);
            }
            passRing = new MappableRingBuffer(() -> "Anvil Shaderpack UBOs", UBO_RING_USAGE, Math.max(uboAlign, totalUboBytes));

            AnvilShaderPipelineRenderer renderer = new AnvilShaderPipelineRenderer(
                shadowRes,
                shadowDist,
                sunRot,
                uboAlign,
                colorFormats,
                shadowProg,
                List.copyOf(composites),
                finalProg,
                shadowTex,
                shadowView,
                blackTex,
                blackView,
                noiseTex,
                noiseView,
                passRing
            );
            renderer.activeColorSlotMask = computeActiveColorSlotMask(composites, finalProg);
            renderer.initOptionalShadowColorAndCustomTextures(device, initEncoder, source, pack);
            return renderer;
        } catch (Throwable t) {
            if (passRing != null) {
                passRing.close();
            }
            if (noiseView != null) {
                noiseView.close();
            }
            if (noiseTex != null) {
                noiseTex.close();
            }
            if (blackView != null) {
                blackView.close();
            }
            if (blackTex != null) {
                blackTex.close();
            }
            if (shadowView != null) {
                shadowView.close();
            }
            if (shadowTex != null) {
                shadowTex.close();
            }
            if (finalProg != null) {
                finalProg.close();
            }
            for (CompiledPassProgram cp : composites) {
                cp.close();
            }
            if (shadowProg != null) {
                shadowProg.close();
            }
            if (t instanceof ShaderCompileException sce) {
                throw sce;
            }
            throw new ShaderCompileException("Shaderpack compilation error: " + t.getMessage());
        }
    }


    static AnvilShaderPipelineRenderer compileFromGraph(CompiledShaderGraph graph) throws ShaderCompileException {
        RenderSystem.assertOnRenderThread();
        GpuDevice device = RenderSystem.getDevice();
        int uboAlign = Math.max(256, device.getDeviceInfo().limits().minUniformOffsetAlignment());

        ShadowPassDesc shadowDesc = graph.shadowPass();
        int shadowRes = shadowDesc != null ? shadowDesc.resolution() : DEFAULT_SHADOW_RES;
        float shadowDist = shadowDesc != null ? shadowDesc.distance() : DEFAULT_SHADOW_DIST;
        float sunRot = shadowDesc != null ? shadowDesc.sunPathRotationDegrees() : DEFAULT_SUN_PATH_ROT;

        GpuFormat[] colorFormats = new GpuFormat[COLOR_SLOT_COUNT];
        Arrays.fill(colorFormats, GpuFormat.RGBA8_UNORM);
        ResolutionScale[] scales = new ResolutionScale[COLOR_SLOT_COUNT];
        Arrays.fill(scales, ResolutionScale.full());
        boolean[] doubleBuf = new boolean[COLOR_SLOT_COUNT];
        Set<Integer> neededDouble = graph.slotsNeedingDoubleBuffer();
        int slotMask = 1;
        for (TargetDesc t : graph.targets()) {
            int s = t.slot();
            colorFormats[s] = t.format().toGpuFormat();
            scales[s] = t.scale();
            doubleBuf[s] = neededDouble.contains(s);
            slotMask |= (1 << s);
        }

        CompiledPassProgram shadowProg = null;
        List<CompiledPassProgram> composites = new ArrayList<>();
        CompiledPassProgram finalProg = null;
        GpuTexture shadowTex = null;
        GpuTextureView shadowView = null;
        GpuTexture blackTex = null;
        GpuTextureView blackView = null;
        GpuTexture noiseTex = null;
        GpuTextureView noiseView = null;
        MappableRingBuffer passRing = null;

        try {
            if (shadowDesc != null && shadowDesc.enabled() && !shadowDesc.vertexSource().isBlank() && !shadowDesc.fragmentSource().isBlank()) {
                shadowProg = compileNativeShadowProgram(shadowDesc);
            }
            for (PostPassDesc p : graph.postPasses()) {
                int[] outs = p.outputTargetSlots().length > 0 ? p.outputTargetSlots() : new int[] { 0 };
                for (int s : outs) {
                    slotMask |= (1 << s);
                }
                RenderPassLayout layout = buildPassLayout(p.name(), outs, colorFormats);
                composites.add(compileNativeFullscreenProgram(p, layout, outs));
            }
            if (graph.finalPass() != null) {
                finalProg = compileNativeFullscreenProgram(graph.finalPass(), RenderPassLayouts.COLOR_ONLY, new int[] { 0 });
            }
            if (composites.isEmpty() && finalProg == null) {
                throw new ShaderCompileException("Native graph defines no executable pass");
            }

            shadowTex = device.createTexture(
                () -> "Anvil shadowtex0",
                TEXTURE_USAGE_ALL,
                GpuFormat.D32_FLOAT,
                shadowRes,
                shadowRes,
                1,
                1
            );
            shadowView = device.createTextureView(shadowTex);

            blackTex = device.createTexture(
                () -> "Anvil fallback black",
                TEXTURE_USAGE_ALL,
                GpuFormat.RGBA8_UNORM,
                1,
                1,
                1,
                1
            );
            blackView = device.createTextureView(blackTex);
            CommandEncoder initEncoder = device.createCommandEncoder();
            initEncoder.clearColorTexture(blackTex, BLACK_OPAQUE);

            noiseTex = device.createTexture(
                () -> "Anvil noisetex",
                TEXTURE_USAGE_ALL,
                GpuFormat.RGBA8_UNORM,
                NOISE_TEXTURE_SIZE,
                NOISE_TEXTURE_SIZE,
                1,
                1
            );
            noiseView = device.createTextureView(noiseTex);
            byte[] noiseBytes = generateDeterministicNoiseRgba(NOISE_TEXTURE_SIZE);
            ByteBuffer noiseBuf = ByteBuffer.allocateDirect(noiseBytes.length);
            noiseBuf.put(noiseBytes).flip();
            initEncoder.writeToTexture(noiseTex, noiseBuf, 0, 0, 0, NOISE_TEXTURE_SIZE, NOISE_TEXTURE_SIZE, 0);

            int builtinsStride = alignUp(ShaderLayouts.ANVIL_IRIS_BUILTINS_STD140_BYTES, uboAlign);
            int totalUboBytes = builtinsStride * (2 + composites.size());
            passRing = new MappableRingBuffer(() -> "Anvil Native Shader UBOs", UBO_RING_USAGE, Math.max(uboAlign, totalUboBytes));

            AnvilShaderPipelineRenderer renderer = new AnvilShaderPipelineRenderer(
                shadowRes,
                shadowDist,
                sunRot,
                uboAlign,
                colorFormats,
                shadowProg,
                List.copyOf(composites),
                finalProg,
                shadowTex,
                shadowView,
                blackTex,
                blackView,
                noiseTex,
                noiseView,
                passRing
            );
            renderer.activeColorSlotMask = slotMask;
            System.arraycopy(scales, 0, renderer.targetScales, 0, COLOR_SLOT_COUNT);
            System.arraycopy(doubleBuf, 0, renderer.doubleBufferSlots, 0, COLOR_SLOT_COUNT);
            renderer.initExternalTexturesFromGraph(device, initEncoder, graph);
            return renderer;
        } catch (Throwable t) {
            if (passRing != null) {
                passRing.close();
            }
            if (noiseView != null) {
                noiseView.close();
            }
            if (noiseTex != null) {
                noiseTex.close();
            }
            if (blackView != null) {
                blackView.close();
            }
            if (blackTex != null) {
                blackTex.close();
            }
            if (shadowView != null) {
                shadowView.close();
            }
            if (shadowTex != null) {
                shadowTex.close();
            }
            if (finalProg != null) {
                finalProg.close();
            }
            for (CompiledPassProgram cp : composites) {
                cp.close();
            }
            if (shadowProg != null) {
                shadowProg.close();
            }
            if (t instanceof ShaderCompileException sce) {
                throw sce;
            }
            throw new ShaderCompileException("Native shader graph compile error: " + t.getMessage());
        }
    }

    private static CompiledPassProgram compileNativeShadowProgram(ShadowPassDesc shadow) throws ShaderCompileException {
        Set<String> samplers = new LinkedHashSet<>();
        collectDeclaredSamplers(shadow.vertexSource(), samplers);
        collectDeclaredSamplers(shadow.fragmentSource(), samplers);
        boolean usesBuiltins = shadow.vertexSource().contains("AnvilIrisBuiltins") || shadow.fragmentSource().contains("AnvilIrisBuiltins");

        BindGroupLayout.Builder bgl = BindGroupLayout.builder();
        if (usesBuiltins) {
            bgl.withUniform("AnvilIrisBuiltins", UniformType.UNIFORM_BUFFER);
        }
        for (String s : samplers) {
            bgl.withUniform(s, UniformType.COMBINED_IMAGE_SAMPLER);
        }

        Identifier vshId = Identifier.fromNamespaceAndPath("anvil", "native_shader/shadow_vs");
        Identifier fshId = Identifier.fromNamespaceAndPath("anvil", "native_shader/shadow_fs");
        ShaderSource src = singlePairShaderSource(vshId, shadow.vertexSource(), fshId, shadow.fragmentSource());

        RenderPipeline pipeline = RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("anvil", "native_shader/shadow"))
            .withVertexShader(vshId)
            .withFragmentShader(fshId)
            .withBindGroupLayout(bgl.build())
            .withPrimitiveTopology(PrimitiveTopology.QUADS)
            .withCull(false)
            .withDepthStencilState(DepthStencilState.DEFAULT)
            .build();

        CompiledRenderPipeline compiled = RenderSystem.getPipelineBuilder()
            .compilePipeline(pipeline, RenderPassLayouts.DEPTH_ONLY.subpass(0), src)
            .finishCompile();
        if (compiled == null) {
            throw new ShaderCompileException("Failed to compile native shadow RenderPipeline");
        }
        return new CompiledPassProgram(
            "shadow",
            RenderPassLayouts.DEPTH_ONLY,
            compiled,
            null,
            Set.copyOf(samplers),
            false,
            new int[0],
            usesBuiltins
        );
    }

    private static CompiledPassProgram compileNativeFullscreenProgram(
        PostPassDesc pass,
        RenderPassLayout passLayout,
        int[] targetSlots
    ) throws ShaderCompileException {
        Set<String> samplers = new LinkedHashSet<>();
        collectDeclaredSamplers(pass.vertexSource(), samplers);
        collectDeclaredSamplers(pass.fragmentSource(), samplers);
        boolean usesBuiltins = pass.vertexSource().contains("AnvilIrisBuiltins") || pass.fragmentSource().contains("AnvilIrisBuiltins");

        BindGroupLayout.Builder bgl = BindGroupLayout.builder();
        if (usesBuiltins) {
            bgl.withUniform("AnvilIrisBuiltins", UniformType.UNIFORM_BUFFER);
        }
        for (String s : samplers) {
            bgl.withUniform(s, UniformType.COMBINED_IMAGE_SAMPLER);
        }

        String slug = pass.name().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        Identifier vshId = Identifier.fromNamespaceAndPath("anvil", "native_shader/" + slug + "_vs");
        Identifier fshId = Identifier.fromNamespaceAndPath("anvil", "native_shader/" + slug + "_fs");
        ShaderSource src = singlePairShaderSource(vshId, pass.vertexSource(), fshId, pass.fragmentSource());

        RenderPipeline pipeline = RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("anvil", "native_shader/" + slug))
            .withVertexShader(vshId)
            .withFragmentShader(fshId)
            .withBindGroupLayout(bgl.build())
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withCull(false)
            .withColorTargetStates(0, targetSlots.length - 1, () -> ColorTargetState.DEFAULT)
            .build();

        CompiledRenderPipeline compiled = RenderSystem.getPipelineBuilder()
            .compilePipeline(pipeline, passLayout.subpass(0), src)
            .finishCompile();
        if (compiled == null) {
            throw new ShaderCompileException("Failed to compile native pass " + pass.name());
        }
        return new CompiledPassProgram(
            pass.name(),
            passLayout,
            compiled,
            null,
            Set.copyOf(samplers),
            false,
            targetSlots,
            usesBuiltins,
            pass.deferBankFlip(),
            pass.flipSlotsAfterPass()
        );
    }

    private void initOptionalShadowColorAndCustomTextures(
        GpuDevice device,
        CommandEncoder encoder,
        AnvilShaderpackSource source,
        AnvilCompiledShaderpack pack
    ) {
        boolean needsShadowColor0 = referencesSampler("shadowcolor0");
        boolean needsShadowColor1 = referencesSampler("shadowcolor1");
        if (needsShadowColor0) {
            shadowColorTextures[0] = device.createTexture(
                () -> "Anvil shadowcolor0",
                TEXTURE_USAGE_ALL,
                GpuFormat.RGBA8_UNORM,
                shadowResolution,
                shadowResolution,
                1,
                1
            );
            shadowColorViews[0] = device.createTextureView(shadowColorTextures[0]);
            encoder.clearColorTexture(shadowColorTextures[0], ZERO_COLOR);
        }
        if (needsShadowColor1) {
            shadowColorTextures[1] = device.createTexture(
                () -> "Anvil shadowcolor1",
                TEXTURE_USAGE_ALL,
                GpuFormat.RGBA8_UNORM,
                shadowResolution,
                shadowResolution,
                1,
                1
            );
            shadowColorViews[1] = device.createTextureView(shadowColorTextures[1]);
            encoder.clearColorTexture(shadowColorTextures[1], ZERO_COLOR);
        }

        for (Map.Entry<String, String> entry : pack.properties().entrySet()) {
            String key = entry.getKey();
            if (!key.startsWith("texture.")) {
                continue;
            }
            int lastDot = key.lastIndexOf('.');
            if (lastDot < 0 || lastDot >= key.length() - 1) {
                continue;
            }
            String samplerName = key.substring(lastDot + 1).trim();
            if (samplerName.isEmpty() || customTextureViews.containsKey(samplerName)) {
                continue;
            }
            byte[] pngBytes = source.findTextureBytes(entry.getValue().trim());
            if (pngBytes == null || pngBytes.length == 0) {
                continue;
            }
            try (NativeImage img = NativeImage.read(pngBytes)) {
                int tw = img.getWidth();
                int th = img.getHeight();
                if (tw <= 0 || th <= 0) {
                    continue;
                }
                GpuTexture tex = device.createTexture(
                    () -> "Anvil custom " + samplerName,
                    TEXTURE_USAGE_ALL,
                    GpuFormat.RGBA8_UNORM,
                    tw,
                    th,
                    1,
                    1
                );
                GpuTextureView view = null;
                try {
                    view = device.createTextureView(tex);
                    int[] pixels = img.getPixelsABGR();
                    ByteBuffer buf = ByteBuffer.allocateDirect(pixels.length * 4).order(ByteOrder.nativeOrder());
                    buf.asIntBuffer().put(pixels);
                    encoder.writeToTexture(tex, buf, 0, 0, 0, tw, th, 0);
                    customTextures.put(samplerName, tex);
                    customTextureViews.put(samplerName, view);
                } catch (RuntimeException ex) {
                    if (view != null) {
                        view.close();
                    }
                    tex.close();
                    throw ex;
                }
            } catch (IOException | RuntimeException ignored) {
            }
        }
    }

    private void initExternalTexturesFromGraph(GpuDevice device, CommandEncoder encoder, CompiledShaderGraph graph) {
        if (graph == null || graph.externalTextures().isEmpty()) {
            return;
        }
        for (ExternalTextureDesc desc : graph.externalTextures()) {
            if (desc.kind() != ExternalTextureDesc.Kind.PNG_RESOURCE) {
                continue;
            }
            String samplerName = desc.uniformName();
            String resourcePath = desc.resourcePath();
            if (samplerName.isBlank() || resourcePath.isBlank() || customTextureViews.containsKey(samplerName)) {
                continue;
            }
            byte[] pngBytes = readExternalTextureBytes(resourcePath);
            if (pngBytes == null || pngBytes.length == 0) {
                continue;
            }
            try (NativeImage img = NativeImage.read(pngBytes)) {
                int tw = img.getWidth();
                int th = img.getHeight();
                if (tw <= 0 || th <= 0) {
                    continue;
                }
                GpuTexture tex = device.createTexture(
                    () -> "Anvil external " + samplerName,
                    TEXTURE_USAGE_ALL,
                    GpuFormat.RGBA8_UNORM,
                    tw,
                    th,
                    1,
                    1
                );
                GpuTextureView view = null;
                try {
                    view = device.createTextureView(tex);
                    int[] pixels = img.getPixelsABGR();
                    ByteBuffer buf = ByteBuffer.allocateDirect(pixels.length * 4).order(ByteOrder.nativeOrder());
                    buf.asIntBuffer().put(pixels);
                    encoder.writeToTexture(tex, buf, 0, 0, 0, tw, th, 0);
                    customTextures.put(samplerName, tex);
                    customTextureViews.put(samplerName, view);
                } catch (RuntimeException ex) {
                    if (view != null) {
                        view.close();
                    }
                    tex.close();
                    throw ex;
                }
            } catch (IOException | RuntimeException ignored) {
            }
        }
    }

    private static byte[] readExternalTextureBytes(String resourcePath) {
        try {
            java.nio.file.Path asPath = java.nio.file.Path.of(resourcePath);
            if (java.nio.file.Files.isRegularFile(asPath)) {
                return java.nio.file.Files.readAllBytes(asPath);
            }
        } catch (RuntimeException | IOException ignored) {
        }
        String cpPath = resourcePath.startsWith("/") ? resourcePath.substring(1) : resourcePath;
        try (java.io.InputStream in = AnvilShaderPipelineRenderer.class.getClassLoader().getResourceAsStream(cpPath)) {
            if (in != null) {
                return in.readAllBytes();
            }
        } catch (IOException ignored) {
        }
        return null;
    }

    private boolean referencesSampler(String samplerName) {
        if (shadowProgram != null && shadowProgram.samplerUniforms().contains(samplerName)) {
            return true;
        }
        for (CompiledPassProgram cp : compositePrograms) {
            if (cp.samplerUniforms().contains(samplerName)) {
                return true;
            }
        }
        return finalProgram != null && finalProgram.samplerUniforms().contains(samplerName);
    }

    private static RenderPassLayout buildPassLayout(String slug, int[] targets, GpuFormat[] colorFormats) {
        boolean allRgba8 = true;
        for (int slot : targets) {
            if (slot >= 0 && slot < colorFormats.length && colorFormats[slot] != GpuFormat.RGBA8_UNORM) {
                allRgba8 = false;
                break;
            }
        }
        if (allRgba8 && targets.length == 1) {
            return RenderPassLayouts.COLOR_ONLY;
        }
        if (allRgba8) {
            return RenderPassLayout.simple("Anvil " + slug, GpuFormat.RGBA8_UNORM, targets.length);
        }
        GpuFormat first = colorFormats[targets[0]];
        GpuFormat[] rest = new GpuFormat[targets.length - 1];
        for (int i = 1; i < targets.length; i++) {
            rest[i - 1] = colorFormats[targets[i]];
        }
        return RenderPassLayout.simple("Anvil " + slug, first, rest);
    }

    private static int packAlignedBytes(CompiledPassProgram prog, int uboAlign) {
        if (prog == null || !prog.usesPackUniforms() || prog.packLayout() == null || prog.packLayout().packUboTotalBytes() <= 0) {
            return 0;
        }
        return alignUp(prog.packLayout().packUboTotalBytes(), uboAlign);
    }

    private static CompiledPassProgram compileShadowProgram(
        AnvilShaderpackSource source,
        AnvilCompiledShaderpack pack,
        ShaderNative api,
        int faultMode
    ) throws ShaderCompileException {
        String shadowStem = AnvilShaderPipelineController.resolveStageStem(pack, "shadow");
        PreprocessedStage vsh = shadowStem != null ? pack.stages().get(shadowStem + ".vsh") : null;
        PreprocessedStage fsh = shadowStem != null ? pack.stages().get(shadowStem + ".fsh") : null;
        if (vsh == null || fsh == null) {
            Map<String, byte[]> synth = new LinkedHashMap<>();
            synth.put(
                "shaders/shadow.vsh",
                (
                    "#version 120\n"
                        + "varying vec2 texcoord;\n"
                        + "void main() {\n"
                        + "    texcoord = gl_MultiTexCoord0.xy;\n"
                        + "    gl_Position = ftransform();\n"
                        + "}\n"
                ).getBytes(StandardCharsets.UTF_8)
            );
            synth.put(
                "shaders/shadow.fsh",
                (
                    "#version 120\n"
                        + "uniform sampler2D texture;\n"
                        + "varying vec2 texcoord;\n"
                        + "void main() {\n"
                        + "    vec4 s = texture2D(texture, texcoord);\n"
                        + "    if (s.a < 0.1) discard;\n"
                        + "    gl_FragColor = s;\n"
                        + "}\n"
                ).getBytes(StandardCharsets.UTF_8)
            );
            AnvilShaderpackSource synthSource = AnvilShaderpackSource.fromMap("anvil-default-shadow", null, synth);
            int flags = ShaderLayouts.ANVIL_SHADER_FLAG_ADAPT_LEGACY_GLSL
                | ShaderLayouts.ANVIL_SHADER_V4_FLAG_PULLED_TERRAIN_PASS
                | ShaderLayouts.ANVIL_SHADER_V4_FLAG_LOWER_SHADOW_SAMPLER;
            int vIdx = synthSource.findFileIndex("shaders/shadow.vsh");
            int fIdx = synthSource.findFileIndex("shaders/shadow.fsh");
            PreprocessOutcomeV4 vOut = api != null
                ? AnvilShaderpackLoader.preprocessGlslV4Native(api, synthSource, vIdx, ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX, 32, 450, flags, faultMode)
                : AnvilShaderpackLoader.preprocessGlslV4Java(synthSource, vIdx, ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX, 32, 450, flags, faultMode);
            PreprocessOutcomeV4 fOut = api != null
                ? AnvilShaderpackLoader.preprocessGlslV4Native(api, synthSource, fIdx, ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT, 32, 450, flags, faultMode)
                : AnvilShaderpackLoader.preprocessGlslV4Java(synthSource, fIdx, ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT, 32, 450, flags, faultMode);
            vsh = new PreprocessedStage("shaders/shadow.vsh", ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX, vOut.glslSource(), vOut.directives(), vOut.layout());
            fsh = new PreprocessedStage("shaders/shadow.fsh", ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT, fOut.glslSource(), fOut.directives(), fOut.layout());
        } else {
            StagePair unified = unifyPackUniformsIfNeeded(source, vsh, fsh, api, faultMode);
            vsh = unified.vsh();
            fsh = unified.fsh();
        }

        AnvilShaderpackLoader.LinkedStageGlsl linked = AnvilShaderpackLoader.reconcileLinkedStageInterfaces(vsh.glslSource(), fsh.glslSource());
        String vshGlsl = linked.vertexGlsl();
        String fshGlsl = linked.fragmentGlsl();
        AnvilShaderProgramLayoutV4Snapshot packLayout = pickPackLayout(vsh, fsh);
        boolean usesPackUbo = packLayout != null && packLayout.packUboTotalBytes() > 0;

        Set<String> samplers = new LinkedHashSet<>();
        collectDeclaredSamplers(vshGlsl, samplers);
        collectDeclaredSamplers(fshGlsl, samplers);

        BindGroupLayout.Builder bgl = BindGroupLayout.builder()
            .withUniform("AnvilIrisBuiltins", UniformType.UNIFORM_BUFFER)
            .withUniform("ChunkSection", UniformType.UNIFORM_BUFFER)
            .withUniform("TerrainVertexBuffer", UniformType.TEXEL_BUFFER, BindGroupLayouts.TERRAIN_VERTEX_TEXEL_FORMAT);
        if (usesPackUbo) {
            bgl.withUniform("AnvilPackUniforms", UniformType.UNIFORM_BUFFER);
        }
        for (String s : samplers) {
            bgl.withUniform(s, UniformType.COMBINED_IMAGE_SAMPLER);
        }

        Identifier vshId = Identifier.fromNamespaceAndPath("anvil", "shaderpack/shadow_vs");
        Identifier fshId = Identifier.fromNamespaceAndPath("anvil", "shaderpack/shadow_fs");
        ShaderSource src = singlePairShaderSource(vshId, vshGlsl, fshId, fshGlsl);

        RenderPipeline pipeline = RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("anvil", "shaderpack/shadow"))
            .withVertexShader(vshId)
            .withFragmentShader(fshId)
            .withBindGroupLayout(bgl.build())
            .withPrimitiveTopology(PrimitiveTopology.QUADS)
            .withCull(false)
            .withDepthStencilState(DepthStencilState.DEFAULT)
            .build();

        CompiledRenderPipeline compiled = RenderSystem.getPipelineBuilder()
            .compilePipeline(pipeline, RenderPassLayouts.DEPTH_ONLY.subpass(0), src)
            .finishCompile();
        if (compiled == null) {
            throw new ShaderCompileException("Failed to compile shadow RenderPipeline");
        }
        return new CompiledPassProgram(
            "shadow",
            RenderPassLayouts.DEPTH_ONLY,
            compiled,
            packLayout,
            Set.copyOf(samplers),
            usesPackUbo,
            new int[0]
        );
    }

    private static CompiledPassProgram compileFullscreenProgram(
        AnvilShaderpackSource source,
        String slug,
        PreprocessedStage rawVsh,
        PreprocessedStage rawFsh,
        ShaderNative api,
        int faultMode,
        RenderPassLayout passLayout,
        int[] targetSlots
    ) throws ShaderCompileException {
        StagePair unified = unifyPackUniformsIfNeeded(source, rawVsh, rawFsh, api, faultMode);
        PreprocessedStage vsh = unified.vsh();
        PreprocessedStage fsh = unified.fsh();

        AnvilShaderpackLoader.LinkedStageGlsl linked = AnvilShaderpackLoader.reconcileLinkedStageInterfaces(vsh.glslSource(), fsh.glslSource());
        String vshGlsl = linked.vertexGlsl();
        String fshGlsl = linked.fragmentGlsl();
        AnvilShaderProgramLayoutV4Snapshot packLayout = pickPackLayout(vsh, fsh);
        boolean usesPackUbo = packLayout != null && packLayout.packUboTotalBytes() > 0;

        Set<String> samplers = new LinkedHashSet<>();
        collectDeclaredSamplers(vshGlsl, samplers);
        collectDeclaredSamplers(fshGlsl, samplers);

        BindGroupLayout.Builder bgl = BindGroupLayout.builder()
            .withUniform("AnvilIrisBuiltins", UniformType.UNIFORM_BUFFER);
        if (usesPackUbo) {
            bgl.withUniform("AnvilPackUniforms", UniformType.UNIFORM_BUFFER);
        }
        for (String s : samplers) {
            bgl.withUniform(s, UniformType.COMBINED_IMAGE_SAMPLER);
        }

        Identifier vshId = Identifier.fromNamespaceAndPath("anvil", "shaderpack/" + slug + "_vs");
        Identifier fshId = Identifier.fromNamespaceAndPath("anvil", "shaderpack/" + slug + "_fs");
        ShaderSource src = singlePairShaderSource(vshId, vshGlsl, fshId, fshGlsl);

        RenderPipeline pipeline = RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("anvil", "shaderpack/" + slug))
            .withVertexShader(vshId)
            .withFragmentShader(fshId)
            .withBindGroupLayout(bgl.build())
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withCull(false)
            .withColorTargetStates(0, targetSlots.length - 1, () -> ColorTargetState.DEFAULT)
            .build();

        CompiledRenderPipeline compiled = RenderSystem.getPipelineBuilder()
            .compilePipeline(pipeline, passLayout.subpass(0), src)
            .finishCompile();
        if (compiled == null) {
            throw new ShaderCompileException("Failed to compile " + slug + " RenderPipeline");
        }
        return new CompiledPassProgram(
            slug,
            passLayout,
            compiled,
            packLayout,
            Set.copyOf(samplers),
            usesPackUbo,
            targetSlots
        );
    }

    private record StagePair(PreprocessedStage vsh, PreprocessedStage fsh) {}

    private static StagePair unifyPackUniformsIfNeeded(
        AnvilShaderpackSource source,
        PreprocessedStage vsh,
        PreprocessedStage fsh,
        ShaderNative api,
        int faultMode
    ) {
        AnvilShaderProgramLayoutV4Snapshot vl = vsh.layoutV4();
        AnvilShaderProgramLayoutV4Snapshot fl = fsh.layoutV4();
        if (vl == null || fl == null || vl.uniformVarCount() == 0 || fl.uniformVarCount() == 0) {
            return new StagePair(vsh, fsh);
        }
        if (vl.uniforms().equals(fl.uniforms())) {
            return new StagePair(vsh, fsh);
        }

        Map<String, ReflectedUniformVar> merged = new LinkedHashMap<>();
        for (ReflectedUniformVar u : vl.uniforms()) {
            merged.putIfAbsent(u.name(), u);
        }
        for (ReflectedUniformVar u : fl.uniforms()) {
            merged.putIfAbsent(u.name(), u);
        }
        StringBuilder declHeader = new StringBuilder();
        for (ReflectedUniformVar u : merged.values()) {
            declHeader.append("uniform ").append(glslTypeName(u.glslTypeId())).append(' ').append(u.name());
            if (u.arrayCount() > 1) {
                declHeader.append('[').append(u.arrayCount()).append(']');
            }
            declHeader.append(";\n");
        }

        Map<String, byte[]> augmented = new LinkedHashMap<>();
        for (int i = 0; i < source.files().size(); i++) {
            String p = source.files().get(i).path();
            String raw = source.readFileDataString(i);
            if (p.equals(vsh.path()) || p.equals(fsh.path())) {
                raw = injectUniformHeaderAfterVersion(raw, declHeader.toString());
            }
            augmented.put(p, raw.getBytes(StandardCharsets.UTF_8));
        }
        AnvilShaderpackSource augSource = AnvilShaderpackSource.fromMap(source.packName(), source.sourcePath(), augmented);
        int vIdx = augSource.findFileIndex(vsh.path());
        int fIdx = augSource.findFileIndex(fsh.path());
        int vFlags = AnvilShaderpackLoader.defaultV4FlagsForStagePath(vsh.path(), ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX);
        int fFlags = AnvilShaderpackLoader.defaultV4FlagsForStagePath(fsh.path(), ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT);

        PreprocessOutcomeV4 vOut = api != null
            ? AnvilShaderpackLoader.preprocessGlslV4Native(api, augSource, vIdx, ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX, 32, 450, vFlags, faultMode)
            : AnvilShaderpackLoader.preprocessGlslV4Java(augSource, vIdx, ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX, 32, 450, vFlags, faultMode);
        PreprocessOutcomeV4 fOut = api != null
            ? AnvilShaderpackLoader.preprocessGlslV4Native(api, augSource, fIdx, ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT, 32, 450, fFlags, faultMode)
            : AnvilShaderpackLoader.preprocessGlslV4Java(augSource, fIdx, ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT, 32, 450, fFlags, faultMode);

        return new StagePair(
            new PreprocessedStage(vsh.path(), ShaderLayouts.ANVIL_SHADER_STAGE_VERTEX, vOut.glslSource(), vOut.directives(), vOut.layout()),
            new PreprocessedStage(fsh.path(), ShaderLayouts.ANVIL_SHADER_STAGE_FRAGMENT, fOut.glslSource(), fOut.directives(), fOut.layout())
        );
    }

    private static String injectUniformHeaderAfterVersion(String raw, String header) {
        int nl = raw.indexOf('\n');
        if (nl >= 0 && raw.trim().startsWith("#version")) {
            return raw.substring(0, nl + 1) + header + raw.substring(nl + 1);
        }
        return header + raw;
    }

    private static String glslTypeName(int typeId) {
        return switch (typeId) {
            case ShaderLayouts.ANVIL_GLSL_TYPE_FLOAT -> "float";
            case ShaderLayouts.ANVIL_GLSL_TYPE_VEC2 -> "vec2";
            case ShaderLayouts.ANVIL_GLSL_TYPE_VEC3 -> "vec3";
            case ShaderLayouts.ANVIL_GLSL_TYPE_VEC4 -> "vec4";
            case ShaderLayouts.ANVIL_GLSL_TYPE_INT -> "int";
            case ShaderLayouts.ANVIL_GLSL_TYPE_IVEC2 -> "ivec2";
            case ShaderLayouts.ANVIL_GLSL_TYPE_IVEC3 -> "ivec3";
            case ShaderLayouts.ANVIL_GLSL_TYPE_IVEC4 -> "ivec4";
            case ShaderLayouts.ANVIL_GLSL_TYPE_UINT -> "uint";
            case ShaderLayouts.ANVIL_GLSL_TYPE_UVEC2 -> "uvec2";
            case ShaderLayouts.ANVIL_GLSL_TYPE_UVEC3 -> "uvec3";
            case ShaderLayouts.ANVIL_GLSL_TYPE_UVEC4 -> "uvec4";
            case ShaderLayouts.ANVIL_GLSL_TYPE_BOOL -> "bool";
            case ShaderLayouts.ANVIL_GLSL_TYPE_BVEC2 -> "bvec2";
            case ShaderLayouts.ANVIL_GLSL_TYPE_BVEC3 -> "bvec3";
            case ShaderLayouts.ANVIL_GLSL_TYPE_BVEC4 -> "bvec4";
            case ShaderLayouts.ANVIL_GLSL_TYPE_MAT2 -> "mat2";
            case ShaderLayouts.ANVIL_GLSL_TYPE_MAT3 -> "mat3";
            case ShaderLayouts.ANVIL_GLSL_TYPE_MAT4 -> "mat4";
            default -> "vec4";
        };
    }

    private static AnvilShaderProgramLayoutV4Snapshot pickPackLayout(PreprocessedStage vsh, PreprocessedStage fsh) {
        if (fsh.layoutV4() != null && fsh.layoutV4().packUboTotalBytes() > 0) {
            return fsh.layoutV4();
        }
        if (vsh.layoutV4() != null && vsh.layoutV4().packUboTotalBytes() > 0) {
            return vsh.layoutV4();
        }
        return fsh.layoutV4();
    }

    private static int computeActiveColorSlotMask(List<CompiledPassProgram> composites, CompiledPassProgram finalProg) {
        int mask = 1;
        for (CompiledPassProgram cp : composites) {
            for (int t : cp.targetSlots()) {
                if (t >= 0 && t < COLOR_SLOT_COUNT) {
                    mask |= (1 << t);
                }
            }
            mask |= samplerColorMask(cp.samplerUniforms());
        }
        if (finalProg != null) {
            mask |= samplerColorMask(finalProg.samplerUniforms());
        }
        return mask;
    }

    private static int samplerColorMask(Set<String> samplers) {
        int mask = 0;
        for (String name : samplers) {
            if (name.startsWith("colortex")) {
                int slot = parseSuffixInt(name, "colortex", -1);
                if (slot >= 0 && slot < COLOR_SLOT_COUNT) {
                    mask |= (1 << slot);
                }
            } else if ("gdepth".equals(name)) {
                mask |= (1 << 1);
            } else if ("gnormal".equals(name)) {
                mask |= (1 << 2);
            } else if ("composite".equals(name)) {
                mask |= (1 << 3);
            }
        }
        return mask;
    }

    private static void collectDeclaredSamplers(String glsl, Set<String> out) {
        int start = 0;
        int n = glsl.length();
        while (start < n) {
            int nl = glsl.indexOf('\n', start);
            String line = (nl < 0 ? glsl.substring(start) : glsl.substring(start, nl)).trim();
            start = nl < 0 ? n : nl + 1;
            int semi = line.indexOf(';');
            if (semi < 0 || line.indexOf('{') >= 0) {
                continue;
            }
            String stmt = line.substring(0, semi).trim();
            if (stmt.startsWith("layout(")) {
                int closeParen = stmt.indexOf(')');
                if (closeParen < 0) {
                    continue;
                }
                stmt = stmt.substring(closeParen + 1).trim();
            }
            if (!stmt.startsWith("uniform")) {
                continue;
            }
            if (stmt.length() <= "uniform".length() || !Character.isWhitespace(stmt.charAt("uniform".length()))) {
                continue;
            }
            String rest = stmt.substring("uniform".length()).trim();
            int sp = -1;
            for (int k = 0; k < rest.length(); k++) {
                if (Character.isWhitespace(rest.charAt(k))) {
                    sp = k;
                    break;
                }
            }
            if (sp < 0) {
                continue;
            }
            String type = rest.substring(0, sp).trim();
            if (!type.startsWith("sampler") && !type.startsWith("isampler") && !type.startsWith("usampler")) {
                continue;
            }
            if (type.endsWith("Buffer")) {
                continue;
            }
            String decls = rest.substring(sp + 1).trim();
            for (String part : decls.split(",")) {
                String name = part.trim();
                int eq = name.indexOf('=');
                if (eq >= 0) {
                    name = name.substring(0, eq).trim();
                }
                int br = name.indexOf('[');
                if (br >= 0) {
                    name = name.substring(0, br).trim();
                }
                if (!name.isEmpty()) {
                    out.add(name);
                }
            }
        }
    }

    private static ShaderSource singlePairShaderSource(
        Identifier vshId,
        String vshGlsl,
        Identifier fshId,
        String fshGlsl
    ) {
        return new ShaderSource() {
            @Override
            public String getShader(Identifier id, ShaderType type) {
                if (type == ShaderType.VERTEX && vshId.equals(id)) {
                    return vshGlsl;
                }
                if (type == ShaderType.FRAGMENT && fshId.equals(id)) {
                    return fshGlsl;
                }
                return null;
            }

            @Override
            public CachedIncludeSource getInclude(Identifier id) {
                return null;
            }

            @Override
            public void close() {}
        };
    }

    static int[] resolveTargetSlots(AnvilShaderDirectivesSnapshot directives) {
        if (directives == null || directives.drawbuffersCount() <= 0 || directives.renderTargets().isEmpty()) {
            return new int[] { 0 };
        }
        List<Integer> unique = new ArrayList<>(COLOR_SLOT_COUNT);
        for (int t : directives.renderTargets()) {
            if (t >= 0 && t < COLOR_SLOT_COUNT && !unique.contains(t)) {
                unique.add(t);
                if (unique.size() == COLOR_SLOT_COUNT) {
                    break;
                }
            }
        }
        if (unique.isEmpty()) {
            return new int[] { 0 };
        }
        int[] arr = new int[unique.size()];
        for (int i = 0; i < unique.size(); i++) {
            arr[i] = unique.get(i);
        }
        return arr;
    }

    private static int resolveShadowResolution(AnvilCompiledShaderpack pack) {
        String prop = pack.properties().get("shadowMapResolution");
        if (prop != null) {
            try {
                int parsed = Integer.parseInt(prop.trim());
                if (parsed > 0) {
                    return Math.clamp(parsed, MIN_SHADOW_RES, MAX_SHADOW_RES);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        for (PreprocessedStage st : pack.stages().values()) {
            if (st.directives() != null && st.directives().shadowMapResolution() > 0) {
                return Math.clamp(st.directives().shadowMapResolution(), MIN_SHADOW_RES, MAX_SHADOW_RES);
            }
        }
        return DEFAULT_SHADOW_RES;
    }

    private static float resolveShadowDistance(AnvilCompiledShaderpack pack) {
        float configCap = Math.clamp((float) AnvilConfigHolder.get().maxShadowDistance(), 16.0f, 512.0f);
        String prop = pack.properties().get("shadowDistance");
        if (prop != null) {
            try {
                float parsed = Float.parseFloat(prop.trim());
                if (Float.isFinite(parsed) && parsed > 0.0f) {
                    return Math.clamp(Math.min(parsed, configCap), 16.0f, 512.0f);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        for (PreprocessedStage st : pack.stages().values()) {
            if (st.directives() != null && st.directives().shadowDistanceF32Bits() != 0) {
                float v = st.directives().shadowDistance();
                if (Float.isFinite(v) && v > 0.0f) {
                    return Math.clamp(Math.min(v, configCap), 16.0f, 512.0f);
                }
            }
        }
        return Math.min(DEFAULT_SHADOW_DIST, configCap);
    }

    private static float resolveSunPathRotation(AnvilCompiledShaderpack pack) {
        String prop = pack.properties().get("sunPathRotation");
        if (prop != null) {
            try {
                float parsed = Float.parseFloat(prop.trim());
                if (Float.isFinite(parsed)) {
                    return parsed;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        for (PreprocessedStage st : pack.stages().values()) {
            if (st.directives() != null && st.directives().sunPathRotationF32Bits() != 0) {
                float v = st.directives().sunPathRotation();
                if (Float.isFinite(v)) {
                    return v;
                }
            }
        }
        return DEFAULT_SUN_PATH_ROT;
    }

    void resizeColorTargets(int width, int height) {
        RenderSystem.assertOnRenderThread();
        if (closed || width <= 0 || height <= 0) {
            return;
        }
        if (width == this.colorWidth && height == this.colorHeight && colorBankA[0] != null) {
            return;
        }
        destroyColorBanks();
        GpuDevice device = RenderSystem.getDevice();
        CommandEncoder encoder = device.createCommandEncoder();
        for (int i = 0; i < COLOR_SLOT_COUNT; i++) {
            if ((activeColorSlotMask & (1 << i)) == 0) {
                colorBankA[i] = null;
                colorViewA[i] = null;
                colorBankB[i] = null;
                colorViewB[i] = null;
                readBank[i] = 0;
                continue;
            }
            final int slot = i;
            final GpuFormat fmt = colorFormats[i];
            int tw = targetScales[i].resolveWidth(width);
            int th = targetScales[i].resolveHeight(height);
            colorBankA[i] = device.createTexture(
                () -> "Anvil colortexA" + slot,
                TEXTURE_USAGE_ALL,
                fmt,
                tw,
                th,
                1,
                1
            );
            colorViewA[i] = device.createTextureView(colorBankA[i]);
            encoder.clearColorTexture(colorBankA[i], ZERO_COLOR);

            if (doubleBufferSlots[i]) {
                colorBankB[i] = device.createTexture(
                    () -> "Anvil colortexB" + slot,
                    TEXTURE_USAGE_ALL,
                    fmt,
                    tw,
                    th,
                    1,
                    1
                );
                colorViewB[i] = device.createTextureView(colorBankB[i]);
                encoder.clearColorTexture(colorBankB[i], ZERO_COLOR);
            } else {
                colorBankB[i] = null;
                colorViewB[i] = null;
            }
            readBank[i] = 0;
        }
        this.colorWidth = width;
        this.colorHeight = height;
    }

    void executeFrame(
        RenderTarget mainTarget,
        ViewArea viewArea,
        SectionRenderDispatcher sectionRenderDispatcher,
        TextureManager textureManager,
        LevelRenderState levelRenderState,
        CameraRenderState cameraState,
        int shadowFaultMode
    ) {
        RenderSystem.assertOnRenderThread();
        if (closed || mainTarget.getColorTexture() == null || mainTarget.getDepthTextureView() == null) {
            return;
        }
        int width = mainTarget.width;
        int height = mainTarget.height;
        if (width <= 0 || height <= 0) {
            return;
        }
        resizeColorTargets(width, height);

        GpuDevice device = RenderSystem.getDevice();
        CommandEncoder encoder = device.createCommandEncoder();
        boolean zZeroToOne = device.getDeviceInfo().isZZeroToOne();

        computeFrameMatrices(levelRenderState, cameraState, zZeroToOne);

        Vec3 camPos = cameraState.pos;
        int camBlockX = Mth.floor(camPos.x);
        int camBlockY = Mth.floor(camPos.y);
        int camBlockZ = Mth.floor(camPos.z);
        float camOffX = (float) (camBlockX - camPos.x);
        float camOffY = (float) (camBlockY - camPos.y);
        float camOffZ = (float) (camBlockZ - camPos.z);
        float frameTimeCounter = (float) (levelRenderState.gameTime % 24000L) * 0.05f;
        LiveFrameUniforms liveUniforms = sampleLiveUniforms(levelRenderState);

        GpuBuffer uboBuf = passUniformRing.currentBuffer();
        List<GpuBufferSlice> builtinsSlices = new ArrayList<>(2 + compositePrograms.size());
        List<GpuBufferSlice> packSlices = new ArrayList<>(2 + compositePrograms.size());

        try (GpuBufferSlice.MappedView mapped = uboBuf.map(false, true)) {
            ByteBuffer data = mapped.data().order(ByteOrder.nativeOrder());
            int cursor = 0;

            writeBuiltinsStd140(
                data,
                cursor,
                shadowModelView,
                shadowProjectionDevice,
                shadowDeviceMvp,
                camOffX,
                camOffY,
                camOffZ,
                (float) camBlockX,
                (float) camBlockY,
                (float) camBlockZ,
                frameTimeCounter
            );
            builtinsSlices.add(uboBuf.slice(cursor, ShaderLayouts.ANVIL_IRIS_BUILTINS_STD140_BYTES));
            cursor += builtinsAlignedStride;
            packSlices.add(shadowProgram != null ? writeProgramPackSlice(uboBuf, data, cursor, shadowProgram, width, height, camPos, frameTimeCounter, levelRenderState, cameraState, liveUniforms) : null);
            cursor += packAlignedBytes(shadowProgram, uboAlignment);

            for (CompiledPassProgram cp : compositePrograms) {
                writeBuiltinsStd140(
                    data,
                    cursor,
                    identityMat,
                    fullscreenOrthoProj,
                    fullscreenOrthoProj,
                    0.0f,
                    0.0f,
                    0.0f,
                    (float) camPos.x,
                    (float) camPos.y,
                    (float) camPos.z,
                    frameTimeCounter
                );
                builtinsSlices.add(uboBuf.slice(cursor, ShaderLayouts.ANVIL_IRIS_BUILTINS_STD140_BYTES));
                cursor += builtinsAlignedStride;
                packSlices.add(writeProgramPackSlice(uboBuf, data, cursor, cp, width, height, camPos, frameTimeCounter, levelRenderState, cameraState, liveUniforms));
                cursor += packAlignedBytes(cp, uboAlignment);
            }

            if (finalProgram != null) {
                writeBuiltinsStd140(
                    data,
                    cursor,
                    identityMat,
                    fullscreenOrthoProj,
                    fullscreenOrthoProj,
                    0.0f,
                    0.0f,
                    0.0f,
                    (float) camPos.x,
                    (float) camPos.y,
                    (float) camPos.z,
                    frameTimeCounter
                );
                builtinsSlices.add(uboBuf.slice(cursor, ShaderLayouts.ANVIL_IRIS_BUILTINS_STD140_BYTES));
                cursor += builtinsAlignedStride;
                packSlices.add(writeProgramPackSlice(uboBuf, data, cursor, finalProgram, width, height, camPos, frameTimeCounter, levelRenderState, cameraState, liveUniforms));
            }
        }

        GpuTextureView blockAtlasView = textureManager != null
            ? textureManager.getTexture(BLOCK_ATLAS_ID).textureView()
            : fallbackBlackView;
        GpuTextureView lightmapView = Minecraft.getInstance().gameRenderer != null
            ? Minecraft.getInstance().gameRenderer.lightmap()
            : fallbackBlackView;
        GpuSampler nearestSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        GpuSampler linearSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);

        executeShadowPass(
            encoder,
            viewArea,
            sectionRenderDispatcher,
            camPos,
            shadowFaultMode,
            builtinsSlices.get(0),
            packSlices.get(0),
            blockAtlasView,
            lightmapView,
            nearestSampler,
            linearSampler
        );
        GPU_SHADOW_PASSES.increment();

        for (int s = 0; s < COLOR_SLOT_COUNT; s++) {
            readBank[s] = 0;
        }
        encoder.copyTextureToTexture(
            mainTarget.getColorTexture(),
            colorBankA[0],
            0,
            0,
            0,
            0,
            0,
            width,
            height
        );
        for (int s = 1; s < COLOR_SLOT_COUNT; s++) {
            if (colorBankA[s] != null) {
                encoder.clearColorTexture(colorBankA[s], s == 2 ? DEFAULT_NORMAL_COLOR : BLACK_OPAQUE);
            }
        }

        GpuTextureView mainDepthView = mainTarget.getDepthTextureView();
        int sliceIdx = 1;
        for (CompiledPassProgram cp : compositePrograms) {
            RenderPassDescriptor.Builder rpb = RenderPassDescriptor.builder(() -> "Anvil " + cp.name(), cp.passLayout());
            for (int targetSlot : cp.targetSlots()) {
                GpuTextureView writeView = colorBankB[targetSlot] == null
                    ? colorViewA[targetSlot]
                    : (readBank[targetSlot] == 0 ? colorViewB[targetSlot] : colorViewA[targetSlot]);
                rpb.withAttachmentDontLoad(writeView);
            }
            try (RenderPass pass = encoder.createRenderPass(rpb.build())) {
                pass.setPipeline(cp.pipeline());
                if (cp.usesBuiltins()) {
                    pass.setUniform("AnvilIrisBuiltins", builtinsSlices.get(sliceIdx));
                }
                GpuBufferSlice pSlice = packSlices.get(sliceIdx);
                if (pSlice != null) {
                    pass.setUniform("AnvilPackUniforms", pSlice);
                }
                bindProgramSamplers(
                    pass,
                    cp.samplerUniforms(),
                    mainDepthView,
                    shadowDepthView,
                    blockAtlasView,
                    lightmapView,
                    nearestSampler,
                    linearSampler
                );
                pass.draw(3, 1, 0, 0);
            }
            if (!cp.deferBankFlip()) {
                int[] flipTargets = cp.flipSlotsAfterPass() != null && cp.flipSlotsAfterPass().length > 0
                    ? cp.flipSlotsAfterPass()
                    : cp.targetSlots();
                for (int targetSlot : flipTargets) {
                    if (colorBankB[targetSlot] != null) {
                        readBank[targetSlot] = 1 - readBank[targetSlot];
                    } else {
                        readBank[targetSlot] = 0;
                    }
                }
            }
            sliceIdx++;
            GPU_COMPOSITE_PASSES.increment();
        }

        if (finalProgram != null) {
            RenderPassDescriptor.Builder rpb = RenderPassDescriptor.builder(() -> "Anvil final", RenderPassLayouts.COLOR_ONLY);
            rpb.withAttachmentDontLoad(mainTarget.getColorTextureView());
            try (RenderPass pass = encoder.createRenderPass(rpb.build())) {
                pass.setPipeline(finalProgram.pipeline());
                if (finalProgram.usesBuiltins()) {
                    pass.setUniform("AnvilIrisBuiltins", builtinsSlices.get(sliceIdx));
                }
                GpuBufferSlice pSlice = packSlices.get(sliceIdx);
                if (pSlice != null) {
                    pass.setUniform("AnvilPackUniforms", pSlice);
                }
                bindProgramSamplers(
                    pass,
                    finalProgram.samplerUniforms(),
                    mainDepthView,
                    shadowDepthView,
                    blockAtlasView,
                    lightmapView,
                    nearestSampler,
                    linearSampler
                );
                pass.draw(3, 1, 0, 0);
            }
            GPU_FINAL_PASSES.increment();
        } else {
            GpuTexture currentColor0 = readBank[0] == 0 ? colorBankA[0] : colorBankB[0];
            encoder.copyTextureToTexture(
                currentColor0,
                mainTarget.getColorTexture(),
                0,
                0,
                0,
                0,
                0,
                width,
                height
            );
        }

        passUniformRing.rotate();
        if (shadowSectionRing != null) {
            shadowSectionRing.rotate();
        }
        frameCounter++;
        GPU_SHADED_FRAMES.increment();
    }

    private record LiveFrameUniforms(
        int worldTime,
        int moonPhase,
        float rainStrength,
        float wetness,
        float thunderStrength,
        int eyeBrightnessX,
        int eyeBrightnessY,
        float nightVision,
        float blindness,
        float darknessFactor,
        int heldBlockLightValue,
        int isEyeInWater,
        int frameCounter
    ) {}

    private LiveFrameUniforms sampleLiveUniforms(LevelRenderState levelRenderState) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc != null ? mc.level : null;
        LocalPlayer player = mc != null ? mc.player : null;
        float partialTick = mc != null && mc.getDeltaTracker() != null
            ? mc.getDeltaTracker().getGameTimeDeltaPartialTick(false)
            : 0.0f;

        int worldTime = 6000;
        int moonPhase = 0;
        float rain = levelRenderState.weatherRenderState.intensity;
        float thunder = 0.0f;
        int eyeBlock = 15;
        int eyeSky = 15;
        float nightVision = 0.0f;
        float blindness = 0.0f;
        float darkness = 0.0f;
        int heldLight = 0;
        int inWater = 0;

        if (level != null) {
            long clock = level.getDefaultClockTime();
            worldTime = (int) Math.floorMod(clock, 24000L);
            moonPhase = (int) Math.floorMod(clock / 24000L, 8L);
            rain = level.getRainLevel(partialTick);
            thunder = level.getThunderLevel(partialTick);
            if (lastLevelClock != clock) {
                smoothedWetness += (rain - smoothedWetness) * 0.02f;
                lastLevelClock = clock;
            }
        } else {
            smoothedWetness = rain;
        }

        if (player != null) {
            if (level != null) {
                BlockPos eyePos = BlockPos.containing(player.getEyePosition(partialTick));
                eyeBlock = level.getBrightness(LightLayer.BLOCK, eyePos);
                eyeSky = level.getBrightness(LightLayer.SKY, eyePos);
            }
            if (player.hasEffect(MobEffects.NIGHT_VISION)) {
                nightVision = 1.0f;
            }
            if (player.hasEffect(MobEffects.BLINDNESS)) {
                blindness = 1.0f;
            }
            if (player.hasEffect(MobEffects.DARKNESS)) {
                darkness = 1.0f;
            }
            ItemStack main = player.getMainHandItem();
            ItemStack off = player.getOffhandItem();
            heldLight = Math.max(itemLightEmission(main), itemLightEmission(off));
            if (player.isUnderWater()) {
                inWater = 1;
            }
        }

        return new LiveFrameUniforms(
            worldTime,
            moonPhase,
            rain,
            smoothedWetness,
            thunder,
            eyeBlock * 16,
            eyeSky * 16,
            nightVision,
            blindness,
            darkness,
            heldLight,
            inWater,
            frameCounter
        );
    }

    private static int itemLightEmission(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return 0;
        }
        if (stack.getItem() instanceof BlockItem bi) {
            return bi.getBlock().defaultBlockState().getLightEmission();
        }
        return 0;
    }

    private void executeShadowPass(
        CommandEncoder encoder,
        ViewArea viewArea,
        SectionRenderDispatcher sectionRenderDispatcher,
        Vec3 camPos,
        int shadowFaultMode,
        GpuBufferSlice builtinsSlice,
        GpuBufferSlice packSlice,
        GpuTextureView blockAtlasView,
        GpuTextureView lightmapView,
        GpuSampler nearestSampler,
        GpuSampler linearSampler
    ) {
        int candidateCount = 0;
        if (viewArea != null && sectionRenderDispatcher != null) {
            int maxPossible = Math.max(64, viewArea.size());
            ensureCandidateArrays(maxPossible);
            int[] cursor = new int[] { 0 };
            viewArea.getSections().forEach(section -> {
                SectionMesh mesh = section.getSectionMesh();
                if (mesh.hasRenderableLayers()) {
                    int idx = cursor[0]++;
                    if (idx < candSections.length) {
                        AABB bb = section.getBoundingBox();
                        candSections[idx] = section;
                        candMinX[idx] = bb.minX;
                        candMinY[idx] = bb.minY;
                        candMinZ[idx] = bb.minZ;
                        candMaxX[idx] = bb.maxX;
                        candMaxY[idx] = bb.maxY;
                        candMaxZ[idx] = bb.maxZ;
                    }
                }
            });
            candidateCount = cursor[0];
        }

        int survivingCount = 0;
        if (candidateCount > 0) {
            double maxDistSq = (double) shadowDistance * (double) shadowDistance;
            boolean useNative = ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.SHADER_PIPELINE)
                && ShaderNative.globalOrNull() != null;
            if (useNative) {
                int rc = AnvilShadowCullBridge.cullShadowCascadeNative(
                    ShaderNative.globalOrNull(),
                    camPos.x,
                    camPos.y,
                    camPos.z,
                    maxDistSq,
                    shadowPlanes12,
                    12,
                    shadowFaultMode,
                    candMinX,
                    candMinY,
                    candMinZ,
                    candMaxX,
                    candMaxY,
                    candMaxZ,
                    candidateCount,
                    casterFlags
                );
                if (rc == AnvilLayouts.ANVIL_OK) {
                    for (int i = 0; i < candidateCount; i++) {
                        if (casterFlags[i] != 0) {
                            survivingCount++;
                        }
                    }
                } else {
                    survivingCount = AnvilShadowCullBridge.cullShadowCascadeJava(
                        camPos.x,
                        camPos.y,
                        camPos.z,
                        maxDistSq,
                        shadowPlanes12,
                        12,
                        shadowFaultMode,
                        candMinX,
                        candMinY,
                        candMinZ,
                        candMaxX,
                        candMaxY,
                        candMaxZ,
                        candidateCount,
                        casterFlags
                    );
                }
            } else {
                survivingCount = AnvilShadowCullBridge.cullShadowCascadeJava(
                    camPos.x,
                    camPos.y,
                    camPos.z,
                    maxDistSq,
                    shadowPlanes12,
                    12,
                    shadowFaultMode,
                    candMinX,
                    candMinY,
                    candMinZ,
                    candMaxX,
                    candMaxY,
                    candMaxZ,
                    candidateCount,
                    casterFlags
                );
            }
        }
        lastFrameShadowCandidates = candidateCount;
        lastFrameShadowCasters = survivingCount;

        Map<ShadowDrawGroupKey, ShadowDrawGroup> groups = new LinkedHashMap<>();
        List<int[]> sectionInfos = new ArrayList<>(Math.max(16, survivingCount * 2));
        int largestIndexCount = 0;

        if (survivingCount > 0 && sectionRenderDispatcher != null) {
            int texelFormatBytes = BindGroupLayouts.TERRAIN_VERTEX_TEXEL_FORMAT.blockSize();
            sectionRenderDispatcher.lock();
            try {
                for (int i = 0; i < candidateCount; i++) {
                    if (casterFlags[i] == 0) {
                        continue;
                    }
                    SectionRenderDispatcher.RenderSection section = candSections[i];
                    SectionMesh mesh = section.getSectionMesh();
                    BlockPos origin = section.getRenderOrigin();

                    for (ChunkSectionLayer layer : SHADOW_CASTER_LAYERS) {
                        SectionMesh.SectionDraw draw = mesh.getSectionDraw(layer);
                        if (draw == null || draw.indexCount() <= 0) {
                            continue;
                        }
                        SectionRenderDispatcher.RenderSectionBufferSlice slice = sectionRenderDispatcher.getRenderSectionSlice(mesh, layer);
                        if (slice == null || (draw.hasCustomIndexBuffer() && slice.indexBuffer() == null)) {
                            continue;
                        }

                        GpuBuffer customIdxBuf = draw.hasCustomIndexBuffer() ? slice.indexBuffer() : null;
                        IndexType customIdxType = draw.hasCustomIndexBuffer() ? draw.indexType() : null;
                        int firstIndex = 0;
                        if (!draw.hasCustomIndexBuffer()) {
                            if (draw.indexCount() > largestIndexCount) {
                                largestIndexCount = draw.indexCount();
                            }
                        } else {
                            firstIndex = (int) (slice.indexBufferOffset() / customIdxType.bytes);
                        }

                        long faceCount = Long.divideUnsigned(draw.indexCount(), 6L);
                        long bakedOffset = slice.vertexBufferOffset() + faceCount * layer.vertexBufferFaceSize();
                        int vertexStartIdx = (int) Long.divideUnsigned(slice.vertexBufferOffset(), texelFormatBytes);
                        int bakedStartIdx = (int) Long.divideUnsigned(bakedOffset, texelFormatBytes);

                        int infoIdx = sectionInfos.size();
                        sectionInfos.add(new int[] {
                            origin.getX(),
                            origin.getY(),
                            origin.getZ(),
                            vertexStartIdx,
                            bakedStartIdx
                        });

                        ShadowDrawGroupKey key = new ShadowDrawGroupKey(slice.vertexBuffer(), customIdxBuf, customIdxType);
                        ShadowDrawGroup grp = groups.computeIfAbsent(
                            key,
                            k -> new ShadowDrawGroup(k.vertexBuffer().slice(), k.indexBuffer(), k.indexType())
                        );
                        grp.draws.add(new RenderPass.Draw<>(
                            firstIndex,
                            draw.indexCount(),
                            0,
                            (ubos, uploader) -> uploader.setUniform("ChunkSection", ubos[infoIdx])
                        ));
                    }
                }
            } finally {
                sectionRenderDispatcher.unlock();
            }
        }

        GpuBufferSlice[] sectionSlices = null;
        if (!sectionInfos.isEmpty()) {
            ensureShadowSectionRing(sectionInfos.size());
            GpuBuffer secBuf = shadowSectionRing.currentBuffer();
            sectionSlices = new GpuBufferSlice[sectionInfos.size()];
            try (GpuBufferSlice.MappedView mapped = secBuf.map(false, true)) {
                ByteBuffer bb = mapped.data().order(ByteOrder.nativeOrder());
                for (int i = 0; i < sectionInfos.size(); i++) {
                    int[] info = sectionInfos.get(i);
                    int byteOff = i * uboAlignment;
                    bb.putInt(byteOff, info[0]);
                    bb.putInt(byteOff + 4, info[1]);
                    bb.putInt(byteOff + 8, info[2]);
                    bb.putFloat(byteOff + 12, 1.0f);
                    bb.putInt(byteOff + 16, info[3]);
                    bb.putInt(byteOff + 20, info[4]);
                    bb.putInt(byteOff + 24, 0);
                    bb.putInt(byteOff + 28, 0);
                    sectionSlices[i] = secBuf.slice(byteOff, CHUNK_SECTION_STD140_BYTES);
                }
            }
        }

        RenderSystem.AutoStorageIndexBuffer autoQuadIndices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        GpuBuffer defaultIdxBuf = largestIndexCount > 0 ? autoQuadIndices.getBuffer(largestIndexCount) : null;
        IndexType defaultIdxType = largestIndexCount > 0 ? autoQuadIndices.type() : null;

        RenderPassDescriptor.Builder shadowDesc = RenderPassDescriptor.builder(
            () -> "Anvil Shadow Pass",
            RenderPassLayouts.DEPTH_ONLY
        );
        shadowDesc.withAttachment(shadowDepthView, 0.0f);

        try (RenderPass pass = encoder.createRenderPass(shadowDesc.build())) {
            if (shadowProgram != null && sectionSlices != null && !groups.isEmpty()) {
                pass.setPipeline(shadowProgram.pipeline());
                pass.setUniform("AnvilIrisBuiltins", builtinsSlice);
                if (packSlice != null) {
                    pass.setUniform("AnvilPackUniforms", packSlice);
                }
                bindProgramSamplers(
                    pass,
                    shadowProgram.samplerUniforms(),
                    fallbackBlackView,
                    fallbackBlackView,
                    blockAtlasView,
                    lightmapView,
                    nearestSampler,
                    linearSampler
                );
                for (ShadowDrawGroup grp : groups.values()) {
                    if (grp.draws.isEmpty()) {
                        continue;
                    }
                    pass.setUniform("TerrainVertexBuffer", grp.vertexSlice);
                    GpuBuffer idxBuf = grp.indexBuffer != null ? grp.indexBuffer : defaultIdxBuf;
                    IndexType idxType = grp.indexType != null ? grp.indexType : defaultIdxType;
                    if (idxBuf != null && idxType != null) {
                        pass.setIndexBuffer(idxBuf, idxType);
                        pass.drawMultipleIndexed(grp.draws, List.of("ChunkSection"), sectionSlices);
                    }
                }
            }
        }
    }

    private void bindProgramSamplers(
        RenderPass pass,
        Set<String> samplerNames,
        GpuTextureView mainDepthView,
        GpuTextureView shadowSamplerView,
        GpuTextureView blockAtlasView,
        GpuTextureView lightmapView,
        GpuSampler nearestSampler,
        GpuSampler linearSampler
    ) {
        for (String name : samplerNames) {
            if (name.startsWith("colortex")) {
                int slot = parseSuffixInt(name, "colortex", -1);
                if (slot >= 0 && slot < COLOR_SLOT_COUNT) {
                    GpuTextureView v = readBank[slot] == 0 ? colorViewA[slot] : colorViewB[slot];
                    pass.setUniform(name, v != null ? v : fallbackBlackView, linearSampler);
                } else {
                    pass.setUniform(name, fallbackBlackView, nearestSampler);
                }
            } else if ("gcolor".equals(name)) {
                GpuTextureView v = readBank[0] == 0 ? colorViewA[0] : colorViewB[0];
                pass.setUniform(name, v != null ? v : fallbackBlackView, linearSampler);
            } else if ("gdepth".equals(name)) {
                GpuTextureView v = readBank[1] == 0 ? colorViewA[1] : colorViewB[1];
                pass.setUniform(name, v != null ? v : fallbackBlackView, linearSampler);
            } else if ("gnormal".equals(name)) {
                GpuTextureView v = readBank[2] == 0 ? colorViewA[2] : colorViewB[2];
                pass.setUniform(name, v != null ? v : fallbackBlackView, linearSampler);
            } else if ("composite".equals(name)) {
                GpuTextureView v = readBank[3] == 0 ? colorViewA[3] : colorViewB[3];
                pass.setUniform(name, v != null ? v : fallbackBlackView, linearSampler);
            } else if ("noisetex".equals(name)) {
                pass.setUniform(name, noiseTextureView != null ? noiseTextureView : fallbackBlackView, linearSampler);
            } else if ("shadowcolor0".equals(name) || "shadowcolor".equals(name)) {
                pass.setUniform(name, shadowColorViews[0] != null ? shadowColorViews[0] : fallbackBlackView, linearSampler);
            } else if ("shadowcolor1".equals(name)) {
                pass.setUniform(name, shadowColorViews[1] != null ? shadowColorViews[1] : fallbackBlackView, linearSampler);
            } else if (name.startsWith("depthtex") || "gdepthtex".equals(name)) {
                pass.setUniform(name, mainDepthView, nearestSampler);
            } else if (name.startsWith("shadowtex") || "shadow".equals(name) || "watershadow".equals(name)) {
                pass.setUniform(name, shadowSamplerView != null ? shadowSamplerView : fallbackBlackView, nearestSampler);
            } else if ("anvil_sampler_texture".equals(name)) {
                pass.setUniform(name, blockAtlasView, nearestSampler);
            } else if ("lightmap".equals(name)) {
                pass.setUniform(name, lightmapView, linearSampler);
            } else if (customTextureViews.containsKey(name)) {
                pass.setUniform(name, customTextureViews.get(name), linearSampler);
            } else {
                pass.setUniform(name, fallbackBlackView, nearestSampler);
            }
        }
    }

    private static int parseSuffixInt(String s, String prefix, int fallback) {
        try {
            return Integer.parseUnsignedInt(s.substring(prefix.length()));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private void computeFrameMatrices(
        LevelRenderState levelRenderState,
        CameraRenderState cameraState,
        boolean zZeroToOne
    ) {
        gbufferModelView.set(cameraState.viewRotationMatrix);
        gbufferModelView.invert(gbufferModelViewInv);

        gbufferProj.set(cameraState.projectionMatrix);
        gbufferProj.invert(gbufferProjInv);
        if (!zZeroToOne) {
            Matrix4f depthRemap = new Matrix4f().translate(0.0f, 0.0f, -1.0f).scale(1.0f, 1.0f, 2.0f);
            gbufferProjInv.mul(depthRemap);
        }

        float sunAngleRad = levelRenderState.skyRenderState.sunAngle;
        float sunRotRad = sunPathRotationDegrees * ((float) Math.PI / 180.0f);
        Vector3f celestial = new Vector3f(0.0f, 1.0f, 0.0f)
            .rotateZ(sunRotRad)
            .rotateX(sunAngleRad)
            .rotateY((float) (-Math.PI * 0.5));
        if (celestial.y < 0.0f) {
            celestial.negate();
        }
        if (celestial.lengthSquared() < 1e-6f) {
            celestial.set(0.0f, 0.819152f, 0.573576f);
        } else {
            celestial.normalize();
        }
        sunWorldDir.set(celestial);

        gbufferModelView.transformDirection(
            sunWorldDir.x * 100.0f,
            sunWorldDir.y * 100.0f,
            sunWorldDir.z * 100.0f,
            sunViewPos
        );
        gbufferModelView.transformDirection(0.0f, 100.0f, 0.0f, upViewPos);

        float halfExtent = Math.min(96.0f, shadowDistance);
        float eyeDist = shadowDistance;
        Vector3f upAxis = Math.abs(sunWorldDir.y) > 0.98f
            ? new Vector3f(0.0f, 0.0f, 1.0f)
            : new Vector3f(0.0f, 1.0f, 0.0f);
        shadowModelView.setLookAt(
            sunWorldDir.x * eyeDist,
            sunWorldDir.y * eyeDist,
            sunWorldDir.z * eyeDist,
            0.0f,
            0.0f,
            0.0f,
            upAxis.x,
            upAxis.y,
            upAxis.z
        );
        shadowModelView.invert(shadowModelViewInv);

        float zNear = 1.0f;
        float zFar = eyeDist * 2.0f;
        shadowProjectionDevice.setOrtho(-halfExtent, halfExtent, -halfExtent, halfExtent, zFar, zNear, zZeroToOne);
        shadowProjectionZ01.setOrtho(-halfExtent, halfExtent, -halfExtent, halfExtent, zFar, zNear, true);
        shadowProjectionZ01.invert(shadowProjectionZ01Inv);

        shadowProjectionDevice.mul(shadowModelView, shadowDeviceMvp);
        shadowProjectionZ01.mul(shadowModelView, shadowMvpZ01);

        float rx = shadowModelView.m00();
        float ry = shadowModelView.m10();
        float rz = shadowModelView.m20();
        float ux = shadowModelView.m01();
        float uy = shadowModelView.m11();
        float uz = shadowModelView.m21();

        setPlane(0, rx, ry, rz, halfExtent);
        setPlane(1, -rx, -ry, -rz, halfExtent);
        setPlane(2, ux, uy, uz, halfExtent);
        setPlane(3, -ux, -uy, -uz, halfExtent);
        setPlane(4, sunWorldDir.x, sunWorldDir.y, sunWorldDir.z, eyeDist);
        setPlane(5, -sunWorldDir.x, -sunWorldDir.y, -sunWorldDir.z, eyeDist);
        setPlane(6, 1.0f, 0.0f, 0.0f, shadowDistance);
        setPlane(7, -1.0f, 0.0f, 0.0f, shadowDistance);
        setPlane(8, 0.0f, 1.0f, 0.0f, shadowDistance);
        setPlane(9, 0.0f, -1.0f, 0.0f, shadowDistance);
        setPlane(10, 0.0f, 0.0f, 1.0f, shadowDistance);
        setPlane(11, 0.0f, 0.0f, -1.0f, shadowDistance);
    }

    private void setPlane(int idx, float nx, float ny, float nz, float pw) {
        int base = idx << 2;
        shadowPlanes12[base] = nx;
        shadowPlanes12[base + 1] = ny;
        shadowPlanes12[base + 2] = nz;
        shadowPlanes12[base + 3] = pw;
    }

    private void writeBuiltinsStd140(
        ByteBuffer buf,
        int base,
        Matrix4f mv,
        Matrix4f proj,
        Matrix4f mvp,
        float chunkOffX,
        float chunkOffY,
        float chunkOffZ,
        float camX,
        float camY,
        float camZ,
        float frameTimeCounter
    ) {
        mv.get(base, buf);
        proj.get(base + 64, buf);
        mvp.get(base + 128, buf);

        buf.putFloat(base + 192, mv.m00());
        buf.putFloat(base + 196, mv.m01());
        buf.putFloat(base + 200, mv.m02());
        buf.putFloat(base + 204, 0.0f);
        buf.putFloat(base + 208, mv.m10());
        buf.putFloat(base + 212, mv.m11());
        buf.putFloat(base + 216, mv.m12());
        buf.putFloat(base + 220, 0.0f);
        buf.putFloat(base + 224, mv.m20());
        buf.putFloat(base + 228, mv.m21());
        buf.putFloat(base + 232, mv.m22());
        buf.putFloat(base + 236, 0.0f);

        buf.putFloat(base + 240, chunkOffX);
        buf.putFloat(base + 244, chunkOffY);
        buf.putFloat(base + 248, chunkOffZ);
        buf.putFloat(base + 252, 0.0f);

        buf.putFloat(base + 256, camX);
        buf.putFloat(base + 260, camY);
        buf.putFloat(base + 264, camZ);
        buf.putFloat(base + 268, frameTimeCounter);

        gbufferProjInv.get(base + 272, buf);
        gbufferModelViewInv.get(base + 336, buf);
        shadowMvpZ01.get(base + 400, buf);

        buf.putFloat(base + 464, sunWorldDir.x);
        buf.putFloat(base + 468, sunWorldDir.y);
        buf.putFloat(base + 472, sunWorldDir.z);
        buf.putFloat(base + 476, DEFAULT_SHADOW_BIAS);
    }

    private GpuBufferSlice writeProgramPackSlice(
        GpuBuffer uboBuf,
        ByteBuffer buf,
        int base,
        CompiledPassProgram prog,
        int width,
        int height,
        Vec3 camPos,
        float frameTimeCounter,
        LevelRenderState levelRenderState,
        CameraRenderState cameraState,
        LiveFrameUniforms live
    ) {
        if (!prog.usesPackUniforms() || prog.packLayout() == null || prog.packLayout().packUboTotalBytes() <= 0) {
            return null;
        }
        int totalBytes = prog.packLayout().packUboTotalBytes();
        for (int i = 0; i < totalBytes; i += 4) {
            buf.putInt(base + i, 0);
        }

        Vector3fc skyCol = levelRenderState.skyRenderState.skyColor;
        float skyR = skyCol != null ? skyCol.x() : 0.48f;
        float skyG = skyCol != null ? skyCol.y() : 0.66f;
        float skyB = skyCol != null ? skyCol.z() : 1.0f;
        Vector4f fogCol = cameraState.fogData.color;
        float farPlane = cameraState.depthFar > 0.0f ? cameraState.depthFar : 128.0f;

        for (ReflectedUniformVar uv : prog.packLayout().uniforms()) {
            int off = base + uv.std140Offset();
            switch (uv.name()) {
                case "sunPosition", "shadowLightPosition" -> putVec3IfRoom(buf, off, uv.std140Size(), sunViewPos.x, sunViewPos.y, sunViewPos.z);
                case "moonPosition" -> putVec3IfRoom(buf, off, uv.std140Size(), -sunViewPos.x, -sunViewPos.y, -sunViewPos.z);
                case "upPosition" -> putVec3IfRoom(buf, off, uv.std140Size(), upViewPos.x, upViewPos.y, upViewPos.z);
                case "cameraPosition" -> putVec3IfRoom(buf, off, uv.std140Size(), (float) camPos.x, (float) camPos.y, (float) camPos.z);
                case "skyColor" -> putVec3IfRoom(buf, off, uv.std140Size(), skyR, skyG, skyB);
                case "fogColor" -> {
                    if (uv.std140Size() >= 16) {
                        buf.putFloat(off, fogCol.x);
                        buf.putFloat(off + 4, fogCol.y);
                        buf.putFloat(off + 8, fogCol.z);
                        buf.putFloat(off + 12, fogCol.w);
                    } else {
                        putVec3IfRoom(buf, off, uv.std140Size(), fogCol.x, fogCol.y, fogCol.z);
                    }
                }
                case "viewWidth" -> putFloatIfRoom(buf, off, uv.std140Size(), (float) width);
                case "viewHeight" -> putFloatIfRoom(buf, off, uv.std140Size(), (float) height);
                case "aspectRatio" -> putFloatIfRoom(buf, off, uv.std140Size(), (float) width / (float) Math.max(1, height));
                case "near" -> putFloatIfRoom(buf, off, uv.std140Size(), 0.05f);
                case "far" -> putFloatIfRoom(buf, off, uv.std140Size(), farPlane);
                case "rainStrength" -> putFloatIfRoom(buf, off, uv.std140Size(), live.rainStrength());
                case "wetness" -> putFloatIfRoom(buf, off, uv.std140Size(), live.wetness());
                case "thunderStrength" -> putFloatIfRoom(buf, off, uv.std140Size(), live.thunderStrength());
                case "nightVision" -> putFloatIfRoom(buf, off, uv.std140Size(), live.nightVision());
                case "blindness" -> putFloatIfRoom(buf, off, uv.std140Size(), live.blindness());
                case "darknessFactor" -> putFloatIfRoom(buf, off, uv.std140Size(), live.darknessFactor());
                case "eyeBrightness" -> putIvec2IfRoom(buf, off, uv.std140Size(), live.eyeBrightnessX(), live.eyeBrightnessY());
                case "heldBlockLightValue" -> putIntIfRoom(buf, off, uv.std140Size(), live.heldBlockLightValue());
                case "isEyeInWater" -> putIntIfRoom(buf, off, uv.std140Size(), live.isEyeInWater());
                case "moonPhase" -> putIntIfRoom(buf, off, uv.std140Size(), live.moonPhase());
                case "frameCounter" -> putIntIfRoom(buf, off, uv.std140Size(), live.frameCounter());
                case "sunAngle", "shadowAngle" -> putFloatIfRoom(buf, off, uv.std140Size(), levelRenderState.skyRenderState.sunAngle);
                case "frameTimeCounter" -> putFloatIfRoom(buf, off, uv.std140Size(), frameTimeCounter);
                case "exposure", "shadowLightStrength" -> putFloatIfRoom(buf, off, uv.std140Size(), 1.0f);
                case "worldTime" -> putIntIfRoom(buf, off, uv.std140Size(), live.worldTime());
                case "gbufferProjection" -> putMat4IfRoom(buf, off, uv.std140Size(), gbufferProj);
                case "gbufferProjectionInverse" -> putMat4IfRoom(buf, off, uv.std140Size(), gbufferProjInv);
                case "gbufferModelView" -> putMat4IfRoom(buf, off, uv.std140Size(), gbufferModelView);
                case "gbufferModelViewInverse" -> putMat4IfRoom(buf, off, uv.std140Size(), gbufferModelViewInv);
                case "shadowModelView" -> putMat4IfRoom(buf, off, uv.std140Size(), shadowModelView);
                case "shadowModelViewInverse" -> putMat4IfRoom(buf, off, uv.std140Size(), shadowModelViewInv);
                case "shadowProjection" -> putMat4IfRoom(buf, off, uv.std140Size(), shadowProjectionZ01);
                case "shadowProjectionInverse" -> putMat4IfRoom(buf, off, uv.std140Size(), shadowProjectionZ01Inv);
                case "shadowModelViewProjection" -> putMat4IfRoom(buf, off, uv.std140Size(), shadowMvpZ01);
                default -> {}
            }
        }
        return uboBuf.slice(base, totalBytes);
    }

    private static void putIntIfRoom(ByteBuffer buf, int off, int size, int v) {
        if (size >= 4) {
            buf.putInt(off, v);
        }
    }

    private static void putIvec2IfRoom(ByteBuffer buf, int off, int size, int x, int y) {
        if (size >= 8) {
            buf.putInt(off, x);
            buf.putInt(off + 4, y);
        }
    }

    private static void putFloatIfRoom(ByteBuffer buf, int off, int size, float v) {
        if (size >= 4) {
            buf.putFloat(off, v);
        }
    }

    private static void putVec3IfRoom(ByteBuffer buf, int off, int size, float x, float y, float z) {
        if (size >= 12) {
            buf.putFloat(off, x);
            buf.putFloat(off + 4, y);
            buf.putFloat(off + 8, z);
        }
    }

    private static void putMat4IfRoom(ByteBuffer buf, int off, int size, Matrix4f m) {
        if (size >= 64) {
            m.get(off, buf);
        }
    }

    private void ensureCandidateArrays(int required) {
        if (required <= candSections.length) {
            return;
        }
        int nextCap = Math.max(256, Integer.highestOneBit(required - 1) << 1);
        candSections = new SectionRenderDispatcher.RenderSection[nextCap];
        candMinX = new double[nextCap];
        candMinY = new double[nextCap];
        candMinZ = new double[nextCap];
        candMaxX = new double[nextCap];
        candMaxY = new double[nextCap];
        candMaxZ = new double[nextCap];
        casterFlags = new byte[nextCap];
    }

    private void ensureShadowSectionRing(int requiredDraws) {
        if (shadowSectionRing != null && requiredDraws <= shadowSectionCapacity) {
            return;
        }
        if (shadowSectionRing != null) {
            shadowSectionRing.close();
            shadowSectionRing = null;
        }
        int nextCap = Math.max(256, Integer.highestOneBit(Math.max(1, requiredDraws - 1)) << 1);
        int byteSize = nextCap * uboAlignment;
        shadowSectionRing = new MappableRingBuffer(() -> "Anvil Shadow ChunkSection UBO", UBO_RING_USAGE, byteSize);
        shadowSectionCapacity = nextCap;
    }

    private void destroyColorBanks() {
        for (int i = 0; i < COLOR_SLOT_COUNT; i++) {
            if (colorViewA[i] != null) {
                colorViewA[i].close();
                colorViewA[i] = null;
            }
            if (colorBankA[i] != null) {
                colorBankA[i].close();
                colorBankA[i] = null;
            }
            if (colorViewB[i] != null) {
                colorViewB[i].close();
                colorViewB[i] = null;
            }
            if (colorBankB[i] != null) {
                colorBankB[i].close();
                colorBankB[i] = null;
            }
        }
        colorWidth = 0;
        colorHeight = 0;
    }

    private static int alignUp(int v, int alignment) {
        int mask = alignment - 1;
        return (v + mask) & ~mask;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        destroyColorBanks();
        for (GpuTextureView v : customTextureViews.values()) {
            v.close();
        }
        customTextureViews.clear();
        for (GpuTexture t : customTextures.values()) {
            t.close();
        }
        customTextures.clear();
        for (int i = 0; i < SHADOW_COLOR_SLOT_COUNT; i++) {
            if (shadowColorViews[i] != null) {
                shadowColorViews[i].close();
                shadowColorViews[i] = null;
            }
            if (shadowColorTextures[i] != null) {
                shadowColorTextures[i].close();
                shadowColorTextures[i] = null;
            }
        }
        if (shadowSectionRing != null) {
            shadowSectionRing.close();
            shadowSectionRing = null;
        }
        passUniformRing.close();
        if (noiseTextureView != null) {
            noiseTextureView.close();
            noiseTextureView = null;
        }
        if (noiseTexture != null) {
            noiseTexture.close();
            noiseTexture = null;
        }
        if (fallbackBlackView != null) {
            fallbackBlackView.close();
            fallbackBlackView = null;
        }
        if (fallbackBlackTexture != null) {
            fallbackBlackTexture.close();
            fallbackBlackTexture = null;
        }
        if (shadowDepthView != null) {
            shadowDepthView.close();
            shadowDepthView = null;
        }
        if (shadowDepthTexture != null) {
            shadowDepthTexture.close();
            shadowDepthTexture = null;
        }
        if (finalProgram != null) {
            finalProgram.close();
        }
        for (CompiledPassProgram cp : compositePrograms) {
            cp.close();
        }
        if (shadowProgram != null) {
            shadowProgram.close();
        }
    }
}
