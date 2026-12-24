package dev.hobnob.core;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/// A stream that tells when the other side, or something in between, cuts it off. When this side closes it, that is nothing to tell.
final class WatchedStream implements DuplexStream {

    private final DuplexStream stream;
    private final Runnable whenCutOff;
    private volatile boolean closed;

    WatchedStream(DuplexStream stream, Runnable whenCutOff) {
        this.stream = stream;
        this.whenCutOff = whenCutOff;
    }

    @Override public InputStream input() throws IOException {
        return new FilterInputStream(watch(stream::input)) {
            @Override public int read() throws IOException { return watch(in::read); }
            @Override public int read(byte[] into, int offset, int length) throws IOException { return watch(() -> in.read(into, offset, length)); }
        };
    }

    private <T> T watch(Reading<T> reading) throws IOException {
        try {
            return reading.go();
        } catch (IOException cutOff) {
            if (!closed) whenCutOff.run();
            throw cutOff;
        }
    }

    @Override public OutputStream output() throws IOException { return stream.output(); }

    @Override public void finishOutput() throws IOException { stream.finishOutput(); }

    @Override public void close() {
        closed = true;
        stream.close();
    }

    private interface Reading<T> {
        T go() throws IOException;
    }
}
