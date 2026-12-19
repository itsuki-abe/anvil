package dev.itsuki.anvil.client.ebe;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.state.properties.ChestType;
import org.joml.Vector3f;

public final class AnvilEbeQuadBuilder {
    public enum ChestVariant {
        NORMAL,
        TRAPPED,
        ENDER
    }

    private AnvilEbeQuadBuilder() {}

    public static Identifier chestSpriteId(ChestVariant variant, ChestType chestType) {
        if (variant == ChestVariant.ENDER) {
            return Identifier.withDefaultNamespace("entity/chest/ender");
        }
        String base = variant == ChestVariant.TRAPPED ? "entity/chest/trapped" : "entity/chest/normal";
        if (chestType == ChestType.LEFT) {
            return Identifier.withDefaultNamespace(base + "_left");
        }
        if (chestType == ChestType.RIGHT) {
            return Identifier.withDefaultNamespace(base + "_right");
        }
        return Identifier.withDefaultNamespace(base);
    }

    public static Identifier shulkerSpriteId(DyeColor color) {
        if (color == null) {
            return Identifier.withDefaultNamespace("entity/shulker/shulker");
        }
        return Identifier.withDefaultNamespace("entity/shulker/shulker_" + color.getName());
    }

    public static Identifier bellSpriteId() {
        return Identifier.withDefaultNamespace("entity/bell/bell_body");
    }

    public static Identifier decoratedPotBaseSpriteId() {
        return Identifier.withDefaultNamespace("entity/decorated_pot/decorated_pot_base");
    }

    public static Identifier decoratedPotSideSpriteId() {
        return Identifier.withDefaultNamespace("entity/decorated_pot/decorated_pot_side");
    }

    public static List<BakedQuad> buildChestQuads(
        ChestType chestType,
        Direction facing,
        TextureAtlasSprite sprite,
        float u0,
        float v0,
        float u1,
        float v1
    ) {
        BakedQuad.MaterialInfo mat = solidMaterial(sprite);
        List<BakedQuad> out = new ArrayList<>(18);
        int yRot = horizontalYRotSteps(facing);
        if (chestType == ChestType.LEFT) {
            addBox(out, 0.0F, 0.0F, 1.0F, 15.0F, 10.0F, 14.0F, 0.0F, 19.0F, 64.0F, 64.0F, Direction.WEST, yRot, u0, v0, u1, v1, mat);
            addBox(out, 0.0F, 9.0F, 1.0F, 15.0F, 5.0F, 14.0F, 0.0F, 0.0F, 64.0F, 64.0F, Direction.WEST, yRot, u0, v0, u1, v1, mat);
            addBox(out, 0.0F, 7.0F, 15.0F, 1.0F, 4.0F, 1.0F, 0.0F, 0.0F, 64.0F, 64.0F, Direction.WEST, yRot, u0, v0, u1, v1, mat);
        } else if (chestType == ChestType.RIGHT) {
            addBox(out, 1.0F, 0.0F, 1.0F, 15.0F, 10.0F, 14.0F, 0.0F, 19.0F, 64.0F, 64.0F, Direction.EAST, yRot, u0, v0, u1, v1, mat);
            addBox(out, 1.0F, 9.0F, 1.0F, 15.0F, 5.0F, 14.0F, 0.0F, 0.0F, 64.0F, 64.0F, Direction.EAST, yRot, u0, v0, u1, v1, mat);
            addBox(out, 15.0F, 7.0F, 15.0F, 1.0F, 4.0F, 1.0F, 0.0F, 0.0F, 64.0F, 64.0F, Direction.EAST, yRot, u0, v0, u1, v1, mat);
        } else {
            addBox(out, 1.0F, 0.0F, 1.0F, 14.0F, 10.0F, 14.0F, 0.0F, 19.0F, 64.0F, 64.0F, null, yRot, u0, v0, u1, v1, mat);
            addBox(out, 1.0F, 9.0F, 1.0F, 14.0F, 5.0F, 14.0F, 0.0F, 0.0F, 64.0F, 64.0F, null, yRot, u0, v0, u1, v1, mat);
            addBox(out, 7.0F, 7.0F, 15.0F, 2.0F, 4.0F, 1.0F, 0.0F, 0.0F, 64.0F, 64.0F, null, yRot, u0, v0, u1, v1, mat);
        }
        return out;
    }

    public static List<BakedQuad> buildShulkerQuads(
        Direction facing,
        TextureAtlasSprite sprite,
        float u0,
        float v0,
        float u1,
        float v1
    ) {
        BakedQuad.MaterialInfo mat = solidMaterial(sprite);
        List<BakedQuad> out = new ArrayList<>(12);
        addShulkerBox(out, 0.0F, 0.0F, 0.0F, 16.0F, 8.0F, 16.0F, 0.0F, 28.0F, 64.0F, 64.0F, facing, u0, v0, u1, v1, mat);
        addShulkerBox(out, 0.0F, 4.0F, 0.0F, 16.0F, 12.0F, 16.0F, 0.0F, 0.0F, 64.0F, 64.0F, facing, u0, v0, u1, v1, mat);
        return out;
    }

    public static List<BakedQuad> buildBellQuads(
        Direction facing,
        TextureAtlasSprite sprite,
        float u0,
        float v0,
        float u1,
        float v1
    ) {
        BakedQuad.MaterialInfo mat = solidMaterial(sprite);
        List<BakedQuad> out = new ArrayList<>(12);
        int yRot = horizontalYRotSteps(facing);
        addBox(out, 5.0F, 6.0F, 5.0F, 6.0F, 7.0F, 6.0F, 0.0F, 0.0F, 32.0F, 32.0F, null, yRot, u0, v0, u1, v1, mat);
        addBox(out, 4.0F, 4.0F, 4.0F, 8.0F, 2.0F, 8.0F, 0.0F, 13.0F, 32.0F, 32.0F, null, yRot, u0, v0, u1, v1, mat);
        return out;
    }

    public static List<BakedQuad> buildDecoratedPotQuads(
        Direction facing,
        TextureAtlasSprite baseSprite,
        float bu0,
        float bv0,
        float bu1,
        float bv1,
        TextureAtlasSprite sideSprite,
        float su0,
        float sv0,
        float su1,
        float sv1
    ) {
        BakedQuad.MaterialInfo baseMat = solidMaterial(baseSprite);
        BakedQuad.MaterialInfo sideMat = solidMaterial(sideSprite);
        List<BakedQuad> out = new ArrayList<>(12);
        int yRot = horizontalYRotSteps(facing);
        float x0 = 1.0F / 16.0F;
        float y0 = 0.0F;
        float z0 = 1.0F / 16.0F;
        float x1 = 15.0F / 16.0F;
        float y1 = 1.0F;
        float z1 = 15.0F / 16.0F;
        emitRotatedFace(out, Direction.DOWN, x0, y0, z0, x1, y1, z1, yRot, 0.0F, 0.0F, 14.0F, 14.0F, 32.0F, 32.0F, bu0, bv0, bu1, bv1, baseMat);
        emitRotatedFace(out, Direction.UP, x0, y0, z0, x1, y1, z1, yRot, 0.0F, 0.0F, 14.0F, 14.0F, 32.0F, 32.0F, bu0, bv0, bu1, bv1, baseMat);
        emitRotatedFace(out, Direction.NORTH, x0, y0, z0, x1, y1, z1, yRot, 1.0F, 0.0F, 15.0F, 16.0F, 16.0F, 16.0F, su0, sv0, su1, sv1, sideMat);
        emitRotatedFace(out, Direction.SOUTH, x0, y0, z0, x1, y1, z1, yRot, 1.0F, 0.0F, 15.0F, 16.0F, 16.0F, 16.0F, su0, sv0, su1, sv1, sideMat);
        emitRotatedFace(out, Direction.WEST, x0, y0, z0, x1, y1, z1, yRot, 1.0F, 0.0F, 15.0F, 16.0F, 16.0F, 16.0F, su0, sv0, su1, sv1, sideMat);
        emitRotatedFace(out, Direction.EAST, x0, y0, z0, x1, y1, z1, yRot, 1.0F, 0.0F, 15.0F, 16.0F, 16.0F, 16.0F, su0, sv0, su1, sv1, sideMat);
        addBox(out, 4.0F, 16.0F, 4.0F, 8.0F, 3.0F, 8.0F, 0.0F, 0.0F, 32.0F, 32.0F, null, yRot, bu0, bv0, bu1, bv1, baseMat);
        return out;
    }

    private static BakedQuad.MaterialInfo solidMaterial(TextureAtlasSprite sprite) {
        return new BakedQuad.MaterialInfo(
            sprite,
            ChunkSectionLayer.SOLID,
            null,
            null,
            null,
            -1,
            null,
            0
        );
    }

    private static int horizontalYRotSteps(Direction facing) {
        if (facing == null) {
            return 0;
        }
        return switch (facing) {
            case SOUTH -> 0;
            case WEST -> 1;
            case NORTH -> 2;
            case EAST -> 3;
            default -> 0;
        };
    }

    private static void addShulkerBox(
        List<BakedQuad> out,
        float x,
        float y,
        float z,
        float dx,
        float dy,
        float dz,
        float texU,
        float texV,
        float texW,
        float texH,
        Direction facing,
        float su0,
        float sv0,
        float su1,
        float sv1,
        BakedQuad.MaterialInfo mat
    ) {
        float x0 = x / 16.0F;
        float y0 = y / 16.0F;
        float z0 = z / 16.0F;
        float x1 = (x + dx) / 16.0F;
        float y1 = (y + dy) / 16.0F;
        float z1 = (z + dz) / 16.0F;
        emitFace(out, Direction.DOWN, x0, y0, z0, x1, y1, z1, facing, texU + dz + dx, texV, texU + dz + dx + dx, texV + dz, texW, texH, su0, sv0, su1, sv1, mat);
        emitFace(out, Direction.UP, x0, y0, z0, x1, y1, z1, facing, texU + dz, texV, texU + dz + dx, texV + dz, texW, texH, su0, sv0, su1, sv1, mat);
        emitFace(out, Direction.NORTH, x0, y0, z0, x1, y1, z1, facing, texU + dz, texV + dz, texU + dz + dx, texV + dz + dy, texW, texH, su0, sv0, su1, sv1, mat);
        emitFace(out, Direction.SOUTH, x0, y0, z0, x1, y1, z1, facing, texU + dz + dx + dz, texV + dz, texU + dz + dx + dz + dx, texV + dz + dy, texW, texH, su0, sv0, su1, sv1, mat);
        emitFace(out, Direction.WEST, x0, y0, z0, x1, y1, z1, facing, texU, texV + dz, texU + dz, texV + dz + dy, texW, texH, su0, sv0, su1, sv1, mat);
        emitFace(out, Direction.EAST, x0, y0, z0, x1, y1, z1, facing, texU + dz + dx, texV + dz, texU + dz + dx + dz, texV + dz + dy, texW, texH, su0, sv0, su1, sv1, mat);
    }

    private static void addBox(
        List<BakedQuad> out,
        float x,
        float y,
        float z,
        float dx,
        float dy,
        float dz,
        float texU,
        float texV,
        float texW,
        float texH,
        Direction omittedFace,
        int yRotSteps,
        float su0,
        float sv0,
        float su1,
        float sv1,
        BakedQuad.MaterialInfo mat
    ) {
        float x0 = x / 16.0F;
        float y0 = y / 16.0F;
        float z0 = z / 16.0F;
        float x1 = (x + dx) / 16.0F;
        float y1 = (y + dy) / 16.0F;
        float z1 = (z + dz) / 16.0F;
        if (omittedFace != Direction.DOWN) {
            emitRotatedFace(out, Direction.DOWN, x0, y0, z0, x1, y1, z1, yRotSteps, texU + dz + dx, texV, texU + dz + dx + dx, texV + dz, texW, texH, su0, sv0, su1, sv1, mat);
        }
        if (omittedFace != Direction.UP) {
            emitRotatedFace(out, Direction.UP, x0, y0, z0, x1, y1, z1, yRotSteps, texU + dz, texV, texU + dz + dx, texV + dz, texW, texH, su0, sv0, su1, sv1, mat);
        }
        if (omittedFace != Direction.NORTH) {
            emitRotatedFace(out, Direction.NORTH, x0, y0, z0, x1, y1, z1, yRotSteps, texU + dz, texV + dz, texU + dz + dx, texV + dz + dy, texW, texH, su0, sv0, su1, sv1, mat);
        }
        if (omittedFace != Direction.SOUTH) {
            emitRotatedFace(out, Direction.SOUTH, x0, y0, z0, x1, y1, z1, yRotSteps, texU + dz + dx + dz, texV + dz, texU + dz + dx + dz + dx, texV + dz + dy, texW, texH, su0, sv0, su1, sv1, mat);
        }
        if (omittedFace != Direction.WEST) {
            emitRotatedFace(out, Direction.WEST, x0, y0, z0, x1, y1, z1, yRotSteps, texU, texV + dz, texU + dz, texV + dz + dy, texW, texH, su0, sv0, su1, sv1, mat);
        }
        if (omittedFace != Direction.EAST) {
            emitRotatedFace(out, Direction.EAST, x0, y0, z0, x1, y1, z1, yRotSteps, texU + dz + dx, texV + dz, texU + dz + dx + dz, texV + dz + dy, texW, texH, su0, sv0, su1, sv1, mat);
        }
    }

    private static void emitRotatedFace(
        List<BakedQuad> out,
        Direction face,
        float x0,
        float y0,
        float z0,
        float x1,
        float y1,
        float z1,
        int yRotSteps,
        float pu0,
        float pv0,
        float pu1,
        float pv1,
        float texW,
        float texH,
        float su0,
        float sv0,
        float su1,
        float sv1,
        BakedQuad.MaterialInfo mat
    ) {
        Vector3f[] p = faceCorners(face, x0, y0, z0, x1, y1, z1);
        Direction rotDir = face;
        for (int i = 0; i < (yRotSteps & 3); i++) {
            if (rotDir.getAxis().isHorizontal()) { rotDir = rotDir.getClockWise(); }
            for (Vector3f v : p) {
                float cx = v.x - 0.5F;
                float cz = v.z - 0.5F;
                v.x = 0.5F - cz;
                v.z = 0.5F + cx;
            }
        }
        float u0 = lerp(su0, su1, pu0 / texW);
        float v0 = lerp(sv0, sv1, pv0 / texH);
        float u1 = lerp(su0, su1, pu1 / texW);
        float v1 = lerp(sv0, sv1, pv1 / texH);
        out.add(new BakedQuad(
            p[0],
            p[1],
            p[2],
            p[3],
            UVPair.pack(u0, v0),
            UVPair.pack(u0, v1),
            UVPair.pack(u1, v1),
            UVPair.pack(u1, v0),
            rotDir,
            mat
        ));
    }

    private static void emitFace(
        List<BakedQuad> out,
        Direction face,
        float x0,
        float y0,
        float z0,
        float x1,
        float y1,
        float z1,
        Direction facing,
        float pu0,
        float pv0,
        float pu1,
        float pv1,
        float texW,
        float texH,
        float su0,
        float sv0,
        float su1,
        float sv1,
        BakedQuad.MaterialInfo mat
    ) {
        Vector3f[] p = faceCorners(face, x0, y0, z0, x1, y1, z1);
        Direction rotDir = face;
        if (facing == Direction.DOWN) {
            rotDir = rotateX(rotDir, 2);
            for (Vector3f v : p) {
                v.y = 1.0F - v.y;
                v.z = 1.0F - v.z;
            }
        } else if (facing != null && facing != Direction.UP) {
            rotDir = rotateX(rotDir, 1);
            for (Vector3f v : p) {
                float cy = v.y - 0.5F;
                float cz = v.z - 0.5F;
                v.y = 0.5F + cz;
                v.z = 0.5F - cy;
            }
            int steps = horizontalYRotSteps(facing);
            for (int i = 0; i < steps; i++) {
                if (rotDir.getAxis().isHorizontal()) { rotDir = rotDir.getClockWise(); }
                for (Vector3f v : p) {
                    float cx = v.x - 0.5F;
                    float cz = v.z - 0.5F;
                    v.x = 0.5F - cz;
                    v.z = 0.5F + cx;
                }
            }
        }
        float u0 = lerp(su0, su1, pu0 / texW);
        float v0 = lerp(sv0, sv1, pv0 / texH);
        float u1 = lerp(su0, su1, pu1 / texW);
        float v1 = lerp(sv0, sv1, pv1 / texH);
        out.add(new BakedQuad(
            p[0],
            p[1],
            p[2],
            p[3],
            UVPair.pack(u0, v0),
            UVPair.pack(u0, v1),
            UVPair.pack(u1, v1),
            UVPair.pack(u1, v0),
            rotDir,
            mat
        ));
    }

    private static Direction rotateX(Direction d, int steps) {
        Direction cur = d;
        for (int i = 0; i < steps; i++) {
            cur = switch (cur) {
                case UP -> Direction.SOUTH;
                case SOUTH -> Direction.DOWN;
                case DOWN -> Direction.NORTH;
                case NORTH -> Direction.UP;
                default -> cur;
            };
        }
        return cur;
    }

    private static Vector3f[] faceCorners(Direction face, float x0, float y0, float z0, float x1, float y1, float z1) {
        return switch (face) {
            case DOWN -> new Vector3f[] {
                new Vector3f(x0, y0, z1),
                new Vector3f(x0, y0, z0),
                new Vector3f(x1, y0, z0),
                new Vector3f(x1, y0, z1)
            };
            case UP -> new Vector3f[] {
                new Vector3f(x0, y1, z0),
                new Vector3f(x0, y1, z1),
                new Vector3f(x1, y1, z1),
                new Vector3f(x1, y1, z0)
            };
            case NORTH -> new Vector3f[] {
                new Vector3f(x1, y1, z0),
                new Vector3f(x1, y0, z0),
                new Vector3f(x0, y0, z0),
                new Vector3f(x0, y1, z0)
            };
            case SOUTH -> new Vector3f[] {
                new Vector3f(x0, y1, z1),
                new Vector3f(x0, y0, z1),
                new Vector3f(x1, y0, z1),
                new Vector3f(x1, y1, z1)
            };
            case WEST -> new Vector3f[] {
                new Vector3f(x0, y1, z0),
                new Vector3f(x0, y0, z0),
                new Vector3f(x0, y0, z1),
                new Vector3f(x0, y1, z1)
            };
            case EAST -> new Vector3f[] {
                new Vector3f(x1, y1, z1),
                new Vector3f(x1, y0, z1),
                new Vector3f(x1, y0, z0),
                new Vector3f(x1, y1, z0)
            };
        };
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }
}
