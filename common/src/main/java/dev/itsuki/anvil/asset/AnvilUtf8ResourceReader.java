package dev.itsuki.anvil.asset;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.Writer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

public final class AnvilUtf8ResourceReader extends BufferedReader {
    private final InputStream underlyingStream;
    private BufferedReader delegate;
    private boolean consumedByNative;
    private boolean closed;

    public AnvilUtf8ResourceReader(InputStream underlyingStream) {
        super(Reader.nullReader(), 1);
        this.underlyingStream = Objects.requireNonNull(underlyingStream, "underlyingStream");
    }

    public InputStream takeRawStreamIfUntouched() {
        if (closed || consumedByNative || delegate != null) {
            return null;
        }
        consumedByNative = true;
        return underlyingStream;
    }

    private BufferedReader ensureDelegate() throws IOException {
        if (closed) {
            throw new IOException("Stream closed");
        }
        if (delegate == null) {
            delegate = new BufferedReader(new InputStreamReader(underlyingStream, StandardCharsets.UTF_8));
        }
        return delegate;
    }

    @Override
    public int read() throws IOException {
        return ensureDelegate().read();
    }

    @Override
    public int read(char[] cbuf) throws IOException {
        return ensureDelegate().read(cbuf);
    }

    @Override
    public int read(char[] cbuf, int off, int len) throws IOException {
        return ensureDelegate().read(cbuf, off, len);
    }

    @Override
    public int read(CharBuffer target) throws IOException {
        return ensureDelegate().read(target);
    }

    @Override
    public String readLine() throws IOException {
        return ensureDelegate().readLine();
    }

    @Override
    public Stream<String> lines() {
        try {
            return ensureDelegate().lines();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @Override
    public String readAllAsString() throws IOException {
        return ensureDelegate().readAllAsString();
    }

    @Override
    public List<String> readAllLines() throws IOException {
        return ensureDelegate().readAllLines();
    }

    @Override
    public long skip(long n) throws IOException {
        return ensureDelegate().skip(n);
    }

    @Override
    public boolean ready() throws IOException {
        return ensureDelegate().ready();
    }

    @Override
    public boolean markSupported() {
        return true;
    }

    @Override
    public void mark(int readAheadLimit) throws IOException {
        ensureDelegate().mark(readAheadLimit);
    }

    @Override
    public void reset() throws IOException {
        ensureDelegate().reset();
    }

    @Override
    public long transferTo(Writer out) throws IOException {
        return ensureDelegate().transferTo(out);
    }

    @Override
    public void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        if (delegate != null) {
            delegate.close();
        } else {
            underlyingStream.close();
        }
    }
}
