package dev.hobnob.api;

import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Pattern;

/// Who a peer is, for others. It is all they need to connect to it, wherever it is, so an app shows
/// it as a QR code, or sends it in a link. It is not a secret: whoever has it can knock, and nobody
/// can pretend to be this peer with it.
///
/// It is the public key of the peer's [HobnobPeerSecret].
///
/// @param text the Ed25519 public key as 52 characters: RFC 4648 base32, in lowercase and without
///             padding, of its 32 bytes. The constructor takes either case, as a QR code is smaller in
///             uppercase. It also takes a last character with bits that mean nothing, and clears them, so
///             that the same key is always the same [HobnobPeerId]
/// @throws IllegalArgumentException when `text` is not 52 characters of base32
public record HobnobPeerId(String text) {

    static final int BYTES = 32;
    private static final Pattern TEXT = Pattern.compile("[a-zA-Z2-7]{52}");

    public HobnobPeerId {
        if (!isPeerId(text)) throw new IllegalArgumentException("not a peer's id: " + text);
        text = Base32.encode(Base32.decode(text.toLowerCase(Locale.ROOT), BYTES));
    }

    /// Whether `text` looks like a peer's id: 52 characters of base32, in either case.
    public static boolean isPeerId(String text) { return TEXT.matcher(text).matches(); }

    /// The peer with the Ed25519 public key `publicKey`.
    ///
    /// @throws IllegalArgumentException when these are not 32 bytes
    public static HobnobPeerId of(byte[] publicKey) {
        if (publicKey.length != BYTES) throw new IllegalArgumentException("not 32 bytes, but " + publicKey.length);
        return new HobnobPeerId(Base32.encode(publicKey));
    }

    /// The 32 bytes of the Ed25519 public key. Changing them changes nothing here.
    public byte[] publicKey() { return Base32.decode(text, BYTES); }

    @Override public String toString() { return text; }

    /// RFC 4648 base32 in lowercase, without padding.
    private static final class Base32 {
        private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyz234567";

        static String encode(byte[] bytes) {
            var text = new StringBuilder();
            int buffer = 0, bits = 0;
            for (byte one : bytes) {
                buffer = (buffer << 8) | (one & 0xff);
                for (bits += 8; bits >= 5; bits -= 5) text.append(ALPHABET.charAt((buffer >>> (bits - 5)) & 31));
            }
            if (bits > 0) text.append(ALPHABET.charAt((buffer << (5 - bits)) & 31));
            return text.toString();
        }

        static byte[] decode(String text, int length) {
            byte[] bytes = new byte[length];
            int buffer = 0, bits = 0, next = 0;
            for (int i = 0; i < text.length() && next < length; i++) {
                buffer = (buffer << 5) | ALPHABET.indexOf(text.charAt(i));
                bits += 5;
                if (bits >= 8) bytes[next++] = (byte) (buffer >>> (bits -= 8));
            }
            return Arrays.copyOf(bytes, next);
        }
    }
}
