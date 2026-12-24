package dev.hobnob.core;

import dev.hobnob.api.HobnobPeerId;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/// Where Tor finds a peer: its public key, a checksum and Tor's version, written as a name.
/// See "Encoding onion addresses" in Tor's `rend-spec-v3`.
///
/// @param name 56 characters, without the `.onion` at the end
record OnionAddress(String name) {

    private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyz234567";
    private static final byte VERSION = 3;
    private static final int KEY_BYTES = 32;

    static OnionAddress of(HobnobPeerId peer) {
        byte[] checksum = checksumOf(peer.publicKey());
        byte[] address = Arrays.copyOf(peer.publicKey(), KEY_BYTES + 3);
        address[KEY_BYTES] = checksum[0];
        address[KEY_BYTES + 1] = checksum[1];
        address[KEY_BYTES + 2] = VERSION;
        return new OnionAddress(base32(address));
    }

    String host() { return name + ".onion"; }

    private static byte[] checksumOf(byte[] publicKey) {
        try {
            var digest = MessageDigest.getInstance("SHA3-256");
            digest.update(".onion checksum".getBytes(StandardCharsets.US_ASCII));
            digest.update(publicKey);
            digest.update(VERSION);
            return digest.digest();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /// The length of an address, 35 bytes, is a multiple of 5, so no bits are left over.
    private static String base32(byte[] bytes) {
        var text = new StringBuilder();
        int buffer = 0, bits = 0;
        for (byte one : bytes) {
            buffer = (buffer << 8) | (one & 0xff);
            for (bits += 8; bits >= 5; bits -= 5) text.append(ALPHABET.charAt((buffer >>> (bits - 5)) & 31));
        }
        return text.toString();
    }
}
