package dev.itsuki.anvil.server.tick;

import java.util.Comparator;
import java.util.List;
import net.minecraft.world.ticks.ScheduledTick;

public final class AnvilTickScheduleHelper {
    private AnvilTickScheduleHelper() {}

    public static <T> void sortBySubTickOrder(List<ScheduledTick<T>> list, Comparator<ScheduledTick<?>> comparator) {
        if (list.size() > 1) {
            list.sort(comparator);
        }
    }
}
