package hobnob

import dev.hobnob.api.HobnobCommand
import dev.hobnob.api.HobnobConnection
import dev.hobnob.api.Hobnob
import dev.hobnob.api.HobnobHosting
import dev.hobnob.api.HobnobPeerSecret
import dev.hobnob.api.HobnobListeners
import dev.hobnob.api.HobnobDoor
import dev.hobnob.api.HobnobNetwork.Obstacle
import dev.hobnob.api.HobnobPatience
import dev.hobnob.api.HobnobWay
import spock.lang.Narrative
import spock.lang.Rollup
import spock.lang.Subject
import spock.lang.Title

import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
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
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.silent()).address))
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var door = (connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes
            var socket = enter(door)

        when: 'the app of the host closes its Hobnob'
            host.close()

        then: 'the connection of the guest is lost'
            soon.eventually { assert guest.state().connectionTo(host.state().self()).get() == new HobnobConnection.Lost() }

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
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(camera.address))
        and: 'a guest with two sockets, on each of which the first half has arrived'
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var door = (connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes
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

    @Rollup
    def 'When the app of the #one breaks off its socket, the socket of the #other ends with an error too'() {
        reportInfo """
            A program that crashes does not finish what it was saying. The system breaks off its sockets, and whoever is at the
            other end gets an error. Hobnob passes that on to the other device, also when nobody was saying anything. Otherwise
            a server would wait forever for a guest that is long gone.
        """
        given: 'a guest with a socket to the server of the host, on which each side waits for the other to say something'
            var atServer = new LinkedBlockingQueue<Socket>()
            var isOver = new CountDownLatch(1)
            var server = closedLater(new TcpServer({ Socket socket ->
                socket.soTimeout = 10_000
                atServer << socket
                isOver.await()
            }))
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(server.address))
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var sockets = [guest: enter((connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes), host: atServer.take()]

        when: 'the socket of the #one is broken off, as the system does it with those of a program that crashed'
            sockets[one].setSoLinger(true, 0)
            sockets[one].close()
        and: 'the app of the #other reads from its own socket'
            readAll(sockets[other])

        then: 'that fails, and not because it waited for too long'
            var failed = thrown(IOException)
            !(failed instanceof SocketTimeoutException)

        cleanup:
            isOver.countDown()

        where:
            one     | other
            'guest' | 'host'
            'host'  | 'guest'
    }

    def 'A server that crashes while a guest sends it a large file is not taken for one that has finished'() {
        reportInfo """
            Programs often crash because of what they are given. The app of the guest has sent its file and waits for an answer. If its
            socket ended normally, it would think that the server had nothing to say, and that all is well.
        """
        given: 'a server that takes nothing of what it is sent, and crashes after a moment, when much of it is on its way'
            var server = closedLater(new TcpServer({ Socket socket ->
                Thread.sleep(500)
                socket.setSoLinger(true, 0)
            }))
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(server.address))
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var socket = enter((connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes)

        when: 'the app of the guest sends 4 megabytes, and then reads the answer'
            socket.outputStream.write(new byte[4 * 1024 * 1024])
            readAll(socket)

        then: 'reading fails, and not because it waited for too long'
            var failed = thrown(IOException)
            !(failed instanceof SocketTimeoutException)

        where: 'the two directions of a socket race each other, so this is tried several times'
            run << (1..10)
    }

    def 'A guest that lost its connection gets a new one from the same host'() {
        reportInfo """
            Ada opens her app again. She is the same peer as before, because her app kept her secret. Ben's app tells its Hobnob to
            connect once more, to the same `HobnobPeerId`, and gets a new door.
        """
        given: 'a guest that lost the connection to Ada, because she closed her app'
            var ada = HobnobPeerSecret.random()
            var chessProgram = closedLater(TcpServer.shouting())
            var earlier = open(ada, CHESS)
            startHosting(earlier, HobnobListeners.at(chessProgram.address))
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var earlierDoor = (connect(guest, ada.peerId()) as HobnobConnection.Connected).door()
            earlier.close()
            soon.eventually { assert guest.state().connectionTo(ada.peerId()).get() == new HobnobConnection.Lost() }

        when: 'Ada opens her app again, and the guest connects again'
            startHosting(open(ada, CHESS), HobnobListeners.at(chessProgram.address))
            var connection = connect(guest, ada.peerId()) as HobnobConnection.Connected

        then: 'there is another door, and it leads to Ada'
            connection.door() != earlierDoor
            var socket = enter(connection.door() as HobnobDoor.Bytes)
            sayAndFinish(socket, 'welcome back')
            readAll(socket) == 'WELCOME BACK'
    }

    def 'A guest that disconnects forgets the host, and its door shuts'() {
        reportInfo """
            `HobnobCommand.Disconnect` is for when the app needs the host no more. The host then disappears from the
            state, as if the guest had never been there, and what is still open ends.
        """
        given: 'a guest that is connected and has a socket open'
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.silent()).address))
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var door = (connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes
            var socket = enter(door)

        when: 'its app tells it to disconnect'
            guest.tell(new HobnobCommand.Disconnect(host.state().self()))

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
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address))
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var before = connect(guest, host.state().self()) as HobnobConnection.Connected

        when: 'its app tells it to disconnect, and to connect'
            guest.tell(new HobnobCommand.Disconnect(host.state().self()))
            var after = connect(guest, host.state().self()) as HobnobConnection.Connected

        then: 'it is connected again, through another door that works'
            after.door() != before.door()
            var socket = enter(after.door() as HobnobDoor.Bytes)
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
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address))
            var veryPatient = new HobnobPatience(Duration.ofMinutes(1), Duration.ofMinutes(1))
            var guest = open(HobnobPeerSecret.random(), CHESS, thisDevice.with(Obstacle.FAST_WAY_BLOCKED), veryPatient)
            guest.tell(new HobnobCommand.Connect(host.state().self()))
            assert guest.state().connectionTo(host.state().self()).get() == new HobnobConnection.Connecting(HobnobWay.FAST)

        when: 'the app tells it to disconnect, and closes it'
            guest.tell(new HobnobCommand.Disconnect(host.state().self()))
            var start = System.nanoTime()
            guest.close()

        then: 'the host is not in the state, and closing did not wait for the attempt'
            guest.state().connections().empty
            Duration.ofNanos(System.nanoTime() - start) < Duration.ofSeconds(10)
    }

    def 'An app that connects and disconnects many times in a row ends up as the last command says'() {
        reportInfo """
            A person who is in a hurry taps on "Connect" and "Cancel" again and again. The app passes on every tap, and does not have to wait until
            Hobnob is done with the one before.
        """
        given: 'a host, and a guest'
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address))
            var guest = open(HobnobPeerSecret.random(), CHESS)

        when: 'the app of the guest tells it 50 times to connect and to disconnect, and then to connect'
            50.times {
                guest.tell(new HobnobCommand.Connect(host.state().self()))
                guest.tell(new HobnobCommand.Disconnect(host.state().self()))
            }
            var connection = connect(guest, host.state().self()) as HobnobConnection.Connected

        then: 'it is connected, and gets an answer'
            var socket = enter(connection.door() as HobnobDoor.Bytes)
            sayAndFinish(socket, 'made up my mind')
            readAll(socket) == 'MADE UP MY MIND'

        when: 'the app tells it once more to disconnect'
            guest.tell(new HobnobCommand.Disconnect(host.state().self()))

        then: 'it is not connected, and that stays so'
            guest.state().connections().empty
            soon.eventually { assert isShut(connection.door() as HobnobDoor.Bytes) }
            guest.state().connections().empty
    }

    def 'Closing Hobnob ends everything, and it does nothing any more'() {
        reportInfo """
            An app closes its Hobnob when it ends. After `close()` returned, the state is empty, the door is shut, and commands
            change nothing. Closing it a second time does no harm, which is handy when several parts of an app clean up.
        """
        given: 'a peer that is both a host, and a guest with a socket open'
            var friend = open(HobnobPeerSecret.random(), CHESS)
            startHosting(friend, HobnobListeners.at(closedLater(TcpServer.silent()).address))
            var listeners = HobnobListeners.at(closedLater(TcpServer.silent()).address)
            var peer = open(HobnobPeerSecret.random(), CHESS)
            startHosting(peer, listeners)
            var door = (connect(peer, friend.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes
            var socket = enter(door)

        when: 'its app closes it'
            peer.close()

        then: 'it neither hosts nor is connected, its door is shut and the socket has ended'
            peer.state().hosting() == new HobnobHosting.Off()
            peer.state().connections().empty
            isShut(door)
            isOver(socket)

        when: 'the app closes it once more, and tells it to do something'
            peer.close()
            peer.tell(new HobnobCommand.StartHosting(listeners))
            peer.tell(new HobnobCommand.Connect(friend.state().self()))

        then: 'nothing happens'
            noExceptionThrown()
            peer.state().hosting() == new HobnobHosting.Off()
            peer.state().connections().empty
    }

    def 'An app can close its Hobnob in the middle of everything'() {
        reportInfo """
            An app may be closed a moment after it was opened, while Hobnob is still preparing the ways in, and looking for a host. Nothing of
            that goes on afterwards. In the small world on this device this shows on the notice board, on which every host has a note for each way:
            when the host is closed, no note of it is left.
        """
        given: 'a guest that would try the blocked fast way for a minute'
            var veryPatient = new HobnobPatience(Duration.ofMinutes(1), Duration.ofMinutes(1))
            var guest = open(HobnobPeerSecret.random(), CHESS, thisDevice.with(Obstacle.FAST_WAY_BLOCKED), veryPatient)

        when: 'its app tells it to connect and closes it #millis milliseconds later, and does the same with a host'
            var host = open(HobnobPeerSecret.random(), CHESS)
            host.tell(new HobnobCommand.StartHosting(HobnobListeners.at(closedLater(TcpServer.silent()).address)))
            guest.tell(new HobnobCommand.Connect(host.state().self()))
            Thread.sleep(millis)
            var start = System.nanoTime()
            [host, guest]*.close()

        then: 'this takes less than 10 seconds, the state is empty, and there is no note'
            Duration.ofNanos(System.nanoTime() - start) < Duration.ofSeconds(10)
            host.state().hosting() == new HobnobHosting.Off()
            guest.state().connections().empty
            noticeBoard.toFile().list().length == 0

        where:
            millis << [0, 1, 3, 10, 30, 100]
    }

    def 'Whoever closes a Hobnob, everything is over when `close()` returns'() {
        reportInfo """
            When an app ends, several of its parts may clean up at the same time, or somebody may interrupt the thread that does it, as
            `ExecutorService.shutdownNow()` does. Whoever called `close()` can be sure that the ports are free and nobody gets in any more. An
            interruption is not lost: the thread is still interrupted afterwards.
        """
        given: 'a peer that is both a host, and a guest with a socket open'
            var friend = open(HobnobPeerSecret.random(), CHESS)
            startHosting(friend, HobnobListeners.at(closedLater(TcpServer.silent()).address))
            var peer = open(HobnobPeerSecret.random(), CHESS)
            startHosting(peer, HobnobListeners.at(closedLater(TcpServer.silent()).address))
            var door = (connect(peer, friend.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes
            enter(door)

        when: 'three threads of its app close it at the same time, and each of them is interrupted'
            var seen = new CopyOnWriteArrayList<Map<String, Object>>()
            var threads = (1..3).collect {
                Thread.ofVirtual().start {
                    Thread.currentThread().interrupt()
                    peer.close()
                    var isInterrupted = Thread.interrupted()
                    seen << [isInterrupted: isInterrupted, isDoorShut: isShut(door), notes: noticeBoard.toFile().list().count { it.startsWith(peer.state().self().text()) }]
                }
            }
            threads*.join()

        then: 'for each of them the door was shut and the notes were gone when `close()` returned, and the thread was still interrupted'
            seen.size() == 3
            seen.every { it == [isInterrupted: true, isDoorShut: true, notes: 0] }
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
    private static boolean isShut(HobnobDoor.Bytes door) {
        try {
            new Socket(door.address().address, door.address().port).close()
            return false
        } catch (ConnectException nobody) {
            return true
        }
    }
}
