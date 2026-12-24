package hobnob

import dev.hobnob.api.Connection
import dev.hobnob.api.Hobnob
import dev.hobnob.api.Identity
import dev.hobnob.api.Listeners
import dev.hobnob.api.LocalDoor
import dev.hobnob.api.PeerId
import dev.hobnob.api.Protocol
import spock.lang.Narrative
import spock.lang.Subject
import spock.lang.Title

import java.nio.file.Files

@Title('Keeping strangers out')
@Narrative('''
What two devices say to each other passes through networks, and through computers in between, that belong to
others. Hobnob makes sure that none of them can read it, change it, or pretend to be the host. It
does this always, on both ways, and there is nothing an app could forget to turn on.

What Hobnob does not do is to decide who may be a guest: everybody who knows the peer id can connect. A host
that wants to know who a guest is asks for a password or a token, over the connection.
''')
@Subject([Hobnob, LocalDoor])
class Keeping_Strangers_Out_Spec extends HobnobSpecification {

    def 'Somebody in between sees that two devices talk, but not what they say'() {
        reportInfo """
            In this scenario somebody controls the network between Ada and Ben, and writes down everything that passes. To
            get in between, the eavesdropper changes the note that Ada left on the notice board, so that
            it leads to the eavesdropper, who passes on every packet to Ada, and every answer to Ben.

            Ben's app sends a sentence that is easy to find, and gets it back in uppercase. The eavesdropper has seen many
            bytes, but the sentence is not in them, in either form.
        """
        given: 'a host, and an eavesdropper between it and everybody who looks for it on the notice board'
            var host = open(Identity.random(), CHESS)
            startHosting(host, Listeners.at(closedLater(TcpServer.shouting()).address))
            var eavesdropper = closedLater(new Eavesdropper())
            eavesdropper.getInBetween(noticeBoard, host.state().self())

        when: 'a guest connects, says a sentence and hears the answer'
            var guest = open(Identity.random(), CHESS)
            var connection = connect(guest, host.state().self()) as Connection.Connected
            var socket = enter(connection.door() as LocalDoor.Bytes)
            sayAndFinish(socket, 'the treasure is under the old oak')
            var answer = readAll(socket)

        then: 'the two understood each other'
            answer == 'THE TREASURE IS UNDER THE OLD OAK'

        and: 'all of it went past the eavesdropper, who did not find a word of it'
            eavesdropper.bytesSeen() > 1000
            !eavesdropper.hasSeen('treasure')
            !eavesdropper.hasSeen('TREASURE')
    }

    def 'Nobody can pretend to be the host, even with the host\'s address'() {
        reportInfo """
            A `PeerId` is a public key, and only the host has the secret that belongs to it. When Ben connects to Ada's peer
            id, whoever answers has to prove that they have the secret. Here Mallory has managed that
            Ada's note on the notice board leads to Mallory's own device. Ben's Hobnob does get an answer there, but not the
            proof, so it does not connect.
        """
        given: 'Mallory hosts, under an identity of their own'
            var mallory = open(Identity.random(), CHESS)
            startHosting(mallory, Listeners.at(closedLater(TcpServer.shouting()).address))
        and: 'the note of Mallory is on the notice board under the peer id of Ada too'
            PeerId ada = Identity.random().peerId()
            notesOf(mallory.state().self()).each { note ->
                Files.copy(note, note.resolveSibling(note.fileName.toString().replace(mallory.state().self().text(), ada.text())))
            }

        when: 'Ben connects to the peer id of Ada'
            var ben = open(Identity.random(), CHESS)
            var connection = connect(ben, ada)

        then: 'he is not connected to anybody'
            connection instanceof Connection.Unreachable
    }

    def 'A guest that speaks another protocol is turned away'() {
        reportInfo """
            Two different apps, or two versions of one app that do not understand each other any more, should not talk by
            accident. Both sides say which `Protocol` they speak, by its name, and a guest only gets in with the
            name that the host has.
        """
        given: 'a host that speaks version 2 of a protocol'
            var host = open(Identity.random(), Protocol.bytes('chess/2'))
            startHosting(host, Listeners.at(closedLater(TcpServer.shouting()).address))

        when: 'a guest that speaks version 1 connects'
            var guest = open(Identity.random(), Protocol.bytes('chess/1'))

        then: 'it does not get in'
            connect(guest, host.state().self()) instanceof Connection.Unreachable
    }

    def 'Another program on the guest\'s device does not get through the door without its password'() {
        reportInfo """
            The door is a local port, and every program on the guest's device can open a socket to it, even one that belongs to
            another person who uses the same computer. So each socket has to begin with the greeting of the door, which has a
            password in it that only the guest's app has. Hobnob closes every other socket, and the host does not even hear of it.
        """
        given: 'a guest that is connected to a host'
            var server = closedLater(TcpServer.shouting())
            var host = open(Identity.random(), CHESS)
            startHosting(host, Listeners.at(server.address))
            var guest = open(Identity.random(), CHESS)
            var door = (connect(guest, host.state().self()) as Connection.Connected).door() as LocalDoor.Bytes

        when: 'another program opens a socket to the port, and begins with #beginning'
            var socket = closedLater(new Socket(door.address().address, door.address().port))
            socket.soTimeout = 10_000
            say(socket, beginning + '\nlet me in\n')
            var heard = readUntilItEnds(socket)

        then: 'it hears nothing, and the server of the host was not reached'
            heard == ''
            server.callers.empty

        where:
            beginning << ['', 'a guess', 'GET / HTTP/1.1', 'x' * 10_000]
    }

    def 'A web address without the password of the door leads nowhere'() {
        reportInfo """
            For HTTP the password is a part of the path, as in `http://127.0.0.1:40123/<password>/soup`. This also protects against web
            pages: one that is open in the browser of the guest can send requests to local ports, but cannot guess the path.
        """
        given: 'a guest that is connected to a host with a web server'
            var recipes = closedLater(new WebServer('/soup': 'Boil the water first.'))
            var host = open(Identity.random(), RECIPES)
            startHosting(host, Listeners.at(recipes.address))
            var guest = open(Identity.random(), RECIPES)
            var base = ((connect(guest, host.state().self()) as Connection.Connected).door() as LocalDoor.Http).base()

        when: 'another program asks the same port for #path'
            base.resolve(path).toURL().text

        then: 'it gets no answer at all, and the web server of the host was not asked'
            thrown(IOException)
            recipes.requests.empty

        where:
            path << ['/', '/soup', '/AAAAAAAAAAAAAAAAAAAAAAAA/soup']
    }

    def 'Hobnob\'s secrets do not get into a log by accident'() {
        reportInfo """
            Programmers write values to a log when something goes wrong, and logs are passed on. So the text of a value leaves
            out what is secret: the secret of an `Identity`, and the password of a `LocalDoor`.
        """
        given: 'an identity, and the state of a guest that is connected'
            var identity = Identity.random()
            var host = open(Identity.random(), protocol)
            startHosting(host, Listeners.at(closedLater(TcpServer.silent()).address))
            var guest = open(identity, protocol)
            var door = (connect(guest, host.state().self()) as Connection.Connected).door()

        when: 'an app writes both to its log'
            var log = "$identity ${guest.state()}".toString()

        then: 'the peer id is in there, but neither the secret of the identity nor the password of the door'
            log.contains(identity.peerId().text())
            !log.contains(identity.secret().encodeHex().toString())
            !log.contains(Arrays.toString(identity.secret()))
            !log.contains(door instanceof LocalDoor.Bytes ? door.password() : (door as LocalDoor.Http).base().path)

        where:
            protocol << [CHESS, RECIPES]
    }

    private List<java.nio.file.Path> notesOf(PeerId peer) {
        Files.list(noticeBoard).withCloseable { files -> files.filter { it.fileName.toString().startsWith(peer.text()) }.toList() }
    }

    private static String readUntilItEnds(Socket socket) {
        var read = new StringBuilder()
        try {
            for (int next; (next = socket.inputStream.read()) >= 0; ) read.append(next as char)
        } catch (SocketTimeoutException stillOpen) {
            throw new AssertionError('the socket is still open' as Object, stillOpen)
        } catch (IOException ignored) { /* It ended with an error, which is an end too. */ }
        return read
    }
}
