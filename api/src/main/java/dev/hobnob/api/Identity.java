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

/// Who a peer is, for itself: the secret that nobody else has, and the [PeerId] that belongs to it.
///
/// An app makes one with [#random()] when it runs for the first time, and keeps its [#secret()] where
/// only the app can read it. With the same identity the peer has the same [PeerId] again, so that others
/// find it. Whoever else gets the secret can pretend to be this peer. When it is lost, nobody can bring
/// back the [PeerId].
public final class Identity {

    private static final int SECRET_BYTES = 32;

    private final byte[] secret;
    private final PeerId peerId;

    private Identity(byte[] secret) {
        this.secret = secret;
        this.peerId = PeerId.of(publicKeyOf(secret));
    }

    /// A new identity, which nobody else has.
    public static Identity random() {
        byte[] secret = new byte[SECRET_BYTES];
        new SecureRandom().nextBytes(secret);
        return new Identity(secret);
    }

    /// The identity with a [#secret()] that was kept.
    ///
    /// @throws IllegalArgumentException when these are not 32 bytes
    public static Identity ofSecret(byte[] secret) {
        if (secret.length != SECRET_BYTES) throw new IllegalArgumentException("not 32 bytes, but " + secret.length);
        return new Identity(secret.clone());
    }

    /// The identity with an Ed25519 key pair of the JDK's, for an app that has one already.
    ///
    /// @throws IllegalArgumentException when this is not an Ed25519 key pair, or the keys do not belong together
    public static Identity of(KeyPair keys) {
        if (!(keys.getPrivate() instanceof EdECPrivateKey privateKey) || !(keys.getPublic() instanceof EdECPublicKey publicKey)
                || !privateKey.getParams().getName().equals(NamedParameterSpec.ED25519.getName()))
            throw new IllegalArgumentException("not an Ed25519 key pair");
        var identity = ofSecret(privateKey.getBytes().orElseThrow(() -> new IllegalArgumentException("the private key does not tell its bytes")));
        if (!Arrays.equals(rawBytes(publicKey), identity.peerId.publicKey()))
            throw new IllegalArgumentException("the public key is not the private key's");
        return identity;
    }

    /// What the app keeps, to be the same peer the next time: 32 bytes, an Ed25519 private key. Changing
    /// them changes nothing here.
    public byte[] secret() { return secret.clone(); }

    /// Who this is, for others.
    public PeerId peerId() { return peerId; }

    @Override public boolean equals(Object other) { return other instanceof Identity that && MessageDigest.isEqual(secret, that.secret); }

    @Override public int hashCode() { return peerId.hashCode(); }

    /// Says the [PeerId], and not the secret, which would otherwise end up in a log.
    @Override public String toString() { return "Identity[" + peerId + "]"; }

    /// The JDK has no method that tells the public key of a private one. But its generator makes both
    /// from 32 random bytes, which are the private key, so it is given these bytes as the random ones.
    private static byte[] publicKeyOf(byte[] secret) {
        try {
            var generator = KeyPairGenerator.getInstance("Ed25519");
            generator.initialize(NamedParameterSpec.ED25519, new NotRandom(secret));
            var made = generator.generateKeyPair();
            byte[] used = ((EdECPrivateKey) made.getPrivate()).getBytes().orElseThrow();
            if (!Arrays.equals(used, secret)) throw new IllegalStateException("this Java makes Ed25519 keys in another way");
            return rawBytes((EdECPublicKey) made.getPublic());
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException("this Java has no Ed25519", impossible);
        }
    }

    /// The key as Ed25519 writes it, which is how its X.509 encoding ends.
    private static byte[] rawBytes(EdECPublicKey key) {
        byte[] encoded = key.getEncoded();
        return Arrays.copyOfRange(encoded, encoded.length - PeerId.BYTES, encoded.length);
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
