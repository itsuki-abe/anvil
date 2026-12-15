package dev.itsuki.anvil.offheap;

public interface AnvilCompactStateHolder<S> {
    void anvil$initCompactTable(AnvilCompactNeighborTable<S> table, int stateIndex);

    AnvilCompactNeighborTable<S> anvil$getCompactTable();

    int anvil$getStateIndex();
}
