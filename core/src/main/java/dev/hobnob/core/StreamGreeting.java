package dev.hobnob.core;

import dev.hobnob.api.HobnobProtocol;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/// How a stream begins between two Hobnobs whose protocol is [any bytes][HobnobProtocol.Traffic#BYTES]: each side
/// sends the protocol's name and a line's end, the guest first.
///
/// A host does not notice a new stream before something comes through it, so without this, a protocol in
/// which the host speaks first would never begin. It also tells each side whether the other one speaks the same protocol, where
/// the way itself does not. HTTP needs neither, and its streams begin with
/// the request, as they always did in Natter and oillamp.
final class StreamGreeting {

    /// No protocol has this name, as there is a space in it.
    private static final String ANOTHER_PROTOCOL = "another protocol";

    private StreamGreeting() {}

    /// Begins `stream` as the guest, and gives what comes after the greeting. The answer of the host is read together with the first bytes
    /// that follow it, so that nobody waits for it.
    static DuplexStream begin(HobnobProtocol protocol, DuplexStream stream) throws IOException {
        return switch (protocol.traffic()) {
            case HTTP -> stream;
            case BYTES -> {
                try {
                    say(protocol.name(), stream);
                } catch (IOException broken) {
                    stream.close();
                    throw broken;
                }
                yield new FramedStream(new Answered(protocol, stream));
            }
        };
    }

    /// Waits for the greeting of a guest, answers it, and gives what comes after it. A guest that speaks another protocol is told so.
    static DuplexStream answer(HobnobProtocol protocol, DuplexStream stream) throws IOException {
        return switch (protocol.traffic()) {
            case HTTP -> stream;
            case BYTES -> {
                try {
                    expect(protocol, stream);
                } catch (OtherProtocol other) {
                    say(ANOTHER_PROTOCOL, stream);
                    throw other;
                }
                say(protocol.name(), stream);
                yield new FramedStream(stream);
            }
        };
    }

    private static void say(String line, DuplexStream stream) throws IOException {
        stream.output().write((line + "\n").getBytes(StandardCharsets.US_ASCII));
    }

    private static void expect(HobnobProtocol protocol, DuplexStream stream) throws IOException {
        if (!FirstLine.read(stream.input()).equals(protocol.name())) throw new OtherProtocol();
    }

    /// Reads the host's part of the greeting before anything else that comes from it.
    private static final class Answered implements DuplexStream {

        private final HobnobProtocol protocol;
        private final DuplexStream stream;
        private boolean isAnswered = false;

        Answered(HobnobProtocol protocol, DuplexStream stream) {
            this.protocol = protocol;
            this.stream = stream;
        }

        @Override public synchronized InputStream input() throws IOException {
            if (!isAnswered) expect(protocol, stream);
            isAnswered = true;
            return stream.input();
        }

        @Override public OutputStream output() throws IOException { return stream.output(); }
        @Override public void finishOutput() throws IOException { stream.finishOutput(); }
        @Override public void close() { stream.close(); }
    }
}
