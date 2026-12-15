package dev.itsuki.anvil.offheap;

public final class AnvilCompactNeighborTable<S> {
    private final Object[] states;
    private final int[] strides;
    private final int[] valueCounts;

    public AnvilCompactNeighborTable(Object[] states, int[] strides, int[] valueCounts) {
        this.states = states;
        this.strides = strides;
        this.valueCounts = valueCounts;
    }

    @SuppressWarnings("unchecked")
    public S lookup(int stateIndex, int propIndex, int newValueIndex) {
        int stride = this.strides[propIndex];
        int count = this.valueCounts[propIndex];
        int curValueIndex = (stateIndex / stride) % count;
        return (S) this.states[stateIndex + (newValueIndex - curValueIndex) * stride];
    }

    public int stateCount() {
        return this.states.length;
    }

    public int propertyCount() {
        return this.strides.length;
    }
}
