package hobnob

import dev.hobnob.api.HobnobCommand
import dev.hobnob.api.HobnobConnection
import dev.hobnob.api.Hobnob
import dev.hobnob.api.HobnobPeerSecret
import dev.hobnob.api.HobnobListeners
import dev.hobnob.api.HobnobDoor
import dev.hobnob.api.HobnobNetwork.Obstacle
import dev.hobnob.api.HobnobPatience
import dev.hobnob.api.HobnobPeerId
import dev.hobnob.api.HobnobWay
import dev.hobnob.api.HobnobTrouble
import spock.lang.Narrative
import spock.lang.Rollup
import spock.lang.Subject
import spock.lang.Title

import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@Title('Falling back to the slow way')
@Narrative('''
Hobnob has two ways to get from one device to another. The fast way is as direct as the networks in between
allow. But some networks, such as those of hotels, offices or schools, let through little more than ordinary web
traffic, and then the fast way may not work. The slow way was made to get through such networks. It takes long to connect, and
everything on it arrives later, but a slow connection is better than none.

An app does not choose between the two. Hobnob tries the fast way, and the slow one when that failed. The app
sees which one it got, so that a game, for example, can say why it stutters.

These scenarios put obstacles into the small world on this device: a peer whose fast way is blocked sends its
packets into nothing, as behind a strict firewall. A stand-in plays the slow way here. So they show when Hobnob
changes from one way to the other. That the real slow way works is shown in "Connecting over the internet".
''')
@Subject(Hobnob)
class Falling_Back_To_The_Slow_Way_Spec extends HobnobSpecification {

    def 'A guest whose fast way is blocked reaches the host on the slow way'() {
        reportInfo """
            Ben sits in a hotel, whose network drops what the fast way sends. For Ben this only means that it takes a
            little longer: after the time that `HobnobPatience` has for the fast way, 3 seconds usually, Hobnob
            tries the slow way. The door it leads to works like any other. That it is slow is in
            `Connected.way()`.
        """
        given: 'a host that can be reached on both ways'
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address))
        and: 'a guest in a network that blocks the fast way'
            var guest = open(HobnobPeerSecret.random(), CHESS, thisDevice.with(Obstacle.FAST_WAY_BLOCKED), SOON_ON_THE_SLOW_WAY)

        when: 'the guest connects'
            var connection = connect(guest, host.state().self())

        then: 'it is connected, on the slow way'
            connection instanceof HobnobConnection.Connected
            (connection as HobnobConnection.Connected).way() == HobnobWay.SLOW

        when: 'its app opens a socket through the door and says something'
            var socket = enter((connection as HobnobConnection.Connected).door() as HobnobDoor.Bytes)
            sayAndFinish(socket, 'finally')

        then: 'the program on the device of the host answers'
            readAll(socket) == 'FINALLY'
    }

    def 'A host whose fast way is blocked is reached on the slow way'() {
        reportInfo """
            It does not matter on which side the obstacle is. Here Ada's network is the strict one, and Ben's lets
            everything through. Ben's Hobnob finds nobody on the fast way, and Ada on the slow one.
        """
        given: 'a host in a network that blocks the fast way'
            var host = open(HobnobPeerSecret.random(), CHESS, thisDevice.with(Obstacle.FAST_WAY_BLOCKED))
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address), [HobnobWay.SLOW])
        and: 'a guest without obstacles'
            var guest = open(HobnobPeerSecret.random(), CHESS)

        expect: 'that the guest is connected, on the slow way'
            (connect(guest, host.state().self()) as HobnobConnection.Connected).way() == HobnobWay.SLOW
    }

    def 'The state says which way Hobnob is trying, so that an app can ask for patience'() {
        reportInfo """
            On the slow way, a person may wait for most of a minute. An app that shows only a spinner for so long looks
            broken. So `Connecting` has the way that is being tried, and with `HobnobWay.SLOW` in it, an app can write
            something like "This network makes it difficult. Trying another way...".
        """
        given: 'a host, and a guest in a network that blocks the fast way'
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address))
            var guest = open(HobnobPeerSecret.random(), CHESS, thisDevice.with(Obstacle.FAST_WAY_BLOCKED), SOON_ON_THE_SLOW_WAY)
        and: 'an app that writes down each connection that it sees in the state of the guest'
            var seen = new CopyOnWriteArrayList<HobnobConnection>()
            guest.watch { guest.state().connectionTo(host.state().self()).ifPresent { seen.addIfAbsent(it) } }

        when: 'the guest connects'
            connect(guest, host.state().self())

        then: 'the app saw that it tried the fast way, then the slow way, and then that it is connected'
            soon.eventually { assert seen.size() == 3 }
            seen[0] == new HobnobConnection.Connecting(HobnobWay.FAST)
            seen[1] == new HobnobConnection.Connecting(HobnobWay.SLOW)
            seen[2] instanceof HobnobConnection.Connected
    }

    def 'The slow way is left alone as long as the fast one works'() {
        reportInfo """
            The slow way costs battery, data and time, which matters on a phone. So Hobnob does not try both at once,
            to take whichever is first, but only starts with the slow way when the fast one has failed.
        """
        given: 'a host that can be reached on both ways, and a guest without obstacles'
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address))
            var guest = open(HobnobPeerSecret.random(), CHESS)
        and: 'an app that writes down each connection that it sees in the state of the guest'
            var seen = new CopyOnWriteArrayList<HobnobConnection>()
            guest.watch { guest.state().connectionTo(host.state().self()).ifPresent { seen.addIfAbsent(it) } }

        when: 'the guest connects'
            var connection = connect(guest, host.state().self()) as HobnobConnection.Connected

        then: 'it is connected, on the fast way'
            connection.way() == HobnobWay.FAST

        and: 'the app never saw that it was trying the slow way'
            soon.eventually { assert seen.contains(connection) }
            !seen.contains(new HobnobConnection.Connecting(HobnobWay.SLOW))
    }

    def 'When neither way works, the state says why, for each of the two'() {
        reportInfo """
            If the fast way and the slow way both fail, the connection is `Unreachable`, with a `HobnobTrouble` for each
            way. Its `kind()` is for the app, which can tell the person something useful. Its `details()` is for a log or a
            report about a bug, and may say anything. Here nothing comes back on either way, which is `TIMED_OUT`.
        """
        given: 'a host, and a guest in a network that blocks everything'
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address))
            var guest = open(HobnobPeerSecret.random(), CHESS,
                    thisDevice.with(Obstacle.FAST_WAY_BLOCKED).with(Obstacle.SLOW_WAY_BLOCKED), IMPATIENT)

        when: 'the guest connects'
            var connection = connect(guest, host.state().self()) as HobnobConnection.Unreachable

        then: 'both ways ran out of time, and each has details for a log'
            connection.fastWay().kind() == HobnobTrouble.Kind.TIMED_OUT
            connection.slowWay().kind() == HobnobTrouble.Kind.TIMED_OUT
            !connection.fastWay().details().blank
            !connection.slowWay().details().blank
    }

    def 'A peer id under which nobody hosts is unreachable'() {
        reportInfo """
            The most common reason for a failed connection is no obstacle at all: the other person's app is
            closed. In the small world on this device that is known at once, as there is no note
            on the notice board. Over the internet it shows only when the time that `HobnobPatience` has is over.
        """
        given: 'a guest, and the peer id of somebody who does not host'
            var guest = open(HobnobPeerSecret.random(), CHESS)
            HobnobPeerId nobody = HobnobPeerSecret.random().peerId()

        when: 'the guest connects to that peer id'
            var connection = connect(guest, nobody) as HobnobConnection.Unreachable

        then: 'both ways failed'
            connection.fastWay().kind() == HobnobTrouble.Kind.FAILED
            connection.slowWay().kind() == HobnobTrouble.Kind.FAILED
    }

    @Rollup
    def 'A note on the notice board that makes no sense leads nowhere: #what'() {
        reportInfo """
            The notice board of `HobnobNetwork.onThisDevice` is a directory to which everybody on the device may write, and a test may put anything there.
            Whatever it is, the app is told that the host is unreachable, and its other connections go on.
        """
        given: 'a guest that is connected to a host'
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address))
            var guest = open(HobnobPeerSecret.random(), CHESS, thisDevice, new HobnobPatience(Duration.ofSeconds(2), Duration.ofSeconds(1)))
            var connection = connect(guest, host.state().self())
        and: 'a peer id under which there are notes with #what'
            var nobody = HobnobPeerSecret.random().peerId()
            Files.list(noticeBoard).withCloseable { it.toList() }.each { note ->
                Files.write(note.resolveSibling(note.fileName.toString().replace(host.state().self().text(), nobody.text())), content() as byte[])
            }

        expect: 'that nobody is reached under that peer id, and that the guest is still connected to the host'
            connect(guest, nobody) instanceof HobnobConnection.Unreachable
            guest.state().connectionTo(host.state().self()).get() == connection

        where:
            what                       | content
            'nothing in them'          | { [] }
            'words'                    | { 'hello\nworld\n'.bytes }
            'bytes that are no text'   | { [0, -1, -2, 200, 10, 7] }
            'a port that cannot exist' | { '127.0.0.1:99999\n'.bytes }
            'a port where nobody is'   | { '127.0.0.1:9\n'.bytes }
            'millions of addresses'    | { ('127.0.0.1:9\n' * 2_000_000).bytes }
    }

    def 'Hobnob tries again when it is told to, and not by itself'() {
        reportInfo """
            After a failure, Hobnob stays quiet until the app tells it to connect again. Only the app knows whether somebody still
            looks at the screen and waits, or whether the phone is in a pocket and trying forever would only empty its battery.
        """
        given: 'a guest that did not reach Ada, as she does not host yet'
            var ada = HobnobPeerSecret.random()
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var before = connect(guest, ada.peerId())
            assert before instanceof HobnobConnection.Unreachable
        and: 'an app that notes when the state of the guest changes'
            var changes = new AtomicInteger()
            guest.watch { changes.incrementAndGet() }

        when: 'Ada starts hosting, and two seconds go by'
            var host = open(ada, CHESS)
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address))
            Thread.sleep(2_000)

        then: 'nothing has changed for the guest'
            guest.state().connectionTo(ada.peerId()).get() == before
            changes.get() == 0

        when: 'the app of the guest tells it to connect once more'
            guest.tell(new HobnobCommand.Connect(ada.peerId()))

        then: 'it is trying at once, and gets there'
            !(guest.state().connectionTo(ada.peerId()).get() instanceof HobnobConnection.Unreachable)
            outcome(guest, ada.peerId()) instanceof HobnobConnection.Connected
    }
}
