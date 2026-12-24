package dev.hobnob.core;

import dev.hobnob.api.Protocol;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/// How a stream begins between two Hobnobs whose protocol is [any bytes][Protocol.Traffic#BYTES]: with
/// the protocol's name and a line's end, which the host's Hobnob takes out again.
///
/// A host does not notice a new stream before something comes through it, so without this, a protocol in
/// which the host speaks first would never begin. It also lets the host turn away a guest that speaks
/// another protocol, where the way itself does not tell. HTTP needs neither, and its streams begin with
/// the request, as they always did in Natter and oillamp.
final class StreamGreeting {

    private StreamGreeting() {}

    /// Sends the greeting, and gives the stream that comes after it.
    static DuplexStream send(Protocol protocol, DuplexStream stream) throws IOException {
        try {
            stream.output().write((protocol.name() + "\n").getBytes(StandardCharsets.US_ASCII));
            return new FramedStream(stream);
        } catch (IOException broken) {
            stream.close();
            throw broken;
        }
    }

    /// Reads the greeting, and gives the stream that comes after it.
    static DuplexStream receive(Protocol protocol, DuplexStream stream) throws IOException {
        if (!FirstLine.read(stream.input()).equals(protocol.name())) throw new IOException("the guest speaks another protocol");
        return new FramedStream(stream);
    }
}
