package hobnob

import dev.hobnob.api.Command
import dev.hobnob.api.Connection
import dev.hobnob.api.Hobnob
import dev.hobnob.api.Hosting
import dev.hobnob.api.Identity
import dev.hobnob.api.Listeners
import dev.hobnob.api.LocalDoor
import dev.hobnob.api.Network.Obstacle
import dev.hobnob.api.Patience
import dev.hobnob.api.Speed
import spock.lang.Narrative
import spock.lang.Subject
import spock.lang.Title

import java.time.Duration
import java.util.concurrent.Semaphore

@Title('Ending a connection, and losing one')
@Narrative('''
Connections end: because somebody closes an app, because an app does not need them any more, or because a phone
leaves the building. An app has to find out, so that it can say so, and maybe connect again. And when it is
the app that wants the end, everything has to be over: no port stays open, and nobody gets in any more.
''')
@Subject(Hobnob)
class Ending_A_Connection_Spec extends HobnobSpecification {

    def 'When the host leaves, the guest\'s connection is lost, and its open sockets end'() {
        reportInfo """
            Ada closes her app in the middle of a game. Ben's open socket ends, as every socket does when the
            other side is gone. His state says `Lost`, which is not the same as `Unreachable`: there was a
            connection, so the peer id is right and the networks get along, and it is worth trying again.
        """
        given: 'a guest that is connected to a host and has a socket open, on which nothing is said'
            var host = open(Identity.random(), CHESS)
            startHosting(host, Listeners.at(closedLater(TcpServer.silent()).address))
            var guest = open(Identity.random(), CHESS)
            var door = (connect(guest, host.state().self()) as Connection.Connected).door() as LocalDoor.Bytes
            var socket = enter(door)

        when: 'the app of the host closes its Hobnob'
            host.close()

        then: 'the connection of the guest is lost'
            soon.eventually { assert guest.state().connectionTo(host.state().self()).get() == new Connection.Lost() }

        and: 'its socket has ended, and the door does not take new ones'
            isOver(socket)
            isShut(door)
    }

    def 'An app can tell a socket that was finished from one that was cut off'() {
        reportInfo """
            Ada sends a photo to Ben. If the connection breaks in the middle, half of the photo has arrived, and Ben's app must not
            take it for all of it. So a socket through the door only ends normally when the other side has finished. If the
            connection broke before that, reading from the socket fails with an error.
        """
        given: 'a host whose server sends half of a photo on each socket, and the rest only when it may go on'
            var mayGoOn = new Semaphore(0)
            var camera = closedLater(new TcpServer({ Socket socket ->
                say(socket, 'half of the photo, ')
                mayGoOn.acquire()
                say(socket, 'and the other half')
            }))
            var host = open(Identity.random(), CHESS)
            startHosting(host, Listeners.at(camera.address))
        and: 'a guest with two sockets, on each of which the first half has arrived'
            var guest = open(Identity.random(), CHESS)
            var door = (connect(guest, host.state().self()) as Connection.Connected).door() as LocalDoor.Bytes
            var first = enter(door)
            var firstHalf = new String(first.inputStream.readNBytes(19), 'UTF-8')
            var second = enter(door)
            second.inputStream.readNBytes(19)

        when: 'the server may go on with the first photo'
            mayGoOn.release()

        then: 'the rest of it arrives, and the socket ends normally'
            firstHalf + readAll(first) == 'half of the photo, and the other half'

        when: 'the app of the host closes its Hobnob in the middle of the second photo'
            host.close()
            readAll(second)

        then: 'reading the rest fails, so the app of the guest knows that something is missing'
            thrown(IOException)
    }

    def 'A guest that lost its connection gets a new one from the same host'() {
        reportInfo """
            Ada opens her app again. She is the same peer as before, because her app kept her identity. Ben's app tells its Hobnob to
            connect once more, to the same `PeerId`, and gets a new door.
        """
        given: 'a guest that lost the connection to Ada, because she closed her app'
            var ada = Identity.random()
            var chessProgram = closedLater(TcpServer.shouting())
            var earlier = open(ada, CHESS)
            startHosting(earlier, Listeners.at(chessProgram.address))
            var guest = open(Identity.random(), CHESS)
            var earlierDoor = (connect(guest, ada.peerId()) as Connection.Connected).door()
            earlier.close()
            soon.eventually { assert guest.state().connectionTo(ada.peerId()).get() == new Connection.Lost() }

        when: 'Ada opens her app again, and the guest connects again'
            startHosting(open(ada, CHESS), Listeners.at(chessProgram.address))
            var connection = connect(guest, ada.peerId()) as Connection.Connected

        then: 'there is another door, and it leads to Ada'
            connection.door() != earlierDoor
            var socket = enter(connection.door() as LocalDoor.Bytes)
            sayAndFinish(socket, 'welcome back')
            readAll(socket) == 'WELCOME BACK'
    }

    def 'A guest that disconnects forgets the host, and its door shuts'() {
        reportInfo """
            `Command.Disconnect` is for when the app needs the host no more. The host then disappears from the
            state, as if the guest had never been there, and what is still open ends.
        """
        given: 'a guest that is connected and has a socket open'
            var host = open(Identity.random(), CHESS)
            startHosting(host, Listeners.at(closedLater(TcpServer.silent()).address))
            var guest = open(Identity.random(), CHESS)
            var door = (connect(guest, host.state().self()) as Connection.Connected).door() as LocalDoor.Bytes
            var socket = enter(door)

        when: 'its app tells it to disconnect'
            guest.tell(new Command.Disconnect(host.state().self()))

        then: 'the host is not in the state any more, at once'
            guest.state().connectionTo(host.state().self()).empty

        and: 'the socket ends, and soon the door takes no new ones'
            isOver(socket)
            soon.eventually { assert isShut(door) }
    }

    def 'A guest that disconnects and connects again right away gets a new door'() {
        reportInfo """
            On the slow way, Hobnob does not always notice that a host is gone. An app that sees its sockets fail
            again and again can start over: disconnect, and connect right after it. It does not have to wait in between.
        """
        given: 'a guest that is connected'
            var host = open(Identity.random(), CHESS)
            startHosting(host, Listeners.at(closedLater(TcpServer.shouting()).address))
            var guest = open(Identity.random(), CHESS)
            var before = connect(guest, host.state().self()) as Connection.Connected

        when: 'its app tells it to disconnect, and to connect'
            guest.tell(new Command.Disconnect(host.state().self()))
            var after = connect(guest, host.state().self()) as Connection.Connected

        then: 'it is connected again, through another door that works'
            after.door() != before.door()
            var socket = enter(after.door() as LocalDoor.Bytes)
            sayAndFinish(socket, 'again')
            readAll(socket) == 'AGAIN'
    }

    def 'A person who does not want to wait can stop an attempt to connect'() {
        reportInfo """
            Here the guest's network blocks the fast way, and the app has given it a whole minute. When the person
            presses "Cancel" after a moment, the app tells Hobnob to disconnect, although there is no connection
            yet. The attempt ends right away, and Hobnob does not go on to the slow way.
        """
        given: 'a guest that tries the fast way, which is blocked, and is ready to wait a minute for it'
            var host = open(Identity.random(), CHESS)
            startHosting(host, Listeners.at(closedLater(TcpServer.shouting()).address))
            var veryPatient = new Patience(Duration.ofMinutes(1), Duration.ofMinutes(1))
            var guest = open(Identity.random(), CHESS, thisDevice.with(Obstacle.FAST_WAY_BLOCKED), veryPatient)
            guest.tell(new Command.Connect(host.state().self()))
            assert guest.state().connectionTo(host.state().self()).get() == new Connection.Connecting(Speed.FAST)

        when: 'the app tells it to disconnect, and closes it'
            guest.tell(new Command.Disconnect(host.state().self()))
            var start = System.nanoTime()
            guest.close()

        then: 'the host is not in the state, and closing did not wait for the attempt'
            guest.state().connections().empty
            Duration.ofNanos(System.nanoTime() - start) < Duration.ofSeconds(10)
    }

    def 'Closing Hobnob ends everything, and it does nothing any more'() {
        reportInfo """
            An app closes its Hobnob when it ends. After `close()` returned, the state is empty, the door is shut, and commands
            change nothing. Closing it a second time does no harm, which is handy when several parts of an app clean up.
        """
        given: 'a peer that is both a host, and a guest with a socket open'
            var friend = open(Identity.random(), CHESS)
            startHosting(friend, Listeners.at(closedLater(TcpServer.silent()).address))
            var listeners = Listeners.at(closedLater(TcpServer.silent()).address)
            var peer = open(Identity.random(), CHESS)
            startHosting(peer, listeners)
            var door = (connect(peer, friend.state().self()) as Connection.Connected).door() as LocalDoor.Bytes
            var socket = enter(door)

        when: 'its app closes it'
            peer.close()

        then: 'it neither hosts nor is connected, its door is shut and the socket has ended'
            peer.state().hosting() == new Hosting.Off()
            peer.state().connections().empty
            isShut(door)
            isOver(socket)

        when: 'the app closes it once more, and tells it to do something'
            peer.close()
            peer.tell(new Command.StartHosting(listeners))
            peer.tell(new Command.Connect(friend.state().self()))

        then: 'nothing happens'
            noExceptionThrown()
            peer.state().hosting() == new Hosting.Off()
            peer.state().connections().empty
    }

    /** Whether the other side of `socket` is gone. */
    private static boolean isOver(Socket socket) {
        try {
            return socket.inputStream.read() < 0
        } catch (SocketTimeoutException stillOpen) {
            return false
        } catch (IOException ended) {
            return true
        }
    }

    /** Whether nobody listens at `door` any more. */
    private static boolean isShut(LocalDoor.Bytes door) {
        try {
            new Socket(door.address().address, door.address().port).close()
            return false
        } catch (ConnectException nobody) {
            return true
        }
    }
}
