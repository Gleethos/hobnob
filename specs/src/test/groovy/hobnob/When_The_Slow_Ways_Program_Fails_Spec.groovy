package hobnob

import dev.hobnob.api.Command
import dev.hobnob.api.Connection
import dev.hobnob.api.Hobnob
import dev.hobnob.api.Hosting
import dev.hobnob.api.Identity
import dev.hobnob.api.Listeners
import dev.hobnob.api.Network
import dev.hobnob.api.Network.Obstacle
import dev.hobnob.api.Readiness
import dev.hobnob.api.Settings
import dev.hobnob.api.Trouble
import dev.hobnob.api.Way
import org.spockframework.runtime.model.parallel.ExecutionMode
import spock.lang.Execution
import spock.lang.Narrative
import spock.lang.Rollup
import spock.lang.Subject
import spock.lang.Title

import java.nio.file.Path
import java.time.Duration

import static hobnob.StandInProgram.script
import static hobnob.StandInProgram.takesCommandsAt

@Title('When the program for the slow way fails')
@Narrative('''
The program for the slow way is not a part of Hobnob. The app brings it along, and it may be the wrong one, or broken, or not
get along with the device. Whatever it does, the app has to find out in the state that the slow way does not work, and
nothing may stay behind when the app closes its Hobnob.

In these scenarios small shell scripts take the place of the program. Each does something else wrong. The fast way is blocked, so
nothing leaves this device.
''')
@Subject(Hobnob)
@Execution(ExecutionMode.CONCURRENT)
class When_The_Slow_Ways_Program_Fails_Spec extends HobnobSpecification {

    @Rollup
    def 'An app finds out that the program #does'() {
        reportInfo """
            When Hobnob starts the program, it waits until the program says at which local port it takes commands, but for no more than 5 seconds. Here the program
            does not get that far. A guest is told that the host is `Unreachable`, with the reason. A host says `TryingAgain`, and starts the
            program again after 10 seconds, as a device that is short of memory may have some later.
        """
        given: 'a peer whose program is a script that #does'
            var program = script(noticeBoard, commands)
            var peer = open(withProgram(program))

        when: 'its app tells it to host, and to connect to somebody'
            peer.tell(new Command.StartHosting(Listeners.at(closedLater(TcpServer.silent()).address)))
            var connection = connect(peer, Identity.random().peerId()) as Connection.Unreachable

        then: 'the state says for both that the slow way does not work, and why'
            connection.slowWay().kind() == kind
            soon.eventually { assert slowWayInto(peer).why().kind() == kind }

        when: 'the app closes the peer'
            peer.close()

        then: 'the program does not run any more'
            StandInProgram.running(program).empty

        where:
            does                                      | commands                                                    || kind
            'ends right away'                         | 'exit 1'                                                    || Trouble.Kind.FAILED
            'says nothing'                            | ''                                                          || Trouble.Kind.TIMED_OUT
            'names something that is not a port'      | takesCommandsAt('somewhere')                                || Trouble.Kind.TIMED_OUT
            'names a port that cannot exist'          | takesCommandsAt(99_999)                                     || Trouble.Kind.FAILED
            'names a port at which nobody listens'    | takesCommandsAt(9)                                          || Trouble.Kind.FAILED
            'names a port and ends'                   | takesCommandsAt(9) + '; exit 0'                             || Trouble.Kind.FAILED
    }

    @Rollup
    def 'An app finds out that the program takes commands, but #does'() {
        given: 'a peer whose program says where it takes commands, and then #does'
            var port = closedLater(new TcpServer({ Socket socket -> socket.inputStream.eachLine { say(socket, answer(it)) } })).address.port
            var program = script(noticeBoard, takesCommandsAt(port))
            var peer = open(withProgram(program))

        when: 'its app tells it to host, and to connect to somebody'
            peer.tell(new Command.StartHosting(Listeners.at(closedLater(TcpServer.silent()).address)))
            var connection = connect(peer, Identity.random().peerId()) as Connection.Unreachable

        then: 'the state says for both that the slow way does not work, and why'
            connection.slowWay().kind() == kind
            soon.eventually { assert slowWayInto(peer).why().kind() == kind }

        when: 'the app closes the peer'
            peer.close()

        then: 'the program does not run any more'
            StandInProgram.running(program).empty

        where:
            does                                     | answer                                                                                                   || kind
            'refuses all of them'                    | { '515 No\r\n' }                                                                                         || Trouble.Kind.FAILED
            'never answers'                          | { '' }                                                                                                   || Trouble.Kind.TIMED_OUT
            'answers without an end'                 | { 'x' * 10_000 }                                                                                         || Trouble.Kind.FAILED
            'hangs up'                               | { throw new IOException('It hangs up.') }                                                                || Trouble.Kind.FAILED
            'does not know its own ports'            | { it.startsWith('GETINFO') ? '250-net/listeners/socks=""\r\n250 OK\r\n' : '250 OK\r\n' }                 || Trouble.Kind.FAILED
            'leads guests to a port that cannot exist' | { it.startsWith('GETINFO') ? '250-net/listeners/socks="127.0.0.1:99999"\r\n250 OK\r\n' : '250 OK\r\n' } || Trouble.Kind.FAILED
    }

    def 'A host does not believe a program that lets guests in under another peer id'() {
        reportInfo """
            The program tells under which name it lets guests in. If that does not belong to the peer id of the host, nobody would ever find it, while the state says that
            all is well. So Hobnob compares the two, and the slow way does not become `Ready`.
        """
        given: 'a program that lets guests in under the peer id of somebody else'
            var program = closedLater(new StandInProgram(noticeBoard, Identity.random().peerId()))
            var peer = open(withProgram(program.path))

        when: 'the app tells its peer to host'
            peer.tell(new Command.StartHosting(Listeners.at(closedLater(TcpServer.silent()).address)))

        then: 'the state says that the slow way did not work'
            soon.eventually { assert slowWayInto(peer).why().kind() == Trouble.Kind.FAILED }
    }

    def 'A program that does not want to end is ended all the same'() {
        reportInfo """
            Usually the program ends when it is asked to. One that hangs may not listen any more. Hobnob gives it 2 seconds, and then has the system end it. After `close()`
            nothing that Hobnob started runs any more, whatever happens.
        """
        given: 'a host whose program does not react when somebody asks it to end'
            var identity = Identity.random()
            var program = closedLater(new StandInProgram(noticeBoard, identity.peerId(), STUBBORN))
            var peer = open(withProgram(program.path, identity))
            startHosting(peer, Listeners.at(closedLater(TcpServer.silent()).address), [Way.SLOW])

        when: 'the app closes its peer'
            var start = System.nanoTime()
            peer.close()

        then: 'the program does not run any more, and this took only some seconds'
            program.running().empty
            Duration.ofNanos(System.nanoTime() - start) < Duration.ofSeconds(8)
    }

    def 'A host that changes its listeners twice in a row never runs two programs at a time'() {
        reportInfo """
            Two programs that let guests in under the same peer id get into each other's way, and guests would end up at either of them. So Hobnob waits until everything of
            before is over, before it hosts with new listeners. This is so also when the listeners change again in the meantime.
        """
        given: 'a host whose program takes 2 seconds to end'
            var identity = Identity.random()
            var program = closedLater(new StandInProgram(noticeBoard, identity.peerId(), STUBBORN))
            var peer = open(withProgram(program.path, identity))
            startHosting(peer, Listeners.at(closedLater(TcpServer.silent()).address), [Way.SLOW])

        when: 'its app tells it to use other listeners, and right after that to use others again'
            peer.tell(new Command.StartHosting(Listeners.at(closedLater(TcpServer.silent()).address)))
            peer.tell(new Command.StartHosting(Listeners.at(closedLater(TcpServer.silent()).address)))

        and: 'somebody counts the programs until the way in is ready again'
            var counts = []
            soon.eventually {
                counts << program.running().size()
                assert (peer.state().hosting() as Hosting.On).slowWay() == new Readiness.Ready()
            }

        then: 'there was never more than one'
            counts.max() == 1
    }

    def 'An app that closes its Hobnob does not wait for a program that says nothing'() {
        given: 'a peer whose program says nothing, and which has started it both for hosting and for connecting'
            var program = script(noticeBoard, '')
            var peer = open(withProgram(program))
            peer.tell(new Command.StartHosting(Listeners.at(closedLater(TcpServer.silent()).address)))
            peer.tell(new Command.Connect(Identity.random().peerId()))
            soon.eventually { assert StandInProgram.running(program).size() == 2 }

        when: 'its app closes it'
            var start = System.nanoTime()
            peer.close()

        then: 'this takes less than the 5 seconds that the program has to say something, and it does not run any more'
            Duration.ofNanos(System.nanoTime() - start) < Duration.ofSeconds(4)
            StandInProgram.running(program).empty
    }

    /** For a script: goes on also when it is asked to end. */
    private static final String STUBBORN = 'trap "" TERM\nwhile :; do sleep 0.2; done'

    private static Settings withProgram(Path program, Identity identity = Identity.random()) {
        Settings.of(identity, CHESS)
                .withNetwork(Network.internet().with(Obstacle.FAST_WAY_BLOCKED))
                .withPatience(IMPATIENT)
                .withSlowWayProgram(program)
    }

    private static Readiness.TryingAgain slowWayInto(Hobnob peer) { (peer.state().hosting() as Hosting.On).slowWay() as Readiness.TryingAgain }
}
