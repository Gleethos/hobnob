package hobnob

import dev.hobnob.api.Command
import dev.hobnob.api.Connection
import dev.hobnob.api.Hobnob
import dev.hobnob.api.Identity
import dev.hobnob.api.Listeners
import dev.hobnob.api.LocalDoor
import dev.hobnob.api.Network
import dev.hobnob.api.Network.Obstacle
import dev.hobnob.api.Protocol
import dev.hobnob.api.Settings
import dev.hobnob.api.Speed
import spock.lang.Narrative
import spock.lang.Requires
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

    def 'Two peers on the internet meet on the fast way, and speak #kind'() {
        reportInfo """
            The host registers with servers that help peers to find each other, under its peer id. The guest asks these servers. If
            the networks allow it, the two then talk directly, and otherwise through a relay, which cannot read what it passes on.
        """
        given: 'a host on the internet with a server that answers in uppercase'
            var host = open(Settings.of(Identity.random(), protocol).withSlowWayProgram(PROGRAM))
            startHosting(host, Listeners.at(closedLater(server()).address))

        when: 'a guest on the internet connects to its peer id'
            var guest = open(Settings.of(Identity.random(), protocol).withSlowWayProgram(PROGRAM))
            var connection = connectEventually(guest, host, Speed.FAST)

        then: 'the server of the host answers'
            talk(connection.door()) == answer

        where:
            kind          | protocol                          | server                                    | answer
            'their own'   | Protocol.bytes('hobnob-spec/1')   | { TcpServer.shouting() }                  | 'HELLO'
            'HTTP'        | Protocol.http('hobnob-web/1')     | { new WebServer('/hello': 'Hi there') }   | 'Hi there'
    }

    def 'Two peers on the internet meet on the slow way when the fast one is blocked, and speak #kind'() {
        reportInfo """
            The fast way of the guest is blocked. So after 3 seconds it starts the program for the slow way, which finds the host under the
            same peer id. This may take a minute, and more when the host has just started.
        """
        given: 'a host on the internet'
            var host = open(Settings.of(Identity.random(), protocol).withSlowWayProgram(PROGRAM))
            startHosting(host, Listeners.at(closedLater(server()).address))

        when: 'a guest whose fast way is blocked connects to its peer id'
            var guest = open(Settings.of(Identity.random(), protocol).withSlowWayProgram(PROGRAM)
                    .withNetwork(Network.internet().with(Obstacle.FAST_WAY_BLOCKED)))
            var connection = connectEventually(guest, host, Speed.SLOW)

        then: 'the server of the host answers, on one socket after the other'
            talk(connection.door()) == answer
            talk(connection.door()) == answer

        where:
            kind          | protocol                          | server                                    | answer
            'their own'   | Protocol.bytes('hobnob-spec/1')   | { TcpServer.shouting() }                  | 'HELLO'
            'HTTP'        | Protocol.http('hobnob-web/1')     | { new WebServer('/hello': 'Hi there') }   | 'Hi there'
    }

    /** Has `guest` connect until it is connected as fast as `speed` says, as an app would that tries again. */
    private Connection.Connected connectEventually(Hobnob guest, Hobnob host, Speed speed) {
        var id = host.state().self()
        eventually.eventually {
            var connection = guest.state().connectionTo(id).orElse(null)
            if (connection instanceof Connection.Connected && connection.speed() != speed) guest.tell(new Command.Disconnect(id))
            guest.tell(new Command.Connect(id))
            assert (connection as Connection.Connected).speed() == speed
        }
        return guest.state().connectionTo(id).get() as Connection.Connected
    }

    private String talk(LocalDoor door) {
        switch (door) {
            case LocalDoor.Http: return (door as LocalDoor.Http).base().resolve('hello').toURL().text
            case LocalDoor.Bytes:
                var socket = enter(door as LocalDoor.Bytes)
                socket.soTimeout = 60_000
                sayAndFinish(socket, 'hello')
                return readAll(socket)
        }
    }
}
