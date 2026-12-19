package dev.itsuki.anvil.server.tick;

public interface AnvilVersionedContainer {
    long anvil$getModCount();

    void anvil$incrementModCount();
}
