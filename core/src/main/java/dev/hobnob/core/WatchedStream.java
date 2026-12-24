package dev.hobnob.core;

import dev.hobnob.api.HobnobProtocol;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/// A stream that tells when the other side, or something in between, cuts it off. When this side closes it, that is nothing to tell.
///
/// With HTTP nobody sees whether a stream was finished or cut off. But a web server that ends one without having said anything is
/// rare enough to be told too.
final class WatchedStream implements DuplexStream {

    private final DuplexStream stream;
    private final HobnobProtocol protocol;
    private final Runnable whenCutOff;
    private volatile boolean isHeardOf;
    private volatile boolean closed;

    WatchedStream(DuplexStream stream, HobnobProtocol protocol, Runnable whenCutOff) {
        this.stream = stream;
        this.protocol = protocol;
        this.whenCutOff = whenCutOff;
    }

    @Override public InputStream input() throws IOException {
        return new FilterInputStream(watch(stream::input)) {
            @Override public int read() throws IOException { return heard(watch(in::read)); }
            @Override public int read(byte[] into, int offset, int length) throws IOException { return heard(watch(() -> in.read(into, offset, length))); }
        };
    }

    private int heard(int read) {
        if (read >= 0) isHeardOf = true;
        else if (!isHeardOf && !closed && protocol.traffic() == HobnobProtocol.Traffic.HTTP) whenCutOff.run();
        return read;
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
