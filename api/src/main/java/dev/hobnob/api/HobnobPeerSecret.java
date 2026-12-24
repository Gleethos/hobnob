package dev.hobnob.api;

import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.interfaces.EdECPrivateKey;
import java.security.interfaces.EdECPublicKey;
import java.security.spec.NamedParameterSpec;
import java.util.Arrays;

/// What makes a peer who it is: a secret that nobody else has. Its [HobnobPeerId], which others may know, follows from it.
///
/// The two belong together like a key and its lock: an app shows the [HobnobPeerId] to everybody who should find it, and the
/// secret to nobody. They are the two halves of an Ed25519 key pair.
///
/// An app makes a secret with [#random()] when it runs for the first time, and keeps its [#bytes()] where
/// only the app can read them. With the same secret, the peer has the same [HobnobPeerId] again, so that others
/// find it. Whoever else gets the secret can pretend to be this peer. When it is lost, nobody can bring
/// back the [HobnobPeerId].
public final class HobnobPeerSecret {

    private static final int LENGTH = 32;

    private final byte[] bytes;
    private final HobnobPeerId peerId;

    private HobnobPeerSecret(byte[] bytes) {
        this.bytes = bytes;
        this.peerId = HobnobPeerId.of(publicKeyOf(bytes));
    }

    /// A new secret, which makes a new peer.
    public static HobnobPeerSecret random() {
        byte[] bytes = new byte[LENGTH];
        new SecureRandom().nextBytes(bytes);
        return new HobnobPeerSecret(bytes);
    }

    /// The secret with these [#bytes()], which the app has kept.
    ///
    /// @throws IllegalArgumentException when these are not 32 bytes
    public static HobnobPeerSecret of(byte[] bytes) {
        if (bytes.length != LENGTH) throw new IllegalArgumentException("not 32 bytes, but " + bytes.length);
        return new HobnobPeerSecret(bytes.clone());
    }

    /// The private key of an Ed25519 key pair of the JDK's, for an app that has one already.
    ///
    /// @throws IllegalArgumentException when this is not an Ed25519 key pair, or the keys do not belong together
    public static HobnobPeerSecret of(KeyPair keys) {
        if (!(keys.getPrivate() instanceof EdECPrivateKey privateKey) || !(keys.getPublic() instanceof EdECPublicKey publicKey)
                || !privateKey.getParams().getName().equals(NamedParameterSpec.ED25519.getName()))
            throw new IllegalArgumentException("not an Ed25519 key pair");
        var secret = of(privateKey.getBytes().orElseThrow(() -> new IllegalArgumentException("the private key does not tell its bytes")));
        if (!Arrays.equals(rawBytes(publicKey), secret.peerId.publicKey()))
            throw new IllegalArgumentException("the public key is not the private key's");
        return secret;
    }

    /// What the app keeps, to be the same peer the next time: 32 bytes, an Ed25519 private key. Changing
    /// them changes nothing here.
    public byte[] bytes() { return bytes.clone(); }

    /// Who the peer with this secret is, for others.
    public HobnobPeerId peerId() { return peerId; }

    @Override public boolean equals(Object other) { return other instanceof HobnobPeerSecret that && MessageDigest.isEqual(bytes, that.bytes); }

    @Override public int hashCode() { return peerId.hashCode(); }

    /// Says the [HobnobPeerId], and not the secret, which would otherwise end up in a log.
    @Override public String toString() { return "HobnobPeerSecret[of " + peerId + "]"; }

    /// The JDK has no method that tells the public key of a private one. But its generator makes both
    /// from 32 random bytes, which are the private key, so it is given these bytes as the random ones.
    private static byte[] publicKeyOf(byte[] bytes) {
        try {
            var generator = KeyPairGenerator.getInstance("Ed25519");
            generator.initialize(NamedParameterSpec.ED25519, new NotRandom(bytes));
            var made = generator.generateKeyPair();
            byte[] used = ((EdECPrivateKey) made.getPrivate()).getBytes().orElseThrow();
            if (!Arrays.equals(used, bytes)) throw new IllegalStateException("this Java makes Ed25519 keys in another way");
            return rawBytes((EdECPublicKey) made.getPublic());
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException("this Java has no Ed25519", impossible);
        }
    }

    /// The key as Ed25519 writes it, which is how its X.509 encoding ends.
    private static byte[] rawBytes(EdECPublicKey key) {
        byte[] encoded = key.getEncoded();
        return Arrays.copyOfRange(encoded, encoded.length - HobnobPeerId.BYTES, encoded.length);
    }

    private static final class NotRandom extends SecureRandom {
        private final transient byte[] bytes;
        NotRandom(byte[] bytes) { this.bytes = bytes; }
        @Override public void nextBytes(byte[] into) {
            if (into.length != bytes.length) throw new IllegalStateException("this Java makes Ed25519 keys in another way");
            System.arraycopy(bytes, 0, into, 0, into.length);
        }
    }
}
