package dev.itsuki.anvil.harness.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.minecraft.client.CameraType;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ParticleStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public final class DeterministicClientScene {
    public static final double CAMERA_X = 8.5;
    public static final double CAMERA_EYE_Y = 66.0;
    public static final double CAMERA_Z = 8.5;
    public static final float CAMERA_YAW = 0.0f;
    public static final float CAMERA_PITCH = 10.0f;

    private DeterministicClientScene() {}

    public record SceneInfo(
        SectionPos caveSectionPos,
        int caveOpaqueBlockCount,
        SectionPos translucentSectionPos,
        List<UUID> foregroundArmorStandIds,
        List<BlockPos> foregroundChestPositions,
        List<BlockPos> foregroundSignPositions,
        List<UUID> occludedArmorStandIds,
        List<BlockPos> occludedChestPositions,
        Path syntheticShaderpackZip
    ) {}

    public static void configureClientOptions(Minecraft mc) {
        mc.options.enableVsync().set(false);
        mc.options.framerateLimit().set(Options.UNLIMITED_FRAMERATE_CUTOFF);
        mc.options.fov().set(70);
        mc.options.fovEffectScale().set(0.0);
        mc.options.screenEffectScale().set(0.0);
        mc.options.renderDistance().set(5);
        mc.options.simulationDistance().set(5);
        mc.options.bobView().set(false);
        mc.options.chunkSectionFadeInTime().set(0.0);
        mc.options.cloudStatus().set(CloudStatus.OFF);
        mc.options.particles().set(ParticleStatus.MINIMAL);
        mc.options.setCameraType(CameraType.FIRST_PERSON);
        mc.gameRenderer.setRenderBlockOutline(false);
        if (!mc.gui.hud.isHidden()) {
            mc.gui.hud.toggle();
        }
        if (mc.level != null) {
            mc.level.setRainLevel(0.0f);
            mc.level.setThunderLevel(0.0f);
            mc.level.setSkyFlashTime(0);
        }
        if (mc.player != null) {
            double feetY = CAMERA_EYE_Y - mc.player.getEyeHeight();
            mc.player.getAbilities().mayfly = true;
            mc.player.getAbilities().flying = true;
            mc.player.setNoGravity(true);
            mc.player.setDeltaMovement(Vec3.ZERO);
            mc.player.absSnapTo(CAMERA_X, feetY, CAMERA_Z, CAMERA_YAW, CAMERA_PITCH);
            mc.player.setYHeadRot(CAMERA_YAW);
            mc.player.setYBodyRot(CAMERA_YAW);
            mc.player.yHeadRotO = CAMERA_YAW;
            mc.player.yBodyRotO = CAMERA_YAW;
        }
    }

    public static SceneInfo populateServerWorld(ServerLevel level, ServerPlayer player, Path shaderpackOutDir) throws IOException {
        GameRules rules = level.getGameRules();
        rules.set(GameRules.ADVANCE_TIME, Boolean.FALSE, level.getServer());
        rules.set(GameRules.ADVANCE_WEATHER, Boolean.FALSE, level.getServer());
        rules.set(GameRules.SPAWN_MOBS, Boolean.FALSE, level.getServer());
        rules.set(GameRules.RANDOM_TICK_SPEED, Integer.valueOf(0), level.getServer());
        level.dimensionType().defaultClock().ifPresent(clock -> {
            level.getServer().clockManager().setPaused(clock, true);
            level.getServer().clockManager().setTotalTicks(clock, 6000L);
        });
        level.resetWeatherCycle();
        level.setRainLevel(0.0f);
        level.setThunderLevel(0.0f);

        AABB clearBox = new AABB(-64.0, -64.0, -64.0, 96.0, 160.0, 96.0);
        for (Entity existing : level.getEntities(player, clearBox, e -> !(e instanceof ServerPlayer))) {
            existing.discard();
        }

        BlockState stone = Blocks.STONE.defaultBlockState();
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState water = Blocks.WATER.defaultBlockState();

        for (int x = -18; x <= 28; x++) {
            for (int z = -2; z <= 38; z++) {
                level.setBlock(new BlockPos(x, 63, z), stone, Block.UPDATE_CLIENTS);
            }
        }

        for (int x = 6; x <= 10; x++) {
            for (int z = 1; z <= 4; z++) {
                level.setBlock(new BlockPos(x, 61, z), stone, Block.UPDATE_CLIENTS);
                boolean rim = (x == 6 || x == 10 || z == 1 || z == 4);
                level.setBlock(new BlockPos(x, 62, z), rim ? stone : water, Block.UPDATE_CLIENTS);
                if (!rim) {
                    level.setBlock(new BlockPos(x, 63, z), Blocks.STAINED_GLASS.cyan().defaultBlockState(), Block.UPDATE_CLIENTS);
                }
            }
        }

        SectionPos caveSec = SectionPos.of(-1, 4, 1);
        for (int x = -15; x <= -2; x++) {
            for (int y = 64; y <= 76; y++) {
                for (int z = 16; z <= 29; z++) {
                    level.setBlock(new BlockPos(x, y, z), stone, Block.UPDATE_CLIENTS);
                }
            }
        }
        for (int x = -15; x <= -2; x++) {
            for (int y = 65; y <= 67; y++) {
                for (int z = 21; z <= 23; z++) {
                    level.setBlock(new BlockPos(x, y, z), air, Block.UPDATE_CLIENTS);
                }
            }
        }
        for (int x = -10; x <= -8; x++) {
            for (int y = 65; y <= 76; y++) {
                for (int z = 21; z <= 23; z++) {
                    level.setBlock(new BlockPos(x, y, z), air, Block.UPDATE_CLIENTS);
                }
            }
        }
        for (int x = -10; x <= -8; x++) {
            for (int y = 65; y <= 67; y++) {
                for (int z = 16; z <= 29; z++) {
                    level.setBlock(new BlockPos(x, y, z), air, Block.UPDATE_CLIENTS);
                }
            }
        }

        int caveOpaqueCount = countSolidRenderBlocksInSection(level, caveSec);
        if (caveOpaqueCount < 512) {
            throw new AssertionError("Expected >= 512 opaque blocks in cave section, got " + caveOpaqueCount);
        }

        SectionPos translucentSec = SectionPos.of(0, 4, 1);
        BlockState redGlass = Blocks.STAINED_GLASS.red().defaultBlockState();
        BlockState blueGlass = Blocks.STAINED_GLASS.blue().defaultBlockState();
        BlockState yellowGlass = Blocks.STAINED_GLASS.yellow().defaultBlockState();
        BlockState cyanGlass = Blocks.STAINED_GLASS.cyan().defaultBlockState();
        BlockState ice = Blocks.ICE.defaultBlockState();

        for (int x = 3; x <= 7; x++) {
            for (int y = 64; y <= 66; y++) {
                level.setBlock(new BlockPos(x, y, 14), redGlass, Block.UPDATE_CLIENTS);
                level.setBlock(new BlockPos(x + 1, y, 16), blueGlass, Block.UPDATE_CLIENTS);
                level.setBlock(new BlockPos(x + 2, y, 18), yellowGlass, Block.UPDATE_CLIENTS);
            }
        }
        for (int x = 3; x <= 9; x++) {
            for (int z = 19; z <= 20; z++) {
                level.setBlock(new BlockPos(x, 64, z), ((x + z) & 1) == 0 ? ice : cyanGlass, Block.UPDATE_CLIENTS);
            }
        }

        List<UUID> foregroundStands = new ArrayList<>(8);
        for (int i = 0; i < 8; i++) {
            double sx = 10.5 + (i % 4) * 1.25;
            double sz = 12.5 + (i / 4) * 2.0;
            ArmorStand stand = new ArmorStand(level, sx, 64.0, sz);
            stand.setNoGravity(true);
            stand.setShowArms(true);
            stand.setYRot(180.0f);
            stand.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.DIAMOND_HELMET));
            stand.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
            stand.setItemSlot(EquipmentSlot.LEGS, new ItemStack(Items.GOLDEN_LEGGINGS));
            stand.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.LEATHER_BOOTS));
            stand.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_SWORD));
            level.addFreshEntity(stand);
            foregroundStands.add(stand.getUUID());
        }

        List<BlockPos> foregroundChests = new ArrayList<>(4);
        for (int i = 0; i < 4; i++) {
            BlockPos pos = new BlockPos(10 + i, 64, 17);
            level.setBlock(pos, Blocks.CHEST.defaultBlockState(), Block.UPDATE_ALL);
            foregroundChests.add(pos);
        }

        List<BlockPos> foregroundSigns = new ArrayList<>(4);
        List<Component> signLines = List.of(
            Component.literal("ANVIL"),
            Component.literal("PHASE2"),
            Component.literal("CLIENT"),
            Component.literal("SPINE")
        );
        SignText signText = new SignText(signLines, signLines, DyeColor.BLACK, false);
        for (int i = 0; i < 4; i++) {
            BlockPos pos = new BlockPos(10 + i, 64, 11);
            level.setBlock(pos, Blocks.OAK_SIGN.defaultBlockState(), Block.UPDATE_ALL);
            BlockEntity be = level.getBlockEntity(pos);
            if (be instanceof SignBlockEntity signBe) {
                signBe.setText(signText, SignTextSlot.FRONT);
                signBe.setChanged();
            }
            foregroundSigns.add(pos);
        }

        for (int x = 1; x <= 17; x++) {
            for (int y = 64; y <= 72; y++) {
                for (int z = 21; z <= 22; z++) {
                    level.setBlock(new BlockPos(x, y, z), stone, Block.UPDATE_CLIENTS);
                }
            }
        }

        List<UUID> occludedStands = new ArrayList<>(64);
        for (int i = 0; i < 64; i++) {
            int gx = i % 8;
            int gz = (i / 8) % 4;
            int gy = i / 32;
            double ox = 5.5 + gx * 1.0;
            double oy = 64.0 + gy * 2.0;
            double oz = 25.5 + gz * 1.0;
            ArmorStand hidden = new ArmorStand(level, ox, oy, oz);
            hidden.setNoGravity(true);
            hidden.setYRot(180.0f);
            hidden.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.DIAMOND_HELMET));
            level.addFreshEntity(hidden);
            occludedStands.add(hidden.getUUID());
        }

        List<BlockPos> occludedChests = new ArrayList<>(16);
        for (int i = 0; i < 16; i++) {
            BlockPos pos = new BlockPos(5 + (i % 8), 64, 29 + (i / 8));
            level.setBlock(pos, Blocks.CHEST.defaultBlockState(), Block.UPDATE_ALL);
            occludedChests.add(pos);
        }

        player.setGameMode(GameType.CREATIVE);
        player.getAbilities().mayfly = true;
        player.getAbilities().flying = true;
        player.onUpdateAbilities();
        player.setNoGravity(true);
        player.setDeltaMovement(Vec3.ZERO);
        double feetY = CAMERA_EYE_Y - player.getEyeHeight();
        player.teleportTo(level, CAMERA_X, feetY, CAMERA_Z, Set.of(), CAMERA_YAW, CAMERA_PITCH, true);
        player.setYHeadRot(CAMERA_YAW);
        player.setYBodyRot(CAMERA_YAW);

        Path shaderZip = writeSyntheticShaderpackZip(shaderpackOutDir);

        return new SceneInfo(
            caveSec,
            caveOpaqueCount,
            translucentSec,
            Collections.unmodifiableList(foregroundStands),
            Collections.unmodifiableList(foregroundChests),
            Collections.unmodifiableList(foregroundSigns),
            Collections.unmodifiableList(occludedStands),
            Collections.unmodifiableList(occludedChests),
            shaderZip
        );
    }

    private static int countSolidRenderBlocksInSection(BlockGetter level, SectionPos section) {
        int baseX = section.minBlockX();
        int baseY = section.minBlockY();
        int baseZ = section.minBlockZ();
        int count = 0;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int dy = 0; dy < 16; dy++) {
            for (int dz = 0; dz < 16; dz++) {
                for (int dx = 0; dx < 16; dx++) {
                    cursor.set(baseX + dx, baseY + dy, baseZ + dz);
                    BlockState st = level.getBlockState(cursor);
                    if (st.isSolidRender()) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    private static Path writeSyntheticShaderpackZip(Path dir) throws IOException {
        Files.createDirectories(dir);
        Path zipPath = dir.resolve("anvil-test-pack.zip");
        String slash = String.valueOf((char) 47);
        String star = String.valueOf((char) 42);
        String blockOpen = slash + star;
        String blockClose = star + slash;

        String props = String.join(
            "\n",
            "shadowMapResolution=2048",
            "shadowDistance=128.0",
            "sunPathRotation=-35.0",
            "ambientOcclusionLevel=0.8",
            "profile.HIGH=SHADOWS \\",
            "  BLOOM",
            ""
        );
        String lightingLib = String.join(
            "\n",
            "vec3 anvilApplyLighting(vec3 color, float strength) {",
            "    return color * strength;",
            "}",
            ""
        );
        String terrainVsh = String.join(
            "\n",
            "#version 120",
            "attribute vec4 mc_Entity;",
            "varying vec2 texcoord;",
            "void main() {",
            "    texcoord = gl_MultiTexCoord0.xy;",
            "    gl_Position = ftransform();",
            "}",
            ""
        );
        String terrainFsh = String.join(
            "\n",
            "#version 120",
            "#include \"/lib/lighting.glsl\"",
            "uniform sampler2D texture;",
            "varying vec2 texcoord;",
            blockOpen + " RENDERTARGETS: 0,1,3 " + blockClose,
            "const int shadowMapResolution = 2048;",
            "void main() {",
            "    vec4 sampleColor = texture2D(texture, texcoord);",
            "    gl_FragData[0] = vec4(anvilApplyLighting(sampleColor.rgb, 1.0), sampleColor.a);",
            "    gl_FragData[1] = vec4(0.5, 0.5, 1.0, 1.0);",
            "    gl_FragData[2] = vec4(1.0, 0.0, 0.0, 1.0);",
            "}",
            ""
        );

        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipPath), StandardCharsets.UTF_8)) {
            putZipEntry(zos, "shaders/shaders.properties", props);
            putZipEntry(zos, "shaders/lib/lighting.glsl", lightingLib);
            putZipEntry(zos, "shaders/gbuffers_terrain.vsh", terrainVsh);
            putZipEntry(zos, "shaders/gbuffers_terrain.fsh", terrainFsh);
        }
        return zipPath;
    }

    private static void putZipEntry(ZipOutputStream zos, String name, String content) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(0L);
        zos.putNextEntry(entry);
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }
}
