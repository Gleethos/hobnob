package hobnob

import dev.hobnob.api.HobnobPeerSecret
import dev.hobnob.api.HobnobPeerId
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.Title

import java.security.KeyPair
import java.security.KeyPairGenerator

@Title('Being the same peer again')
@Narrative('''
On the internet a server is found by its domain name, which somebody has to register and pay for. A peer needs
no name. It makes itself a secret: 32 random bytes that it shows to nobody. From them follows its peer id, which others
use to find it, and which it can prove to be its own. Nobody hands these out, and as there are so many
possible ones, two peers never get the same.

An app makes a secret once and keeps it. As long as it does, the QR code that a friend scanned
a year ago still works.
''')
@Subject([HobnobPeerSecret, HobnobPeerId])
class Being_The_Same_Peer_Again_Spec extends Specification {

    def 'An app that keeps its secret is the same peer after a restart'() {
        reportInfo """
            Hobnob does not write the secret to a file, as every app has its own place for what is secret, such as the
            keyring of a phone. The app gets 32 bytes from `bytes()`, keeps them there, and gives them to `HobnobPeerSecret.of` next time.
        """
        given: 'an app that runs for the first time, and keeps the bytes of its new secret'
            var first = HobnobPeerSecret.random()
            byte[] kept = first.bytes()

        when: 'it runs again, and makes the secret from what it kept'
            var again = HobnobPeerSecret.of(kept)

        then: 'it is the same peer, under the same peer id'
            again == first
            again.hashCode() == first.hashCode()
            again.peerId() == first.peerId()

        and: 'somebody else who runs the app for the first time is another peer'
            HobnobPeerSecret.random() != first
            HobnobPeerSecret.random().peerId() != first.peerId()
    }

    def 'The peer id is the Ed25519 public key that belongs to the secret'() {
        reportInfo """
            The secret is an Ed25519 private key, and the peer id its public key. This is a widely used kind of
            key, so that other programs can work with them too. The pair here is the first example of the standard, RFC 8032,
            section 7.1.
        """
        given: 'the private key and the public key of the example'
            byte[] privateKey = '9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60'.decodeHex()
            byte[] publicKey = 'd75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a'.decodeHex()

        expect: 'that the public key belongs to this secret'
            HobnobPeerSecret.of(privateKey).peerId() == HobnobPeerId.of(publicKey)
            HobnobPeerSecret.of(privateKey).peerId().publicKey() == publicKey
    }

    def 'An app that has an Ed25519 key pair of the JDK already uses it as its secret'() {
        reportInfo """
            Such an app may have shown its public key to others before it used Hobnob, for example as a QR code. Whoever scanned
            that should still reach it, so the same key pair has to make the same peer.
        """
        given: 'a key pair that the JDK made'
            KeyPair keys = KeyPairGenerator.getInstance('Ed25519').generateKeyPair()

        when: 'an app makes a secret from it'
            var secret = HobnobPeerSecret.of(keys)

        then: 'its peer id is the public key, which is at the end of the X.509 encoding of the JDK'
            secret.peerId().publicKey() == keys.public.encoded[-32..-1] as byte[]

        and: 'its bytes make the same secret again'
            HobnobPeerSecret.of(secret.bytes()) == secret
    }

    def 'Two keys that do not belong together, or are of another kind, make no secret'() {
        when: 'an app makes a secret from the private key of one pair and the public key of another'
            HobnobPeerSecret.of(new KeyPair(keyPair('Ed25519').public, keyPair('Ed25519').private))

        then: 'it is refused, as this peer could never prove its peer id'
            thrown(IllegalArgumentException)

        when: 'an app makes one from a key pair of another kind, #otherKind'
            HobnobPeerSecret.of(keyPair(otherKind))

        then: 'it is refused too'
            thrown(IllegalArgumentException)

        where:
            otherKind << ['Ed448', 'RSA', 'X25519']
    }

    def 'A secret or a public key that does not have 32 bytes is refused'() {
        when: 'an app makes a secret from #length bytes'
            HobnobPeerSecret.of(new byte[length])

        then: 'it is refused'
            thrown(IllegalArgumentException)

        when: 'an app makes a peer id from a public key with as many bytes'
            HobnobPeerId.of(new byte[length])

        then: 'that is refused too'
            thrown(IllegalArgumentException)

        where:
            length << [0, 31, 33, 64]
    }

    def 'Nobody can change a secret or a peer id through the bytes it gave away'() {
        reportInfo """
            A careful app wipes the bytes of a secret once it does not need them any more, so that they do not stay in memory. The
            `HobnobPeerSecret` that was made from them has to go on working.
        """
        given: 'the bytes of a secret, and the secret that was made from them'
            byte[] bytes = HobnobPeerSecret.random().bytes()
            var secret = HobnobPeerSecret.of(bytes)
            var peerId = secret.peerId()

        when: 'somebody wipes these bytes, and those that the secret and the peer id give away'
            var before = secret.bytes()
            Arrays.fill(bytes, (byte) 0)
            Arrays.fill(secret.bytes(), (byte) 0)
            Arrays.fill(peerId.publicKey(), (byte) 0)

        then: 'both are what they were'
            secret.bytes() == before
            HobnobPeerSecret.of(before).peerId() == peerId
    }

    def 'A peer id is a text of 52 letters and digits, which survives being typed or scanned in uppercase'() {
        reportInfo """
            The text of a peer id is base32: the letters a to z and the digits 2 to 7. A QR code with uppercase letters is smaller than one with
            lowercase letters, so apps like to show it that way. Both mean the same peer, and Hobnob keeps the
            lowercase form.
        """
        given: 'the peer id of somebody, as text'
            var peerId = HobnobPeerSecret.random().peerId()
            var text = peerId.text()

        expect: 'that it has 52 characters of base32, and that it is what the peer id shows as its text'
            text ==~ /[a-z2-7]{52}/
            peerId.toString() == text

        and: 'that both cases make the same peer id'
            new HobnobPeerId(text) == peerId
            new HobnobPeerId(text.toUpperCase(Locale.ROOT)) == peerId
    }

    def 'Different texts for the same public key are the same peer id'() {
        reportInfo """
            52 characters of base32 hold 260 bits, and a public key has only 256. So 4 bits of the last character mean nothing, and 16 different
            last characters stand for the same key. Hobnob always keeps the one in which these bits are zero, which is
            `a` or `q`. Otherwise an app would think that it has 16 friends where there is one.
        """
        given: 'a peer id whose text ends with `a`'
            var text = 'a' * 52

        expect: 'that the same text with another last character, which differs in the bits without a meaning, is equal to it'
            new HobnobPeerId('a' * 51 + last) == new HobnobPeerId(text)
            new HobnobPeerId('a' * 51 + last).text() == text

        where:
            last << ['b', 'h', 'p']
    }

    def 'An app can ask whether a text is a peer id before it makes one'() {
        reportInfo """
            People paste all kinds of things into a field for a peer id. `HobnobPeerId.isPeerId` tells an app whether to go on or to
            ask again. Making a `HobnobPeerId` from something else is refused.
        """
        expect: 'that the text is not recognized as a peer id'
            !HobnobPeerId.isPeerId(text)

        when: 'an app makes a peer id from it all the same'
            new HobnobPeerId(text)

        then: 'it is refused'
            thrown(IllegalArgumentException)

        where: 'it is empty, too short, too long, has a character that is not in base32, or a space at the end'
            text << ['', 'a' * 51, 'a' * 53, 'a' * 51 + '1', 'a' * 51 + 'é', 'a' * 51 + ' ']
    }

    private static KeyPair keyPair(String kind) { KeyPairGenerator.getInstance(kind).generateKeyPair() }
}
