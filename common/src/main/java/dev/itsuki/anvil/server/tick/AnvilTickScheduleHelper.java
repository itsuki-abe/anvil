package dev.itsuki.anvil.server.tick;

public final class AnvilTickScheduleHelper {
    private AnvilTickScheduleHelper() {}

    public static int comparePriorityAndOrder(int priorityA, long subOrderA, int priorityB, long subOrderB) {
        int p = Integer.compare(priorityA, priorityB);
        if (p != 0) {
            return p;
        }
        return Long.compare(subOrderA, subOrderB);
    }
}
