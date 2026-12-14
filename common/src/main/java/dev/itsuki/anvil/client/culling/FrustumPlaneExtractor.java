package dev.itsuki.anvil.client.culling;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import org.joml.Matrix4fc;

public final class FrustumPlaneExtractor {
    private static final long PLANES_BYTE_OFFSET = 40L;

    private FrustumPlaneExtractor() {}

    public static void writeNormalizedPlanes(Matrix4fc m, MemorySegment paramsSegment) {
        int[] tmp = new int[24];
        writeNormalizedPlanesToInts(m, tmp, 0);
        MemorySegment.copy(tmp, 0, paramsSegment, ValueLayout.JAVA_INT, PLANES_BYTE_OFFSET, 24);
    }

    public static void writeNormalizedPlanesToInts(Matrix4fc m, int[] dst, int baseOffset) {
        float m00 = m.m00();
        float m01 = m.m01();
        float m02 = m.m02();
        float m03 = m.m03();
        float m10 = m.m10();
        float m11 = m.m11();
        float m12 = m.m12();
        float m13 = m.m13();
        float m20 = m.m20();
        float m21 = m.m21();
        float m22 = m.m22();
        float m23 = m.m23();
        float m30 = m.m30();
        float m31 = m.m31();
        float m32 = m.m32();
        float m33 = m.m33();

        putPlane(dst, baseOffset, m03 + m00, m13 + m10, m23 + m20, m33 + m30);
        putPlane(dst, baseOffset + 4, m03 - m00, m13 - m10, m23 - m20, m33 - m30);
        putPlane(dst, baseOffset + 8, m03 + m01, m13 + m11, m23 + m21, m33 + m31);
        putPlane(dst, baseOffset + 12, m03 - m01, m13 - m11, m23 - m21, m33 - m31);
        putPlane(dst, baseOffset + 16, m03 + m02, m13 + m12, m23 + m22, m33 + m32);
        putPlane(dst, baseOffset + 20, m03 - m02, m13 - m12, m23 - m22, m33 - m32);
    }

    private static void putPlane(int[] dst, int idx, float x, float y, float z, float w) {
        float invLen = org.joml.Math.invsqrt(x * x + y * y + z * z);
        dst[idx] = Float.floatToRawIntBits(x * invLen);
        dst[idx + 1] = Float.floatToRawIntBits(y * invLen);
        dst[idx + 2] = Float.floatToRawIntBits(z * invLen);
        dst[idx + 3] = Float.floatToRawIntBits(w * invLen);
    }
}
