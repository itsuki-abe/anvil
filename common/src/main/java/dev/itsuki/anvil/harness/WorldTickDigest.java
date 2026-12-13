package dev.itsuki.anvil.harness;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public final class WorldTickDigest {
    private WorldTickDigest() {}

    public static String sha256Entities(List<? extends Entity> orderedEntities) {
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }

        ByteBuffer buf = ByteBuffer.allocate(13 * Long.BYTES).order(ByteOrder.BIG_ENDIAN);
        for (int idx = 0; idx < orderedEntities.size(); idx++) {
            Entity e = orderedEntities.get(idx);
            buf.clear();
            buf.putLong(idx);
            if (e == null || e.isRemoved()) {
                buf.putLong(0L);
                for (int k = 0; k < 11; k++) {
                    buf.putLong(0L);
                }
            } else {
                Vec3 dm = e.getDeltaMovement();
                AABB bb = e.getBoundingBox();
                buf.putLong(1L);
                buf.putLong(Double.doubleToRawLongBits(e.getX()));
                buf.putLong(Double.doubleToRawLongBits(e.getY()));
                buf.putLong(Double.doubleToRawLongBits(e.getZ()));
                buf.putLong(Double.doubleToRawLongBits(dm.x));
                buf.putLong(Double.doubleToRawLongBits(dm.y));
                buf.putLong(Double.doubleToRawLongBits(dm.z));
                buf.putLong(Double.doubleToRawLongBits(bb.minX));
                buf.putLong(Double.doubleToRawLongBits(bb.minY));
                buf.putLong(Double.doubleToRawLongBits(bb.minZ));
                buf.putLong(Double.doubleToRawLongBits(bb.maxX));
                buf.putLong(Double.doubleToRawLongBits(bb.maxY));
                md.update(buf.array(), 0, buf.position());
                buf.clear();
                buf.putLong(Double.doubleToRawLongBits(bb.maxZ));
                md.update(buf.array(), 0, buf.position());
                continue;
            }
            md.update(buf.array(), 0, buf.position());
        }
        return HexFormat.of().formatHex(md.digest());
    }
}
