package dev.itsuki.anvil.client.batch;

public interface AnvilBatchBufferBuilder {
    int anvil$batchFormatKind();

    long anvil$reserveBatchQuads(int quadCount);
}
