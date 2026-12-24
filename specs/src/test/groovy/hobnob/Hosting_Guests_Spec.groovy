package hobnob

import dev.hobnob.api.HobnobCommand
import dev.hobnob.api.HobnobConnection
import dev.hobnob.api.Hobnob
import dev.hobnob.api.HobnobHosting
import dev.hobnob.api.HobnobPeerSecret
import dev.hobnob.api.HobnobListeners
import dev.hobnob.api.HobnobDoor
import dev.hobnob.api.HobnobNetwork
import dev.hobnob.api.HobnobNetwork.Obstacle
import dev.hobnob.api.HobnobReadiness
import dev.hobnob.api.HobnobTrouble
import dev.hobnob.api.HobnobWay
import spock.lang.Narrative
import spock.lang.Rollup
import spock.lang.Subject
import spock.lang.Title

import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

@Title('Hosting guests')
@Narrative('''
A host lets others connect to something on its device: a server that listens on a local address. The app starts
that server itself, as it would for programs on the same device, and tells Hobnob where it is.
Hobnob then brings each guest there.

Hosting goes on for a long time, often for as long as the app runs. The network may come and go meanwhile. So
Hobnob keeps at it by itself, and the state says how each of the two ways into the host is.
''')
@Subject([Hobnob, HobnobHosting, HobnobListeners])
class Hosting_Guests_Spec extends HobnobSpecification {

    def 'A peer does not host before it is told to, and stops when it is told to'() {
        reportInfo """
            Opening a Hobnob makes nothing reachable. An app decides when others may connect, for example while the
            window with the QR code is open. When it stops hosting, the guests that are connected have to leave as well.
        """
        given: 'a peer that was just opened, and a server on its device'
            var host = open(HobnobPeerSecret.random(), CHESS)
            var listeners = HobnobListeners.at(closedLater(TcpServer.shouting()).address)

        expect: 'that it does not host'
            host.state().hosting() == new HobnobHosting.Off()

        when: 'its app tells it to host'
            host.tell(new HobnobCommand.StartHosting(listeners))

        then: 'the state says so at once, although the ways in are still being prepared or were just made'
            (host.state().hosting() as HobnobHosting.On).listeners() == listeners

        and: 'a moment later both ways in are ready, and a guest can connect'
            soon.eventually { assert host.state().hosting() == new HobnobHosting.On(listeners, new HobnobReadiness.Ready(), new HobnobReadiness.Ready()) }
            var guest = open(HobnobPeerSecret.random(), CHESS)
            connect(guest, host.state().self()) instanceof HobnobConnection.Connected

        when: 'its app tells it to stop'
            host.tell(new HobnobCommand.StopHosting())

        then: 'it does not host any more, and soon the guest loses its connection, and does not get in again'
            host.state().hosting() == new HobnobHosting.Off()
            soon.eventually { assert guest.state().connectionTo(host.state().self()).get() == new HobnobConnection.Lost() }
            soon.eventually { assert connect(guest, host.state().self()) instanceof HobnobConnection.Unreachable }
    }

    def 'The host\'s server recognizes a guest of the fast way by its local address'() {
        reportInfo """
            A server on the internet can hold back somebody who guesses passwords, by the address the
            guesses come from. Behind Hobnob, all guests come from the host's own device. To keep them apart, Hobnob gives each
            guest on the fast way a local address of its own, from `127.1.0.1` on. A guest that connects again,
            gets the same one again, as long as the host was not closed in between.

            The address says that two sockets belong to the same guest. It does not say who that is.
        """
        given: 'a host with a server that notes where its sockets come from'
            var server = closedLater(TcpServer.shouting())
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(server.address))
        and: 'two guests, Ben and Cleo'
            var ben = open(HobnobPeerSecret.random(), CHESS)
            var cleo = open(HobnobPeerSecret.random(), CHESS)

        when: 'Ben opens two sockets, and then Cleo one'
            2.times { talkOnce(ben, host) }
            talkOnce(cleo, host)

        then: 'both of the sockets of Ben came from one address, and the one of Cleo from another'
            server.callers == ['127.1.0.1', '127.1.0.1', '127.1.0.2']

        when: 'Ben disconnects, connects again and opens another socket'
            ben.tell(new HobnobCommand.Disconnect(host.state().self()))
            talkOnce(ben, host)

        then: 'it comes from the address that Ben had before'
            server.callers.last() == '127.1.0.1'
    }

    def 'A host that asks for a password holds back the guest who guesses, and nobody else'() {
        reportInfo """
            Everybody who knows the peer id of a host can connect to it. A host that is not for everybody asks its guests who they are.
            How is up to the two apps. Here each guest sends a password as the first line on each socket. The connection is
            encrypted, so nobody in between learns it.

            Somebody who tries one password after the other should not get many attempts. As each guest of the fast way has a local address of its own, the
            server can count the wrong passwords of each, and Cleo still gets in after Mallory was locked out.
        """
        given: 'a host with a server that asks for a password, and locks out whoever got it wrong three times'
            var wrongPasswordsFrom = new ConcurrentHashMap<String, Integer>()
            var server = closedLater(new TcpServer({ Socket socket ->
                var caller = socket.inetAddress.hostAddress
                var password = socket.inputStream.newReader('UTF-8').readLine()
                if (wrongPasswordsFrom.getOrDefault(caller, 0) >= 3) say(socket, 'You are locked out.')
                else if (password == 'swordfish') say(socket, 'Welcome!')
                else {
                    wrongPasswordsFrom.merge(caller, 1, Integer::sum)
                    say(socket, 'Wrong password.')
                }
            }))
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(server.address))
        and: 'two guests, and how each of them tries a password'
            var mallory = (connect(open(HobnobPeerSecret.random(), CHESS), host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes
            var cleo = (connect(open(HobnobPeerSecret.random(), CHESS), host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes
            var tryPassword = { HobnobDoor.Bytes door, String password ->
                var socket = enter(door)
                say(socket, password + '\n')
                return readAll(socket)
            }

        when: 'Mallory guesses three times, and then happens to find the right password'
            var answers = ['123456', 'password', 'qwertz', 'swordfish'].collect { tryPassword(mallory, it) }

        then: 'that is too late'
            answers == ['Wrong password.', 'Wrong password.', 'Wrong password.', 'You are locked out.']

        and: 'Cleo, who knows the password, gets in'
            tryPassword(cleo, 'swordfish') == 'Welcome!'
    }

    def 'Guests of the slow way are anonymous, and a host can have a listener of their own for them'() {
        reportInfo """
            Nothing on the slow way tells one guest from another: all of them come from `127.0.0.1`. When one of
            them guesses passwords, a server can only hold back all of them together. It should not hold back the guests of
            the fast way with them, nor programs on the host's own device, which come from `127.0.0.1` too.

            So `HobnobListeners` has two addresses. An app that cares opens two server sockets, and knows from the socket
            on which way somebody came.
        """
        given: 'a host with two servers: one for guests it can recognize, and one for anonymous guests'
            var forRecognizable = closedLater(TcpServer.shouting())
            var forAnonymous = closedLater(TcpServer.shouting())
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, new HobnobListeners(forRecognizable.address, forAnonymous.address))

        when: 'a guest comes on the fast way, and two others, whose networks block it, on the slow way'
            talkOnce(open(HobnobPeerSecret.random(), CHESS), host)
            2.times { talkOnce(open(HobnobPeerSecret.random(), CHESS, thisDevice.with(Obstacle.FAST_WAY_BLOCKED), SOON_ON_THE_SLOW_WAY), host) }

        then: 'the first was brought to one server, and the others to the other one, where they look the same'
            forRecognizable.callers == ['127.1.0.1']
            forAnonymous.callers == ['127.0.0.1', '127.0.0.1']
    }

    def 'A host that is told to use another listener brings new guests there'() {
        reportInfo """
            An app may have to start its server again, and gets another port for it. It does not have to stop hosting for that:
            it tells Hobnob to host with the new listeners. The peer id stays the same. Guests that are connected lose their
            connection, and find the new server when they connect again.
        """
        given: 'a host with a server, and a guest that talked to it'
            var before = closedLater(TcpServer.shouting())
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(before.address))
            var guest = open(HobnobPeerSecret.random(), CHESS)
            talkOnce(guest, host)

        when: 'the app of the host tells it to use another server'
            var after = closedLater(TcpServer.shouting())
            startHosting(host, HobnobListeners.at(after.address))

        then: 'the guest loses its connection'
            soon.eventually { assert guest.state().connectionTo(host.state().self()).get() == new HobnobConnection.Lost() }

        when: 'it connects again and talks'
            talkOnce(guest, host)

        then: 'the other server has heard it, and the one from before has not'
            after.callers.size() == 1
            before.callers.size() == 1
    }

    def 'Telling a host to host with the same listeners again disturbs nobody'() {
        given: 'a host with a guest'
            var listeners = HobnobListeners.at(closedLater(TcpServer.shouting()).address)
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, listeners)
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var connection = connect(guest, host.state().self())

        when: 'its app tells it to host with the same listeners'
            host.tell(new HobnobCommand.StartHosting(listeners))

        then: 'both ways in are still ready, and the guest is still connected'
            host.state().hosting() == new HobnobHosting.On(listeners, new HobnobReadiness.Ready(), new HobnobReadiness.Ready())
            guest.state().connectionTo(host.state().self()).get() == connection
    }

    def 'An app that switches hosting on and off many times in a row ends up as the last command says'() {
        given: 'a peer, and a server on its device'
            var peer = open(HobnobPeerSecret.random(), CHESS)
            var listeners = HobnobListeners.at(closedLater(TcpServer.shouting()).address)

        when: 'its app tells it 50 times to host and to stop, and then to host'
            50.times {
                peer.tell(new HobnobCommand.StartHosting(listeners))
                peer.tell(new HobnobCommand.StopHosting())
            }
            startHosting(peer, listeners)

        then: 'a guest gets in'
            var guest = open(HobnobPeerSecret.random(), CHESS)
            talkOnce(guest, peer)

        when: 'its app tells it once more to stop'
            peer.tell(new HobnobCommand.StopHosting())

        then: 'it does not host, and soon the guest is gone, and nobody finds the peer any more'
            peer.state().hosting() == new HobnobHosting.Off()
            soon.eventually { assert guest.state().connectionTo(peer.state().self()).get() == new HobnobConnection.Lost() }
            soon.eventually { assert noticeBoard.toFile().list().length == 0 }
            peer.state().hosting() == new HobnobHosting.Off()
    }

    def 'When one of two hosts with the same peer id ends, guests still find the other one'() {
        reportInfo """
            Two devices should not host with the same peer id at the same time, as nobody knows at which of them a guest ends up. But it happens: somebody starts an app a second
            time, and then closes the first. The one that is left goes on, and is found.
        """
        given: 'an app that hosts, and the same app once more with the same secret'
            var ada = HobnobPeerSecret.random()
            var server = closedLater(TcpServer.shouting())
            var first = open(ada, CHESS)
            startHosting(first, HobnobListeners.at(closedLater(TcpServer.shouting()).address))
            var second = open(ada, CHESS)
            startHosting(second, HobnobListeners.at(server.address))

        when: 'the first one is closed'
            first.close()

        then: 'a guest gets to the second one'
            talkOnce(open(HobnobPeerSecret.random(), CHESS), second)
            server.callers.size() == 1
    }

    def 'A host whose own server does not answer closes the guest\'s socket, and stays connected'() {
        reportInfo """
            The app of the host may have crashed, or its server is just starting. That is not the fault of the
            connection between the two devices, so it stays. The guest's app sees what it would see with any
            server that is not there: its socket ends. As soon as the server is back, the next socket gets through.
        """
        given: 'a host whose server has ended'
            var server = closedLater(TcpServer.shouting())
            var address = server.address
            server.close()
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(address))

        when: 'a guest connects and opens a socket'
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var connection = connect(guest, host.state().self()) as HobnobConnection.Connected
            var socket = enter(connection.door() as HobnobDoor.Bytes)

        then: 'the socket ends without a byte, and the guest is still connected'
            readUntilItEnds(socket) == ''
            guest.state().connectionTo(host.state().self()).get() == connection
    }

    def 'On the fast way there is room for 16 guests at a time, and further ones come in on the slow way'() {
        reportInfo """
            Hobnob limits how many guests a device has to serve on the fast way. When all places are
            taken, the next guest is not sent away, but tries the slow way, as always when the fast one does not work.
        """
        given: 'a host with 16 guests, all of whom use a socket'
            var server = closedLater(new TcpServer({ Socket socket ->
                socket.outputStream.write('!'.bytes)
                socket.inputStream.readAllBytes()
            }))
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(server.address))
            var connections = (1..16).collect { connect(open(HobnobPeerSecret.random(), CHESS), host.state().self()) as HobnobConnection.Connected }
            assert connections.every { it.way() == HobnobWay.FAST && enter(it.door() as HobnobDoor.Bytes).inputStream.read() == ('!' as char) as int }

        when: 'one more connects'
            var oneMore = connect(open(HobnobPeerSecret.random(), CHESS, thisDevice, SOON_ON_THE_SLOW_WAY), host.state().self()) as HobnobConnection.Connected

        then: 'it is connected on the slow way, and gets its answer as well'
            oneMore.way() == HobnobWay.SLOW
            enter(oneMore.door() as HobnobDoor.Bytes).inputStream.read() == ('!' as char) as int
    }

    def 'Each guest can have 16 sockets open, however many the others have'() {
        given: 'a host with a server that greets each socket and then waits'
            var greeter = closedLater(new TcpServer({ Socket socket ->
                socket.outputStream.write('!'.bytes)
                socket.inputStream.readAllBytes()
            }))
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(greeter.address))

        when: 'each of four guests opens 16 sockets, and none of them is closed'
            var doors = (1..4).collect {
                (connect(open(HobnobPeerSecret.random(), CHESS), host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes
            }
            var sockets = doors.collectMany { door -> (1..16).collect { enter(door) } }

        then: 'all 64 are greeted'
            sockets.count { it.inputStream.read() == ('!' as char) as int } == 64
    }

    def 'A guest can have 16 sockets open at a time, and one more waits until there is room'() {
        reportInfo """
            Hobnob limits how much a guest can use at a time, as a mistake in an app should not use up
            a device. 16 sockets are more than a browser opens to one server. But some HTTP clients open one for each request, and know nothing of
            a limit. So a further one is not refused. It gets through when one of the 16 has ended.
        """
        given: 'a guest with 16 sockets open, through each of which it already got an answer'
            var greeter = closedLater(new TcpServer({ Socket socket ->
                socket.outputStream.write('!'.bytes)
                socket.inputStream.readAllBytes()
            }))
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(greeter.address))
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var door = (connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes
            var sockets = (1..16).collect { enter(door) }
            assert sockets.every { it.inputStream.read() == ('!' as char) as int }

        when: 'its app opens one more, and waits for a second'
            var oneMore = enter(door)
            oneMore.soTimeout = 1_000
            oneMore.inputStream.read()

        then: 'there is no answer yet'
            thrown(SocketTimeoutException)

        when: 'the app closes one of the 16'
            sockets.first().close()
            oneMore.soTimeout = 10_000

        then: 'the one that has waited gets its answer'
            readFirst(oneMore) == '!'
    }

    def 'A host whose way in does not work tries again until it does'() {
        reportInfo """
            A laptop wakes up before its network does. Whatever keeps a way in from working, Hobnob tries again every
            few seconds, and the state says `TryingAgain` with the reason in the meantime. The app does not have to do anything.

            In the small world on this device, hosts leave a note on the notice board, which is a directory. Here a file is
            in its place, so that no note can be left there, until somebody removes the file.
        """
        given: 'a file in the place of the notice board'
            var place = noticeBoard.resolve('board')
            Files.writeString(place, 'in the way')
            var host = open(HobnobPeerSecret.random(), CHESS, HobnobNetwork.onThisDevice(place))

        when: 'a peer in this world is told to host'
            host.tell(new HobnobCommand.StartHosting(HobnobListeners.at(closedLater(TcpServer.shouting()).address)))

        then: 'both ways in do not work, and say why'
            soon.eventually {
                var hosting = host.state().hosting() as HobnobHosting.On
                assert !(hosting.fastWay() as HobnobReadiness.TryingAgain).why().details().blank
                assert !(hosting.slowWay() as HobnobReadiness.TryingAgain).why().details().blank
            }

        when: 'the file is gone'
            Files.delete(place)

        then: 'they are ready a few seconds later, without another command'
            soon.eventually {
                var hosting = host.state().hosting() as HobnobHosting.On
                assert hosting.fastWay() == new HobnobReadiness.Ready()
                assert hosting.slowWay() == new HobnobReadiness.Ready()
            }
    }

    def 'A host that is offline says that nobody gets through to it, and goes on trying'() {
        reportInfo """
            Setting up the ways in is not enough: the device also has to be connected to the network, or nobody finds it. An app that shows a QR
            code should not claim that friends can connect while the device is on a plane. So a way is only `Ready` once it is connected. When that takes longer than
            some seconds, the state says `TryingAgain`.
        """
        given: 'a peer in a network that lets nothing through'
            var host = open(HobnobPeerSecret.random(), CHESS, thisDevice.with(Obstacle.FAST_WAY_BLOCKED).with(Obstacle.SLOW_WAY_BLOCKED))
        and: 'an app that writes down how each way in is'
            var seen = new CopyOnWriteArrayList<HobnobReadiness>()
            host.watch { if (host.state().hosting() instanceof HobnobHosting.On on) seen.addAll([on.fastWay(), on.slowWay()]) }

        when: 'the app tells it to host'
            host.tell(new HobnobCommand.StartHosting(HobnobListeners.at(closedLater(TcpServer.shouting()).address)))

        then: 'the state says after a while that it did not work in time'
            soon.eventually {
                var hosting = host.state().hosting() as HobnobHosting.On
                assert (hosting.fastWay() as HobnobReadiness.TryingAgain).why().kind() == HobnobTrouble.Kind.TIMED_OUT
                assert (hosting.slowWay() as HobnobReadiness.TryingAgain).why().kind() == HobnobTrouble.Kind.TIMED_OUT
            }

        and: 'neither way was ever ready'
            !seen.contains(new HobnobReadiness.Ready())
    }

    @Rollup
    def 'Hobnob brings guests only to a server on the same device'() {
        reportInfo """
            HobnobListeners have to be IPv4 loopback addresses, such as `127.0.0.1`, with a port. Otherwise a mistake in an app could send
            the guests, whose connection was encrypted up to here, on through a network without encryption. IPv6 does not work, as
            the addresses that tell guests apart belong to IPv4.
        """
        when: 'an app makes listeners with the address #address'
            HobnobListeners.at(address)

        then: 'it is refused'
            thrown(IllegalArgumentException)

        where:
            address << [new InetSocketAddress('192.0.2.7', 8080),
                        new InetSocketAddress('0.0.0.0', 8080),
                        new InetSocketAddress('::1', 8080),
                        new InetSocketAddress('127.0.0.1', 0),
                        InetSocketAddress.createUnresolved('localhost', 8080)]
    }

    /** The first character that comes out of `socket`, or nothing when it ended before. */
    private static String readFirst(Socket socket) {
        try {
            int first = socket.inputStream.read()
            return first < 0 ? '' : Character.toString(first)
        } catch (IOException ignored) {
            return ''
        }
    }

    /** Connects `guest` to `host` if it is not, and has it say something and hear the answer. */
    private void talkOnce(Hobnob guest, Hobnob host) {
        var connection = connect(guest, host.state().self()) as HobnobConnection.Connected
        var socket = enter(connection.door() as HobnobDoor.Bytes)
        sayAndFinish(socket, 'hello')
        assert readAll(socket) == 'HELLO'
    }
}
