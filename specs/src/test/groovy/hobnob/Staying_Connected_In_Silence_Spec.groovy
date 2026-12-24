package hobnob

import dev.hobnob.api.HobnobConnection
import dev.hobnob.api.Hobnob
import dev.hobnob.api.HobnobPeerSecret
import dev.hobnob.api.HobnobListeners
import dev.hobnob.api.HobnobDoor
import dev.hobnob.api.HobnobWay
import spock.lang.Narrative
import spock.lang.Subject
import spock.lang.Title

@Title('Staying connected in silence')
@Narrative('''
An app often connects first, and has something to say only later: when a person clicks on something, or when it is
their turn in a game. The connection waits for that. It costs next to nothing, so a host lets a silent guest stay.

But a host has room for only 16 guests on the fast way. When all places are taken, guests that never said anything should not
keep others out.
''')
@Subject(Hobnob)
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
}
