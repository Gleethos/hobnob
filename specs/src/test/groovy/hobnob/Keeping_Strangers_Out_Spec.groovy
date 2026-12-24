package hobnob

import dev.hobnob.api.HobnobTrouble
import java.net.http.HttpResponse
import java.net.http.HttpRequest
import java.net.http.HttpClient
import dev.hobnob.api.HobnobConnection
import dev.hobnob.api.Hobnob
import dev.hobnob.api.HobnobCommand
import dev.hobnob.api.HobnobPeerSecret
import dev.hobnob.api.HobnobListeners
import dev.hobnob.api.HobnobDoor
import dev.hobnob.api.HobnobNetwork
import dev.hobnob.api.HobnobNetwork.Obstacle
import dev.hobnob.api.HobnobPatience
import dev.hobnob.api.HobnobPeerId
import dev.hobnob.api.HobnobWay
import dev.hobnob.api.HobnobProtocol
import spock.lang.Narrative
import spock.lang.Rollup
import spock.lang.Subject
import spock.lang.Title

import java.nio.file.Files
import java.time.Duration

@Title('Keeping strangers out')
@Narrative('''
What two devices say to each other passes through networks, and through computers in between, that belong to
others. Hobnob makes sure that none of them can read it, change it, or pretend to be the host. It
does this always, on both ways, and there is nothing an app could forget to turn on.

What Hobnob does not do is to decide who may be a guest: everybody who knows the peer id can connect. A host
that wants to know who a guest is asks for a password or a token, over the connection.
''')
@Subject([Hobnob, HobnobDoor])
class Keeping_Strangers_Out_Spec extends HobnobSpecification {

    @Rollup
    def 'Somebody in between sees that two devices talk, but not what they say'() {
        reportInfo """
            In this scenario somebody controls the network between Ada and Ben, and writes down everything that passes. To
            get in between, the eavesdropper changes the note that Ada left on the notice board, so that
            it leads to the eavesdropper, who passes on every packet to Ada, and every answer to Ben.

            Ben's app sends a sentence that is easy to find, and gets it back in uppercase. The eavesdropper has seen many
            bytes, but the sentence is not in them, in either form.

            This is so on both ways. In this small world on one device, a stand-in plays the slow way. The real one is encrypted by
            the technology underneath, with the same keys.
        """
        given: 'a host, and an eavesdropper between it and everybody who looks for it on the notice board'
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address))
            var eavesdropper = closedLater(new Eavesdropper())
            eavesdropper.getInBetween(noticeBoard, host.state().self())

        when: 'a guest connects on the #way way, says a sentence and hears the answer'
            var guest = open(HobnobPeerSecret.random(), CHESS, network(thisDevice), patience)
            var connection = connect(guest, host.state().self()) as HobnobConnection.Connected
            assert connection.way() == way
            var socket = enter(connection.door() as HobnobDoor.Bytes)
            sayAndFinish(socket, 'the treasure is under the old oak')
            var answer = readAll(socket)

        then: 'the two understood each other'
            answer == 'THE TREASURE IS UNDER THE OLD OAK'

        and: 'all of it went past the eavesdropper, who did not find a word of it'
            eavesdropper.bytesSeen() > 1000
            !eavesdropper.hasSeen('treasure')
            !eavesdropper.hasSeen('TREASURE')

        where:
            way      | network                                              | patience
            HobnobWay.FAST | { HobnobNetwork it -> it }                                 | PATIENT
            HobnobWay.SLOW | { HobnobNetwork it -> it.with(Obstacle.FAST_WAY_BLOCKED) } | SOON_ON_THE_SLOW_WAY
    }

    def 'Somebody who answers in the place of the host is not taken for the host'() {
        reportInfo """
            A `HobnobPeerId` is a public key, and only the host has the secret that belongs to it. When Ben connects to Ada's peer
            id, whoever answers has to prove that they have the secret. Here Mallory has managed that
            Ada's note on the notice board leads to Mallory's own device. Ben's Hobnob does get an answer there, but not the
            proof, so it does not connect.
        """
        given: 'Mallory hosts, under a peer id of their own'
            var mallory = open(HobnobPeerSecret.random(), CHESS)
            startHosting(mallory, HobnobListeners.at(closedLater(TcpServer.shouting()).address))
        and: 'the note of Mallory is on the notice board under the peer id of Ada too'
            HobnobPeerId ada = HobnobPeerSecret.random().peerId()
            notesOf(mallory.state().self()).each { note ->
                Files.copy(note, note.resolveSibling(note.fileName.toString().replace(mallory.state().self().text(), ada.text())))
            }

        when: 'Ben connects to the peer id of Ada'
            var ben = open(HobnobPeerSecret.random(), CHESS)
            var connection = connect(ben, ada)

        then: 'he is not connected to anybody'
            connection instanceof HobnobConnection.Unreachable
    }

    def 'A guest that speaks another protocol is turned away'() {
        reportInfo """
            Two different apps, or two versions of one app that do not understand each other any more, should not talk by
            accident. Both sides say which `HobnobProtocol` they speak, by its name, and a guest only gets in with the
            name that the host has.

            There is one exception. With `HobnobProtocol.http`, nothing checks the name on the slow way. There the guest sends its requests to a web server that
            may not understand them.
        """
        given: 'a host that speaks version 2 of a protocol'
            var host = open(HobnobPeerSecret.random(), HobnobProtocol.bytes('chess/2'))
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address))

        when: 'a guest that speaks version 1 connects'
            var guest = open(HobnobPeerSecret.random(), HobnobProtocol.bytes('chess/1'))

            var connection = connect(guest, host.state().self()) as HobnobConnection.Unreachable

        then: 'it does not get in, and its app can tell the person that one of the two needs an update'
            connection.fastWay().kind() == HobnobTrouble.Kind.OTHER_PROTOCOL
            connection.slowWay().kind() == HobnobTrouble.Kind.OTHER_PROTOCOL
    }

    @Rollup
    def 'Another program on the guest\'s device does not get through the door without its password'() {
        reportInfo """
            The door is a local port, and every program on the guest's device can open a socket to it, even one that belongs to
            another person who uses the same computer. So each socket has to begin with the greeting of the door, which has a
            password in it that only the guest's app has. Hobnob closes every other socket, and the host does not even hear of it.
        """
        given: 'a guest that is connected to a host'
            var server = closedLater(TcpServer.shouting())
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(server.address))
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var door = (connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes

        when: 'another program opens a socket to the port, and begins with #what'
            var socket = closedLater(new Socket(door.address().address, door.address().port))
            socket.soTimeout = 10_000
            say(socket, beginning + '\nlet me in\n')
            var heard = readUntilItEnds(socket)

        then: 'it hears nothing, and the server of the host was not reached'
            heard == ''
            server.callers.empty

        where:
            what                    | beginning
            'an empty line'         | ''
            'a guess'               | 'let me guess'
            'a web request'         | 'GET / HTTP/1.1'
            'a line without an end' | 'x' * 10_000
    }

    def 'Every door has a password of its own'() {
        reportInfo """
            An app may hand a door to somebody else, such as a browser. Whoever knows the password of that one should not get
            through any other: not to another host, not to the same one after connecting again, and not on another device.
        """
        given: 'two hosts, and a guest that is connected to both'
            var hosts = (1..2).collect { open(HobnobPeerSecret.random(), CHESS) }
            hosts.each { startHosting(it, HobnobListeners.at(closedLater(TcpServer.silent()).address)) }
            var ids = hosts*.state()*.self()
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var passwordOf = { Hobnob peer, HobnobPeerId host -> ((connect(peer, host) as HobnobConnection.Connected).door() as HobnobDoor.Bytes).password() }
            var passwords = ids.collect { passwordOf(guest, it) }

        when: 'the guest disconnects from the first host and connects again, and another guest connects to that host too'
            guest.tell(new HobnobCommand.Disconnect(ids[0]))
            passwords << passwordOf(guest, ids[0]) << passwordOf(open(HobnobPeerSecret.random(), CHESS), ids[0])

        then: 'the four doors have four passwords, each too long to guess'
            passwords.toSet().size() == 4
            passwords.every { it.length() >= 24 }
    }

    def 'Other programs cannot use up the places of the app at its door'() {
        reportInfo """
            An app has 16 places at its door. They are only for sockets that have begun with the password, so another program that opens
            many sockets and says nothing does not keep the app out. Hobnob closes such sockets after 5 seconds.
        """
        given: 'a guest that is connected to a host'
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address))
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var door = (connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes

        when: 'another program opens 40 sockets to the door and says nothing, and then the app opens one'
            40.times { closedLater(new Socket(door.address().address, door.address().port)) }
            var socket = enter(door)
            sayAndFinish(socket, 'excuse me')

        then: 'the app gets its answer'
            readAll(socket) == 'EXCUSE ME'
    }

    def 'A socket on which nobody says the password in time is closed'() {
        reportInfo """
            Whoever opens a socket to the door has 5 seconds for the password. An app sends it at once. Another program could say nothing, or one letter
            after the other to look busy, and would otherwise keep its place forever.
        """
        given: 'a guest that is connected to a host'
            var server = closedLater(TcpServer.shouting())
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(server.address))
            var door = (connect(open(HobnobPeerSecret.random(), CHESS), host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes

        when: 'another program opens two sockets. On one it says nothing, and on the other a letter every 100 milliseconds'
            var sockets = (1..2).collect { closedLater(new Socket(door.address().address, door.address().port)) }
            sockets*.soTimeout = 10_000
            Thread.ofVirtual().start {
                try { while (true) { say(sockets[1], 'x'); Thread.sleep(100) } } catch (IOException ignored) { /* It was closed. */ }
            }
            var start = System.nanoTime()
            var heard = sockets.collect { readUntilItEnds(it) }

        then: 'both are over after about 5 seconds, and the host has not heard of them'
            heard == ['', '']
            Duration.ofNanos(System.nanoTime() - start) < Duration.ofSeconds(8)
            server.callers.empty
    }

    def 'A program that fills the door with silent sockets does not keep the app out'() {
        reportInfo """
            A program that opens sockets as fast as it can would otherwise use up the memory of the app. So only 1024 can wait there without having
            said the password. When another one comes, the one that has waited for the longest time has to go, as the new one may be the app's.
        """
        given: 'a guest that is connected to a host'
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address))
            var door = (connect(open(HobnobPeerSecret.random(), CHESS), host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes

        when: 'another program opens 1100 sockets, and says nothing'
            var sockets = (1..1100).collect {
                try { closedLater(new Socket(door.address().address, door.address().port)) }
                catch (SocketException closedAtOnce) { null }
            }

        then: 'soon the first 76 of them are over, and the others are not'
            soon.eventually { assert sockets.take(76).every { it == null || isOver(it) } }
            !isOver(sockets[76])
            !isOver(sockets.last())

        and: 'the app gets in at once, although all these are still there'
            var socket = enter(door)
            sayAndFinish(socket, 'finally')
            readUntilItEnds(socket) == 'FINALLY'
    }

    def 'Somebody who comes in on the slow way and says nothing is sent away after 15 seconds'() {
        reportInfo """
            Everybody who knows the peer id can open streams to a host on the slow way, and there is room for 512 of them. Somebody who opens many and
            says nothing would keep all others out, if they could stay.
        """
        given: 'a host on the internet. A small stand-in takes the place of the program for the slow way, and of its network'
            var ada = HobnobPeerSecret.random()
            var program = closedLater(new StandInProgram(noticeBoard, ada.peerId()))
            var server = closedLater(TcpServer.shouting())
            var host = open(program.settingsFor(ada, CHESS))
            startHosting(host, HobnobListeners.at(server.address), [HobnobWay.SLOW])

        when: 'somebody comes in through the network of the slow way 600 times, and says nothing'
            var wayIn = program.waysIn.first()
            var strangers = (1..600).collect { closedLater(new Socket(wayIn.address, wayIn.port)) }
            strangers*.soTimeout = 25_000
            var start = System.nanoTime()
        and: 'a guest connects a moment later'
            var guest = open(program.settingsFor(HobnobPeerSecret.random(), CHESS).withPatience(new HobnobPatience(Duration.ofMillis(200), Duration.ofSeconds(1))))
            var early = connect(guest, ada.peerId())

        then: 'there is no room for it'
            early instanceof HobnobConnection.Unreachable

        and: 'all the others are sent away after about 15 seconds'
            strangers.every { readUntilItEnds(it) == '' }
            Duration.ofNanos(System.nanoTime() - start) < Duration.ofSeconds(20)

        and: 'then the guest gets in, and is the only one of whom the server of the host has heard'
            connect(guest, ada.peerId()) instanceof HobnobConnection.Connected
            server.callers.size() == 1
    }

    @Rollup
    def 'A web address without the password of the door leads nowhere'() {
        reportInfo """
            For HTTP the password is a part of the path, as in `http://127.0.0.1:40123/PASSWORD/soup`. This also protects against web
            pages: one that is open in the browser of the guest can send requests to local ports, but cannot guess the path.

            A person may get there by mistake, for example when a page of the host has a link that begins with `/`. So the answer says what is wrong.
        """
        given: 'a guest that is connected to a host with a web server'
            var recipes = closedLater(new WebServer('/soup': 'Boil the water first.'))
            var host = open(HobnobPeerSecret.random(), RECIPES)
            startHosting(host, HobnobListeners.at(recipes.address))
            var guest = open(HobnobPeerSecret.random(), RECIPES)
            var base = ((connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Http).base()

        when: 'another program asks the same port for #path'
            var answer = HttpClient.newHttpClient().send(HttpRequest.newBuilder(base.resolve(path)).build(), HttpResponse.BodyHandlers.ofString())

        then: 'it is told that this is forbidden, and the web server of the host was not asked'
            answer.statusCode() == 403
            answer.body().contains('links have to be relative')
            recipes.requests.empty

        where:
            path << ['/', '/soup', '/AAAAAAAAAAAAAAAAAAAAAAAA/soup']
    }

    @Rollup
    def 'A program that goes on sending after a wrong web address is not listened to for long'() {
        given: 'a guest with a door for HTTP'
            var host = open(HobnobPeerSecret.random(), RECIPES)
            startHosting(host, HobnobListeners.at(closedLater(new WebServer([:])).address))
            var base = ((connect(open(HobnobPeerSecret.random(), RECIPES), host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Http).base()

        when: 'another program asks for a page without the password, and then sends a byte every now and then'
            var socket = closedLater(new Socket(base.host, base.port))
            say(socket, 'GET /soup HTTP/1.1\r\n')
            var start = System.nanoTime()
            try {
                while (Duration.ofNanos(System.nanoTime() - start) < Duration.ofSeconds(8)) {
                    say(socket, 'x')
                    Thread.sleep(100)
                }
            } catch (IOException ignored) { /* Nobody takes it any more. */ }

        then: 'the socket is closed after a second or two'
            Duration.ofNanos(System.nanoTime() - start) < Duration.ofSeconds(5)
    }

    def 'Hobnob\'s secrets do not get into a log by accident'() {
        reportInfo """
            Programmers write values to a log when something goes wrong, and logs are passed on. So the text of a value leaves
            out what is secret: the secret of an `HobnobPeerSecret`, and the password of a `HobnobDoor`.
        """
        given: 'the secret of a peer, and the state of a guest that is connected'
            var secret = HobnobPeerSecret.random()
            var host = open(HobnobPeerSecret.random(), protocol)
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.silent()).address))
            var guest = open(secret, protocol)
            var door = (connect(guest, host.state().self()) as HobnobConnection.Connected).door()

        when: 'an app writes both to its log'
            var log = "$secret ${guest.state()}".toString()

        then: 'the peer id is in there, but neither the bytes of the secret nor the password of the door'
            log.contains(secret.peerId().text())
            !log.contains(secret.bytes().encodeHex().toString())
            !log.contains(Arrays.toString(secret.bytes()))
            !log.contains(door instanceof HobnobDoor.Bytes ? door.password() : (door as HobnobDoor.Http).base().path)

        where:
            protocol << [CHESS, RECIPES]
    }

    /** Whether the other side of `socket` is gone. */
    private static boolean isOver(Socket socket) {
        socket.soTimeout = 1
        try { return socket.inputStream.read() < 0 }
        catch (SocketTimeoutException stillOpen) { return false }
        catch (IOException ended) { return true }
    }

    private List<java.nio.file.Path> notesOf(HobnobPeerId peer) {
        Files.list(noticeBoard).withCloseable { files -> files.filter { it.fileName.toString().startsWith(peer.text()) }.toList() }
    }
}
