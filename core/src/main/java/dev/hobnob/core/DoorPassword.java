package dev.hobnob.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/// What lets only the app through its own door: every program on the device can open a socket to a local
/// port, but no other knows this.
record DoorPassword(String text) {

    /// Somebody who does not know the password is at the door.
    static final class Missing extends IOException {
        Missing() { super("not the door's password"); }
    }

    static DoorPassword random() {
        byte[] random = new byte[18];
        new SecureRandom().nextBytes(random);
        return new DoorPassword(Base64.getUrlEncoder().withoutPadding().encodeToString(random));
    }

    String pathPrefix() { return "/" + text + "/"; }

    void requireGreeting(String line) throws IOException {
        if (!isSame(line, text)) throw new Missing();
    }

    void requireInRequestLine(String line) throws IOException { var _ = takeOutOfRequestLine(line); }

    /// Turns `GET /<password>/threads HTTP/1.1` into `GET /threads HTTP/1.1` with a line's end.
    byte[] takeOutOfRequestLine(String line) throws IOException {
        int afterMethod = line.indexOf(' ');
        int afterPath = line.indexOf(' ', afterMethod + 1);
        if (afterMethod <= 0 || afterPath < 0) throw new IOException("not an HTTP request");
        String path = line.substring(afterMethod + 1, afterPath);
        String prefix = pathPrefix();
        if (path.length() < prefix.length() || !isSame(path.substring(0, prefix.length()), prefix))
            throw new Missing();
        String forHost = line.substring(0, afterMethod) + " /" + path.substring(prefix.length()) + line.substring(afterPath) + "\r\n";
        return forHost.getBytes(StandardCharsets.ISO_8859_1);
    }

    /// Turns `Referer: http://127.0.0.1:40123/<password>/soup` into `Referer: http://127.0.0.1:40123/soup`.
    byte[] takeOutOfHeader(String line) { return line.replace(pathPrefix(), "/").getBytes(StandardCharsets.ISO_8859_1); }

    /// Takes the same time wherever the first difference is, so that nobody can guess it bit by bit.
    private static boolean isSame(String one, String other) {
        return MessageDigest.isEqual(one.getBytes(StandardCharsets.ISO_8859_1), other.getBytes(StandardCharsets.ISO_8859_1));
    }

    @Override public String toString() { return "DoorPassword[hidden]"; }
}
