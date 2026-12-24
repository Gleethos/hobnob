package hobnob

import java.time.Duration
import dev.hobnob.api.HobnobConnection
import dev.hobnob.api.Hobnob
import dev.hobnob.api.HobnobPeerSecret
import dev.hobnob.api.HobnobListeners
import dev.hobnob.api.HobnobDoor
import dev.hobnob.api.HobnobWay
import org.spockframework.runtime.model.parallel.ExecutionMode
import spock.lang.Execution
import spock.lang.Narrative
import spock.lang.Subject
import spock.lang.Title

import java.util.concurrent.CountDownLatch

@Title('Staying connected in silence')
@Narrative('''
An app often connects first, and has something to say only later: when a person clicks on something, or when it is
their turn in a game. The connection waits for that. It costs next to nothing, so a host lets a silent guest stay.

But a host has room for only 16 guests on the fast way. When all places are taken, guests that never said anything should not
keep others out.
''')
@Subject(Hobnob)
@Execution(ExecutionMode.CONCURRENT)
class Staying_Connected_In_Silence_Spec extends HobnobSpecification {

    def 'A silent guest stays connected, until somebody else needs its place'() {
        reportInfo """
            16 people have scanned a QR code and then put their phones away. When half a minute has gone by, all of them are still connected, and
            whoever comes back to the app can go on at once. Then a seventeenth person scans the code. The host lets go of
            somebody who has never used a stream, and the new guest takes that place.

            The state of the guest that was let go says `Lost`. When its app connects again, it gets a place as soon as there is one.
        """
        given: 'a host with 16 guests, none of whom has opened a socket'
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address))
            var guests = (1..16).collect { open(HobnobPeerSecret.random(), CHESS) }
            guests.each { assert (connect(it, host.state().self()) as HobnobConnection.Connected).way() == HobnobWay.FAST }
            var isConnected = { Hobnob guest -> guest.state().connectionTo(host.state().self()).get() instanceof HobnobConnection.Connected }

        when: '31 seconds go by, and then one of them opens a socket and says something'
            Thread.sleep(31_000)
            var allStayed = guests.every(isConnected)
            var door = (guests.first().state().connectionTo(host.state().self()).get() as HobnobConnection.Connected).door() as HobnobDoor.Bytes
            var socket = enter(door)
            sayAndFinish(socket, 'my turn?')

        then: 'all were still connected, and that one gets its answer'
            allStayed
            readAll(socket) == 'MY TURN?'

        when: 'another guest connects'
            var newGuest = open(HobnobPeerSecret.random(), CHESS)
            var connection = connect(newGuest, host.state().self()) as HobnobConnection.Connected

        then: 'it is connected on the fast way'
            connection.way() == HobnobWay.FAST

        and: 'one of those who never said anything has lost its connection, and the others have not'
            soon.eventually { assert guests.count(isConnected) == 15 }
            isConnected(guests.first())
    }

    def 'Guests who talk, but to whom the server of the host never answers, make room as well'() {
        reportInfo """
            Everybody who knows the peer id can connect, and say anything. If that was enough to stay, 16 strangers could keep all others from the
            fast way for a long time. What counts is that the server of the app has said something to a guest, as that is what it does with those whom it knows.
        """
        given: 'a host with a server that listens and never says a word'
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.silent()).address))

        when: '16 guests connect, and each of them opens a socket and says something'
            16.times {
                var guest = open(HobnobPeerSecret.random(), CHESS)
                say(enter((connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes), 'open up!')
            }
        and: 'another guest connects 31 seconds later'
            Thread.sleep(31_000)
            var newGuest = connect(open(HobnobPeerSecret.random(), CHESS), host.state().self()) as HobnobConnection.Connected

        then: 'there is a place for it on the fast way'
            newGuest.way() == HobnobWay.FAST
    }

    def 'A socket that waits for a place at the door is given up after 30 seconds'() {
        given: 'a guest whose app uses all 16 places, and goes on using them'
            var host = open(HobnobPeerSecret.random(), CHESS)
            var server = closedLater(TcpServer.silent())
            startHosting(host, HobnobListeners.at(server.address))
            var door = (connect(open(HobnobPeerSecret.random(), CHESS), host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes
            16.times { enter(door) }
            soon.eventually { assert server.callers.size() == 16 }

        when: 'it opens one more'
            var start = System.nanoTime()
            var oneMore = enter(door)
            oneMore.soTimeout = 40_000
            var answer = readUntilItEnds(oneMore)
            var time = Duration.ofNanos(System.nanoTime() - start)

        then: 'that one ends after half a minute, so that the app does not wait for ever'
            answer == ''
            time > Duration.ofSeconds(28)
            time < Duration.ofSeconds(35)
    }

    def 'An app can go on opening sockets, also when the server of the host never closes any'() {
        reportInfo """
            16 sockets of an app can lead to one host at a time. When the app closes one, the server of the host hears that there is nothing more
            to come, and closes it too, as nearly every server does. This one does not. Hobnob cannot tell a socket
            that the app has closed from one on which it still waits for an answer. So it keeps both, and when the app needs a place for a new socket, it
            ends one on which the host has said nothing for 30 seconds.
        """
        given: 'a host with a server that answers whoever says "chess?", and otherwise says nothing and does nothing'
            var over = new CountDownLatch(1)
            var server = closedLater(new TcpServer({ Socket guest ->
                if (new String(guest.inputStream.readNBytes(6), 'UTF-8') == 'chess?') guest.outputStream.write('Yes!'.bytes)
                else over.await()
            }))
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(server.address))
            var door = (connect(open(HobnobPeerSecret.random(), CHESS), host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes

        when: 'the app of the guest opens 16 sockets, says something else on each, and closes them'
            16.times { enter(door).withCloseable { say(it, 'soccer') } }
        and: 'it opens another one 31 seconds later'
            Thread.sleep(31_000)
            var socket = enter(door)
            say(socket, 'chess?')

        then: 'it gets its answer'
            readAll(socket) == 'Yes!'

        cleanup:
            over.countDown()
    }
}
