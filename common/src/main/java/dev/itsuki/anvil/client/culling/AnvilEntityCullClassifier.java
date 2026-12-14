package dev.itsuki.anvil.client.culling;

import java.lang.reflect.Method;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;

public final class AnvilEntityCullClassifier {
    private static final ClassValue<Boolean> CUSTOM_SHOULD_RENDER = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                Method m = type.getMethod(
                    "shouldRender",
                    Entity.class,
                    Frustum.class,
                    double.class,
                    double.class,
                    double.class,
                    float.class
                );
                return m.getDeclaringClass() != EntityRenderer.class;
            } catch (NoSuchMethodException e) {
                return Boolean.TRUE;
            }
        }
    };

    private AnvilEntityCullClassifier() {}

    public static boolean hasCustomShouldRender(Class<?> rendererClass) {
        return CUSTOM_SHOULD_RENDER.get(rendererClass);
    }
}
