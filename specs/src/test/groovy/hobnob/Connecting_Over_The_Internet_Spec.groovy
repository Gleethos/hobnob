package hobnob

import dev.hobnob.api.HobnobCommand
import dev.hobnob.api.HobnobConnection
import dev.hobnob.api.Hobnob
import dev.hobnob.api.HobnobPeerSecret
import dev.hobnob.api.HobnobListeners
import dev.hobnob.api.HobnobDoor
import dev.hobnob.api.HobnobNetwork
import dev.hobnob.api.HobnobNetwork.Obstacle
import dev.hobnob.api.HobnobProtocol
import dev.hobnob.api.HobnobSettings
import dev.hobnob.api.HobnobTrouble
import dev.hobnob.api.HobnobWay
import spock.lang.Narrative
import spock.lang.Requires
import spock.lang.Rollup
import spock.lang.Subject
import spock.lang.Title
import spock.util.concurrent.PollingConditions

import java.nio.file.Path

@Title('Connecting over the internet')
@Narrative('''
All other scenarios stay on one device. These go out into the real internet, as an app does, and come back to a second
peer on the same device. The two know nothing about each other but the peer id.

They need an internet connection and some minutes, and depend on servers that belong to others. So they do not run with
every build, but only when somebody asks for them, with `./gradlew internetTest`.
''')
@Subject(Hobnob)
@Requires({ Boolean.getBoolean('hobnob.internet') })
class Connecting_Over_The_Internet_Spec extends HobnobSpecification {

    static final Path PROGRAM = Path.of(System.getProperty('hobnob.slowWayProgram'))

    /** Others may need a while to find a host that has just started. */
    PollingConditions eventually = new PollingConditions(timeout: 240, delay: 1)

    @Rollup
    def 'Two peers on the internet meet on the fast way, and speak #kind'() {
        reportInfo """
            The host registers with servers that help peers to find each other, under its peer id. The guest asks these servers. If
            the networks allow it, the two then talk directly, and otherwise through a relay, which cannot read what it passes on.
        """
        given: 'a host on the internet with a server that answers in uppercase'
            var host = open(HobnobSettings.of(HobnobPeerSecret.random(), protocol).withSlowWayProgram(PROGRAM))
            host.tell(new HobnobCommand.StartHosting(HobnobListeners.at(closedLater(server()).address)))

        when: 'a guest on the internet connects to its peer id'
            var guest = open(HobnobSettings.of(HobnobPeerSecret.random(), protocol).withSlowWayProgram(PROGRAM))
            var connection = connectEventually(guest, host, HobnobWay.FAST)

        then: 'the server of the host answers'
            talk(connection.door()) == answer

        where:
            kind          | protocol                          | server                                    | answer
            'their own'   | HobnobProtocol.bytes('hobnob-spec/1')   | { TcpServer.shouting() }                  | 'HELLO'
            'HTTP'        | HobnobProtocol.http('hobnob-web/1')     | { new WebServer('/hello': 'Hi there') }   | 'Hi there'
    }

    @Rollup
    def 'Two peers on the internet meet on the slow way when the fast one is blocked, and speak #kind'() {
        reportInfo """
            The fast way of the guest is blocked. So after 3 seconds it starts the program for the slow way, which finds the host under the
            same peer id. This may take a minute, and more when the host has just started.
        """
        given: 'a host on the internet'
            var host = open(HobnobSettings.of(HobnobPeerSecret.random(), protocol).withSlowWayProgram(PROGRAM))
            host.tell(new HobnobCommand.StartHosting(HobnobListeners.at(closedLater(server()).address)))

        when: 'a guest whose fast way is blocked connects to its peer id'
            var guest = open(HobnobSettings.of(HobnobPeerSecret.random(), protocol).withSlowWayProgram(PROGRAM)
                    .withNetwork(HobnobNetwork.internet().with(Obstacle.FAST_WAY_BLOCKED)))
            var connection = connectEventually(guest, host, HobnobWay.SLOW)

        then: 'the server of the host answers, on one socket after the other'
            talk(connection.door()) == answer
            talk(connection.door()) == answer

        where:
            kind          | protocol                          | server                                    | answer
            'their own'   | HobnobProtocol.bytes('hobnob-spec/1')   | { TcpServer.shouting() }                  | 'HELLO'
            'HTTP'        | HobnobProtocol.http('hobnob-web/1')     | { new WebServer('/hello': 'Hi there') }   | 'Hi there'
    }

    def 'A guest that speaks another protocol is turned away on the slow way too'() {
        reportInfo """
            On the fast way, the two sides agree on the protocol while they connect. The slow way knows nothing of protocols, so there Hobnob
            itself asks. The guest is only connected when the host has answered with the same name.
        """
        given: 'a host on the internet that speaks version 2 of a protocol'
            var host = open(HobnobSettings.of(HobnobPeerSecret.random(), HobnobProtocol.bytes('hobnob-spec/2')).withSlowWayProgram(PROGRAM))
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address))
        and: 'the network of a guest that has only the slow way'
            var network = HobnobNetwork.internet().with(Obstacle.FAST_WAY_BLOCKED)

        when: 'a guest that speaks version 2 connects, which shows that others can find the host'
            connectEventually(open(HobnobSettings.of(HobnobPeerSecret.random(), HobnobProtocol.bytes('hobnob-spec/2')).withSlowWayProgram(PROGRAM).withNetwork(network)), host, HobnobWay.SLOW)
        and: 'a guest that speaks version 1 connects'
            var guest = open(HobnobSettings.of(HobnobPeerSecret.random(), HobnobProtocol.bytes('hobnob-spec/1')).withSlowWayProgram(PROGRAM).withNetwork(network))
            guest.tell(new HobnobCommand.Connect(host.state().self()))
            eventually.eventually { assert !(guest.state().connectionTo(host.state().self()).get() instanceof HobnobConnection.Connecting) }

        then: 'it does not get in, and not because nobody answered'
            (guest.state().connectionTo(host.state().self()).get() as HobnobConnection.Unreachable).slowWay().kind() == HobnobTrouble.Kind.OTHER_PROTOCOL
    }

    /** Has `guest` connect until it is connected on `way`, as an app would that tries again. */
    private HobnobConnection.Connected connectEventually(Hobnob guest, Hobnob host, HobnobWay way) {
        var id = host.state().self()
        eventually.eventually {
            var connection = guest.state().connectionTo(id).orElse(null)
            if (connection instanceof HobnobConnection.Connected && connection.way() != way) guest.tell(new HobnobCommand.Disconnect(id))
            guest.tell(new HobnobCommand.Connect(id))
            assert (connection as HobnobConnection.Connected).way() == way
        }
        return guest.state().connectionTo(id).get() as HobnobConnection.Connected
    }

    private String talk(HobnobDoor door) {
        switch (door) {
            case HobnobDoor.Http: return (door as HobnobDoor.Http).base().resolve('hello').toURL().text
            case HobnobDoor.Bytes:
                var socket = enter(door as HobnobDoor.Bytes)
                socket.soTimeout = 60_000
                sayAndFinish(socket, 'hello')
                return readAll(socket)
        }
    }
}
