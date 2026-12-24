package hobnob

import dev.hobnob.api.Command
import dev.hobnob.api.Connection
import dev.hobnob.api.Hobnob
import dev.hobnob.api.Hosting
import dev.hobnob.api.Identity
import dev.hobnob.api.Listeners
import dev.hobnob.api.Network
import dev.hobnob.api.Network.Obstacle
import dev.hobnob.api.Patience
import dev.hobnob.api.PeerId
import dev.hobnob.api.Protocol
import dev.hobnob.api.Readiness
import dev.hobnob.api.Settings
import dev.hobnob.api.Trouble
import spock.lang.Narrative
import spock.lang.Requires
import spock.lang.Subject
import spock.lang.Title

import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

@Title('Running the program for the slow way')
@Narrative('''
On the internet, the slow way needs a program that runs next to the app. The app brings it along and says
where it is. Hobnob starts it only when it is needed, and ends it again. The person who uses the app does not
notice it, and an app that has none still has the fast way.

These scenarios run the real program, but both ways are blocked, so nothing leaves this device. How it
connects two peers is shown in "Connecting over the internet".
''')
@Subject(Hobnob)
class Running_The_Slow_Ways_Program_Spec extends HobnobSpecification {

    static final Path PROGRAM = Path.of(System.getProperty('hobnob.slowWayProgram'))
    static final Network OFFLINE = Network.internet().with(Obstacle.FAST_WAY_BLOCKED).with(Obstacle.SLOW_WAY_BLOCKED)

    def 'Without the program, an app has only the fast way, and the state says so'() {
        reportInfo """
            An app may not have the program for a certain kind of device. Then `Settings.slowWayProgram()` is empty. Hosting works
            all the same, on the fast way. For the slow way the state says `Unavailable`, which means
            that trying again makes no sense. A guest that cannot use the fast way learns the same.
        """
        given: 'a peer without the program'
            var peer = open(Settings.of(Identity.random(), CHESS).withNetwork(OFFLINE).withPatience(IMPATIENT))

        when: 'its app tells it to host'
            peer.tell(new Command.StartHosting(Listeners.at(closedLater(TcpServer.silent()).address)))

        then: 'the fast way in is set up, and the slow one is unavailable'
            soon.eventually {
                var hosting = peer.state().hosting() as Hosting.On
                assert hosting.fastWay() == new Readiness.Ready()
                assert (hosting.slowWay() as Readiness.Unavailable).why().kind() == Trouble.Kind.UNAVAILABLE
            }

        when: 'the app tells it to connect to somebody'
            var connection = connect(peer, Identity.random().peerId()) as Connection.Unreachable

        then: 'the fast way got no answer, and the slow way is unavailable'
            connection.fastWay().kind() == Trouble.Kind.TIMED_OUT
            connection.slowWay().kind() == Trouble.Kind.UNAVAILABLE
    }

    def 'A path that does not lead to a program is the same as having none'() {
        given: 'a file that is there, but cannot be run'
            var file = Files.writeString(noticeBoard.resolve('not-a-program'), 'hello')

        and: 'a peer that takes #what for the program'
            var program = path(file)
            var peer = open(Settings.of(Identity.random(), CHESS).withNetwork(OFFLINE).withPatience(IMPATIENT).withSlowWayProgram(program))

        expect: 'that the slow way is unavailable to it'
            (connect(peer, Identity.random().peerId()) as Connection.Unreachable).slowWay().kind() == Trouble.Kind.UNAVAILABLE

        where:
            what                    | path
            'this file'             | { Path f -> f }
            'its directory'         | { Path f -> f.parent }
            'a file that is absent' | { Path f -> f.resolveSibling('absent') }
            'a relative path'       | { Path f -> Path.of('tor') }
    }

    @Requires({ Files.isExecutable(Path.of(System.getProperty('hobnob.slowWayProgram'))) })
    def 'A host runs the program while it hosts, and not a moment longer'() {
        reportInfo """
            A host cannot know on which way the next guest comes, so it keeps both ways in ready, and the program runs all the
            time. When hosting ends, the program ends too. It would otherwise go on using memory and battery, and
            guests could still come in through it.
        """
        given: 'a peer with the program, which speaks #protocol'
            var listeners = Listeners.at(closedLater(TcpServer.silent()).address)
            var peer = open(Settings.of(Identity.random(), protocol).withNetwork(OFFLINE).withSlowWayProgram(PROGRAM))

        expect: 'that the program does not run yet'
            runningPrograms().empty

        when: 'its app tells it to host'
            startHosting(peer, listeners)

        then: 'the program runs'
            runningPrograms().size() == 1

        when: 'the app tells it to stop'
            peer.tell(new Command.StopHosting())

        then: 'the program ends'
            soon.eventually { assert runningPrograms().empty }

        where:
            protocol << [CHESS, RECIPES]
    }

    @Requires({ Files.isExecutable(Path.of(System.getProperty('hobnob.slowWayProgram'))) })
    def 'When the program ends by itself, the host starts it again'() {
        reportInfo """
            Programs crash, and systems that are short of memory end them. A host that nobody looks after, such as a computer in a cupboard,
            has to stay reachable all the same. So Hobnob notices that the program is gone, says so in the state, and starts it
            again after 10 seconds.
        """
        given: 'a host with the program'
            var peer = open(Settings.of(Identity.random(), CHESS).withNetwork(OFFLINE).withSlowWayProgram(PROGRAM))
            startHosting(peer, Listeners.at(closedLater(TcpServer.silent()).address))
            var first = runningPrograms().first()

        when: 'something ends the program'
            first.destroyForcibly()

        then: 'the state says that Hobnob is trying again on the slow way, and the fast way is still ready'
            soon.eventually { assert (peer.state().hosting() as Hosting.On).slowWay() instanceof Readiness.TryingAgain }
            (peer.state().hosting() as Hosting.On).fastWay() == new Readiness.Ready()

        and: 'later the slow way is ready again, with another program'
            soon.eventually { assert (peer.state().hosting() as Hosting.On).slowWay() == new Readiness.Ready() }
            runningPrograms()*.pid() != [first.pid()]
            runningPrograms().size() == 1
    }

    @Requires({ Files.isExecutable(Path.of(System.getProperty('hobnob.slowWayProgram'))) })
    def 'A guest starts the program only once the fast way has failed, and ends it when it is closed'() {
        reportInfo """
            On a phone, a program that runs for nothing costs battery. A guest does not need it as long as the fast way
            works. Once it was needed, Hobnob keeps it for further connections, as starting it takes long, and ends it
            when the app closes Hobnob.
        """
        given: 'a guest with the program, whose fast way is blocked. It tries each way for 2 seconds'
            var twoSeconds = new Patience(Duration.ofSeconds(2), Duration.ofSeconds(2))
            var guest = open(Settings.of(Identity.random(), CHESS).withNetwork(OFFLINE).withPatience(twoSeconds).withSlowWayProgram(PROGRAM))
            PeerId host = Identity.random().peerId()

        when: 'its app tells it to connect to somebody'
            guest.tell(new Command.Connect(host))

        then: 'the program does not run while the guest tries the fast way'
            runningPrograms().empty

        and: 'it runs when the guest has tried both ways, on which there was no answer'
            (outcome(guest, host) as Connection.Unreachable).slowWay().kind() == Trouble.Kind.TIMED_OUT
            runningPrograms().size() == 1

        when: 'the app closes the guest'
            guest.close()

        then: 'the program is gone'
            runningPrograms().empty
    }

    /** The programs for the slow way that this Java started and that run now. */
    private static List<ProcessHandle> runningPrograms() {
        ProcessHandle.current().children()
                .filter { it.alive && it.info().command().orElse('') == PROGRAM.toRealPath().toString() }.toList()
    }
}
