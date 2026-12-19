package dev.itsuki.anvil.server.tick;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ExplosionDamageCalculator;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;

public final class AnvilExplosionHelper {
    public static final float MAX_NATIVE_RADIUS = 12.0F;

    private AnvilExplosionHelper() {}

    public static boolean canUseNative(ExplosionDamageCalculator calculator, float radius) {
        return calculator != null
            && calculator.getClass() == ExplosionDamageCalculator.class
            && radius > 0.0F
            && radius <= MAX_NATIVE_RADIUS
            && ExplosionNative.current() != null;
    }

    public static List<BlockPos> calculateExplodedPositionsNative(
        ServerLevel level,
        Vec3 center,
        float radius
    ) {
        float maxStrength = radius * 1.3F;
        int reach = Mth.ceil(maxStrength / 0.22500001F * 0.30000001192092896D) + 2;
        int cx = Mth.floor(center.x);
        int cy = Mth.floor(center.y);
        int cz = Mth.floor(center.z);
        int originX = cx - reach;
        int originY = cy - reach;
        int originZ = cz - reach;
        int size = reach * 2 + 1;
        int gridLen = size * size * size;
        if (gridLen <= 0 || gridLen > 262_144) {
            return null;
        }

        RandomSource random = level.getRandom();
        int[] strengths = new int[ExplosionLayouts.ANVIL_EXPLOSION_RAY_COUNT];
        for (int i = 0; i < ExplosionLayouts.ANVIL_EXPLOSION_RAY_COUNT; i++) {
            float s = radius * (0.7F + random.nextFloat() * 0.6F);
            strengths[i] = Float.floatToRawIntBits(s);
        }

        int[] resistanceBits = new int[gridLen];
        byte[] flags = new byte[gridLen];

        int minChunkX = SectionPos.blockToSectionCoord(originX);
        int maxChunkX = SectionPos.blockToSectionCoord(originX + size - 1);
        int minChunkZ = SectionPos.blockToSectionCoord(originZ);
        int maxChunkZ = SectionPos.blockToSectionCoord(originZ + size - 1);
        int minWorldY = level.getMinY();
        int maxWorldY = level.getMaxY();

        int strideY = size * size;
        for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
            int bxStart = Math.max(originX, chunkX << 4);
            int bxEnd = Math.min(originX + size - 1, (chunkX << 4) + 15);
            for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
                LevelChunk chunk = level.getChunk(chunkX, chunkZ);
                int bzStart = Math.max(originZ, chunkZ << 4);
                int bzEnd = Math.min(originZ + size - 1, (chunkZ << 4) + 15);
                for (int by = originY; by < originY + size; by++) {
                    if (by < minWorldY || by > maxWorldY) {
                        continue;
                    }
                    int sectionIdx = level.getSectionIndex(by);
                    LevelChunkSection section = chunk.getSection(sectionIdx);
                    int ry = by - originY;
                    int yBase = ry * strideY;
                    int ly = by & 15;
                    boolean empty = section == null || section.hasOnlyAir();
                    for (int bz = bzStart; bz <= bzEnd; bz++) {
                        int rz = bz - originZ;
                        int zBase = yBase + rz * size;
                        int lz = bz & 15;
                        if (empty) {
                            for (int bx = bxStart; bx <= bxEnd; bx++) {
                                int idx = zBase + (bx - originX);
                                flags[idx] = (byte) (ExplosionLayouts.ANVIL_EXPLOSION_FLAG_IN_BOUNDS | ExplosionLayouts.ANVIL_EXPLOSION_FLAG_DESTRUCTIBLE);
                            }
                            continue;
                        }
                        for (int bx = bxStart; bx <= bxEnd; bx++) {
                            int lx = bx & 15;
                            BlockState bs = section.getBlockState(lx, ly, lz);
                            FluidState fs = bs.getFluidState();
                            int idx = zBase + (bx - originX);
                            byte f = (byte) (ExplosionLayouts.ANVIL_EXPLOSION_FLAG_IN_BOUNDS | ExplosionLayouts.ANVIL_EXPLOSION_FLAG_DESTRUCTIBLE);
                            if (!bs.isAir() || !fs.isEmpty()) {
                                float res = Math.max(bs.getBlock().getExplosionResistance(), fs.getExplosionResistance());
                                resistanceBits[idx] = Float.floatToRawIntBits(res);
                                f |= ExplosionLayouts.ANVIL_EXPLOSION_FLAG_HAS_RESISTANCE;
                            }
                            flags[idx] = f;
                        }
                    }
                }
            }
        }

        int[] hitIndices = ExplosionNative.runBatch(
            center.x,
            center.y,
            center.z,
            originX,
            originY,
            originZ,
            size,
            size,
            size,
            strengths,
            resistanceBits,
            flags,
            ExplosionNative.activeFaultMode()
        );
        if (hitIndices == null) {
            return null;
        }

        List<BlockPos> out = new ArrayList<>(hitIndices.length);
        for (int i = 0; i < hitIndices.length; i++) {
            int idx = hitIndices[i];
            int ry = idx / strideY;
            int rem = idx - ry * strideY;
            int rz = rem / size;
            int rx = rem - rz * size;
            out.add(new BlockPos(originX + rx, originY + ry, originZ + rz));
        }
        return out;
    }

    public static Set<Integer> raycastReferenceIndices(
        double centerX,
        double centerY,
        double centerZ,
        int originX,
        int originY,
        int originZ,
        int sizeX,
        int sizeY,
        int sizeZ,
        int[] rayStrengthsF32Bits,
        int[] gridResistanceF32Bits,
        byte[] gridFlags
    ) {
        Set<Integer> hits = new HashSet<>();
        int strideY = sizeZ * sizeX;
        int rayIdx = 0;
        for (int j = 0; j < 16; j++) {
            for (int k = 0; k < 16; k++) {
                for (int l = 0; l < 16; l++) {
                    if (j != 0 && j != 15 && k != 0 && k != 15 && l != 0 && l != 15) {
                        continue;
                    }
                    double d = (double) ((float) j / 15.0F * 2.0F - 1.0F);
                    double e = (double) ((float) k / 15.0F * 2.0F - 1.0F);
                    double f = (double) ((float) l / 15.0F * 2.0F - 1.0F);
                    double len = Math.sqrt(d * d + e * e + f * f);
                    d /= len;
                    e /= len;
                    f /= len;
                    float strength = Float.intBitsToFloat(rayStrengthsF32Bits[rayIdx++]);
                    double x = centerX;
                    double y = centerY;
                    double z = centerZ;
                    while (strength > 0.0F) {
                        int bx = Mth.floor(x);
                        int by = Mth.floor(y);
                        int bz = Mth.floor(z);
                        int rx = bx - originX;
                        int ry = by - originY;
                        int rz = bz - originZ;
                        int idx = ry * strideY + rz * sizeX + rx;
                        byte flags = gridFlags[idx];
                        if ((flags & ExplosionLayouts.ANVIL_EXPLOSION_FLAG_IN_BOUNDS) == 0) {
                            break;
                        }
                        if ((flags & ExplosionLayouts.ANVIL_EXPLOSION_FLAG_HAS_RESISTANCE) != 0) {
                            float res = Float.intBitsToFloat(gridResistanceF32Bits[idx]);
                            strength -= (res + 0.3F) * 0.3F;
                        }
                        if (strength > 0.0F && (flags & ExplosionLayouts.ANVIL_EXPLOSION_FLAG_DESTRUCTIBLE) != 0) {
                            hits.add(idx);
                        }
                        x += d * 0.30000001192092896D;
                        y += e * 0.30000001192092896D;
                        z += f * 0.30000001192092896D;
                        strength -= 0.22500001F;
                    }
                }
            }
        }
        return hits;
    }
}
