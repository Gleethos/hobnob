package hobnob

import dev.hobnob.api.HobnobCommand
import dev.hobnob.api.HobnobConnection
import dev.hobnob.api.Hobnob
import dev.hobnob.api.HobnobHosting
import dev.hobnob.api.HobnobPeerSecret
import dev.hobnob.api.HobnobListeners
import dev.hobnob.api.HobnobNetwork
import dev.hobnob.api.HobnobNetwork.Obstacle
import dev.hobnob.api.HobnobReadiness
import dev.hobnob.api.HobnobSettings
import dev.hobnob.api.HobnobTrouble
import dev.hobnob.api.HobnobWay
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
            peer.tell(new HobnobCommand.StartHosting(HobnobListeners.at(closedLater(TcpServer.silent()).address)))
            var connection = connect(peer, HobnobPeerSecret.random().peerId()) as HobnobConnection.Unreachable

        then: 'the state says for both that the slow way does not work, and why'
            connection.slowWay().kind() == kind
            soon.eventually { assert slowWayInto(peer).why().kind() == kind }

        when: 'the app closes the peer'
            peer.close()

        then: 'the program does not run any more'
            StandInProgram.running(program).empty

        where:
            does                                      | commands                                                    || kind
            'ends right away'                         | 'exit 1'                                                    || HobnobTrouble.Kind.FAILED
            'says nothing'                            | ''                                                          || HobnobTrouble.Kind.TIMED_OUT
            'names something that is not a port'      | takesCommandsAt('somewhere')                                || HobnobTrouble.Kind.TIMED_OUT
            'names a port that cannot exist'          | takesCommandsAt(99_999)                                     || HobnobTrouble.Kind.FAILED
            'names a port at which nobody listens'    | takesCommandsAt(9)                                          || HobnobTrouble.Kind.FAILED
            'names a port and ends'                   | takesCommandsAt(9) + '; exit 0'                             || HobnobTrouble.Kind.FAILED
    }

    @Rollup
    def 'An app finds out that the program takes commands, but #does'() {
        given: 'a peer whose program says where it takes commands, and then #does'
            var port = closedLater(new TcpServer({ Socket socket -> socket.inputStream.eachLine { say(socket, answer(it)) } })).address.port
            var program = script(noticeBoard, takesCommandsAt(port))
            var peer = open(withProgram(program))

        when: 'its app tells it to host, and to connect to somebody'
            peer.tell(new HobnobCommand.StartHosting(HobnobListeners.at(closedLater(TcpServer.silent()).address)))
            var connection = connect(peer, HobnobPeerSecret.random().peerId()) as HobnobConnection.Unreachable

        then: 'the state says for both that the slow way does not work, and why'
            connection.slowWay().kind() == kind
            soon.eventually { assert slowWayInto(peer).why().kind() == kind }

        when: 'the app closes the peer'
            peer.close()

        then: 'the program does not run any more'
            StandInProgram.running(program).empty

        where:
            does                                     | answer                                                                                                   || kind
            'refuses all of them'                    | { '515 No\r\n' }                                                                                         || HobnobTrouble.Kind.FAILED
            'never answers'                          | { '' }                                                                                                   || HobnobTrouble.Kind.TIMED_OUT
            'answers without an end'                 | { 'x' * 10_000 }                                                                                         || HobnobTrouble.Kind.FAILED
            'hangs up'                               | { throw new IOException('It hangs up.') }                                                                || HobnobTrouble.Kind.FAILED
            'does not know its own ports'            | { it.startsWith('GETINFO') ? '250-net/listeners/socks=""\r\n250 OK\r\n' : '250 OK\r\n' }                 || HobnobTrouble.Kind.FAILED
            'leads guests to a port that cannot exist' | { it.startsWith('GETINFO') ? '250-net/listeners/socks="127.0.0.1:99999"\r\n250 OK\r\n' : '250 OK\r\n' } || HobnobTrouble.Kind.FAILED
    }

    def 'A host does not believe a program that lets guests in under another peer id'() {
        reportInfo """
            The program tells under which name it lets guests in. If that does not belong to the peer id of the host, nobody would ever find it, while the state says that
            all is well. So Hobnob compares the two, and the slow way does not become `Ready`.
        """
        given: 'a program that lets guests in under the peer id of somebody else'
            var program = closedLater(new StandInProgram(noticeBoard, HobnobPeerSecret.random().peerId()))
            var peer = open(withProgram(program.path))

        when: 'the app tells its peer to host'
            peer.tell(new HobnobCommand.StartHosting(HobnobListeners.at(closedLater(TcpServer.silent()).address)))

        then: 'the state says that the slow way did not work'
            soon.eventually { assert slowWayInto(peer).why().kind() == HobnobTrouble.Kind.FAILED }
    }

    def 'What the program has written is deleted when the app closes its peer'() {
        reportInfo """
            Hobnob gives the program an empty directory for temporary files. There, the program keeps a few megabytes that it has learned
            about its network. An app that runs every day would fill the device with them.
        """
        given: 'a host whose program tells which directory it got, and has written something into it'
            var secret = HobnobPeerSecret.random()
            var note = noticeBoard.resolve('where')
            var program = closedLater(new StandInProgram(noticeBoard, secret.peerId(), "echo a lot > \"\$directory/learned\"; echo \"\$directory\" > '$note'"))
            var peer = open(withProgram(program.path, secret))
            startHosting(peer, HobnobListeners.at(closedLater(TcpServer.silent()).address), [HobnobWay.SLOW])
            var directory = new File(note.toFile().text.strip())
            assert new File(directory, 'learned').exists()

        when: 'the app closes its peer'
            peer.close()

        then: 'the directory is gone'
            !directory.exists()
    }

    def 'A program that does not want to end is ended all the same'() {
        reportInfo """
            Usually the program ends when it is asked to. One that hangs may not listen any more. Hobnob gives it 2 seconds, and then has the system end it. After `close()`
            nothing that Hobnob started runs any more, whatever happens.
        """
        given: 'a host whose program does not react when somebody asks it to end'
            var secret = HobnobPeerSecret.random()
            var program = closedLater(new StandInProgram(noticeBoard, secret.peerId(), STUBBORN))
            var peer = open(withProgram(program.path, secret))
            startHosting(peer, HobnobListeners.at(closedLater(TcpServer.silent()).address), [HobnobWay.SLOW])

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
            var secret = HobnobPeerSecret.random()
            var program = closedLater(new StandInProgram(noticeBoard, secret.peerId(), STUBBORN))
            var peer = open(withProgram(program.path, secret))
            startHosting(peer, HobnobListeners.at(closedLater(TcpServer.silent()).address), [HobnobWay.SLOW])

        when: 'its app tells it to use other listeners, and right after that to use others again'
            peer.tell(new HobnobCommand.StartHosting(HobnobListeners.at(closedLater(TcpServer.silent()).address)))
            peer.tell(new HobnobCommand.StartHosting(HobnobListeners.at(closedLater(TcpServer.silent()).address)))

        and: 'somebody counts the programs until the way in is ready again'
            var counts = []
            soon.eventually {
                counts << program.running().size()
                assert (peer.state().hosting() as HobnobHosting.On).slowWay() == new HobnobReadiness.Ready()
            }

        then: 'there was never more than one'
            counts.max() == 1
    }

    def 'An app that closes its Hobnob does not wait for a program that says nothing'() {
        given: 'a peer whose program says nothing, and which has started it both for hosting and for connecting'
            var program = script(noticeBoard, '')
            var peer = open(withProgram(program))
            peer.tell(new HobnobCommand.StartHosting(HobnobListeners.at(closedLater(TcpServer.silent()).address)))
            peer.tell(new HobnobCommand.Connect(HobnobPeerSecret.random().peerId()))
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

    private static HobnobSettings withProgram(Path program, HobnobPeerSecret secret = HobnobPeerSecret.random()) {
        HobnobSettings.of(secret, CHESS)
                .withNetwork(HobnobNetwork.internet().with(Obstacle.FAST_WAY_BLOCKED))
                .withPatience(IMPATIENT)
                .withSlowWayProgram(program)
    }

    private static HobnobReadiness.TryingAgain slowWayInto(Hobnob peer) { (peer.state().hosting() as HobnobHosting.On).slowWay() as HobnobReadiness.TryingAgain }
}
