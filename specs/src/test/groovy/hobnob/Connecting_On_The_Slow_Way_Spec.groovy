package hobnob

import dev.hobnob.api.HobnobCommand
import dev.hobnob.api.HobnobConnection
import dev.hobnob.api.Hobnob
import dev.hobnob.api.HobnobPeerSecret
import dev.hobnob.api.HobnobListeners
import dev.hobnob.api.HobnobDoor
import dev.hobnob.api.HobnobPatience
import dev.hobnob.api.HobnobProtocol
import dev.hobnob.api.HobnobTrouble
import dev.hobnob.api.HobnobWay
import org.spockframework.runtime.model.parallel.ExecutionMode
import spock.lang.Execution
import spock.lang.Narrative
import spock.lang.Rollup
import spock.lang.Subject
import spock.lang.Title

import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@Title('Connecting on the slow way')
@Narrative('''
On the internet, the slow way is made by a program that the app brings along. Hobnob tells it what to do, and the program
carries the bytes to the other device, through a network of its own.

In these scenarios a small stand-in takes the place of that program and of its network. Nothing leaves this device, and
each scenario decides what the network does: whether it finds the host, for example, or breaks down. That the real program
connects two peers is shown in "Connecting over the internet".
''')
@Subject(Hobnob)
@Execution(ExecutionMode.CONCURRENT)
class Connecting_On_The_Slow_Way_Spec extends HobnobSpecification {

    HobnobPeerSecret ada = HobnobPeerSecret.random()
    StandInProgram program

    def setup() { program = closedLater(new StandInProgram(noticeBoard, ada.peerId())) }

    @Rollup
    def 'A guest that gets nowhere on the fast way talks to the host on the slow way, in a protocol of #kind'() {
        reportInfo """
            Both apps have the program for the slow way. Ada's Hobnob runs it for as long as she hosts, and it lets guests in under her peer id.
            Ben's Hobnob starts it when the fast way has failed, and asks it for a connection to the same peer id. The door that Ben's app
            gets works like any other.

            The first socket uses the stream with which Hobnob found out that Ada is there. Each further one gets a stream of its own.
        """
        given: 'Ada hosts a server'
            var host = open(program.settingsFor(ada, protocol))
            startHosting(host, HobnobListeners.at(closedLater(server()).address), [HobnobWay.SLOW])

        when: 'Ben connects to her peer id'
            var guest = open(program.settingsFor(HobnobPeerSecret.random(), protocol))
            var connection = connect(guest, ada.peerId()) as HobnobConnection.Connected

        then: 'he is connected on the slow way, and gets an answer on one socket after the other'
            connection.way() == HobnobWay.SLOW
            (1..3).collect { talk(connection.door()) } == [answer] * 3

        where:
            kind    | protocol | server                                  | answer
            'bytes' | CHESS    | { TcpServer.shouting() }                | 'HELLO'
            'HTTP'  | RECIPES  | { new WebServer('/hello': 'Hi there') } | 'Hi there'
    }

    def 'A guest that speaks another protocol is turned away on the slow way'() {
        reportInfo """
            The network of the slow way does not know which app is behind a peer id. So Hobnob asks: the guest says the name of its protocol, and is only
            connected when the host has answered with the same one. A version of an app that is too old to understand the host
            finds out at once, and not in the middle of a game.
        """
        given: 'a host that speaks version 2 of a protocol'
            var server = closedLater(TcpServer.shouting())
            var host = open(program.settingsFor(ada, HobnobProtocol.bytes('chess/2')))
            startHosting(host, HobnobListeners.at(server.address), [HobnobWay.SLOW])

        when: 'a guest that speaks version 1 connects'
            var guest = open(program.settingsFor(HobnobPeerSecret.random(), HobnobProtocol.bytes('chess/1')))
            var connection = connect(guest, ada.peerId()) as HobnobConnection.Unreachable

        then: 'it does not get in, and the server of the host has not heard of it'
            connection.slowWay().kind() == HobnobTrouble.Kind.FAILED
            server.callers.empty
    }

    @Rollup
    def 'When the network of the slow way #does, the host is unreachable'() {
        reportInfo """
            Much can go wrong between two devices. An app has to tell the person two things apart: whether nobody answered, so that it may help to wait
            and to try again (`TIMED_OUT`), or whether there was an answer, and it was a no (`FAILED`). Whatever comes back, also something that
            makes no sense, Hobnob does not wait longer than the app's `HobnobPatience` says.
        """
        given: 'a program that takes the wish for a connection, and whose network then #does'
            program.serveGuest = { Socket socket ->
                socket.outputStream.write(answer as byte[])
                if (staysOpen) socket.inputStream.readAllBytes()
            }

        when: 'a guest connects'
            var patience = new HobnobPatience(Duration.ofMillis(200), Duration.ofSeconds(1))
            var connection = connect(open(program.settingsFor(HobnobPeerSecret.random(), CHESS).withPatience(patience)), ada.peerId()) as HobnobConnection.Unreachable

        then: 'the state says what went wrong'
            connection.slowWay().kind() == kind
            !connection.slowWay().details().blank

        where:
            does                                   | answer                               | staysOpen || kind
            'does not answer'                      | []                                   | true      || HobnobTrouble.Kind.TIMED_OUT
            'hangs up'                             | []                                   | false     || HobnobTrouble.Kind.FAILED
            'asks for a password'                  | [5, 2]                               | true      || HobnobTrouble.Kind.FAILED
            'does not find the host'               | [5, 0, 5, 4, 0, 1, 0, 0, 0, 0, 0, 0] | true      || HobnobTrouble.Kind.FAILED
            'hangs up in the middle of its answer' | [5, 0, 5, 0, 0, 1, 0, 0]             | false     || HobnobTrouble.Kind.FAILED
            'answers in another version'           | [5, 0, 4, 0, 0, 1, 0, 0, 0, 0, 0, 0] | true      || HobnobTrouble.Kind.FAILED
            'answers something without a meaning'  | [5, 0, 5, 0, 7, 1, 0, 0, 0, 0, 0, 0] | true      || HobnobTrouble.Kind.FAILED
            'names an unknown kind of address'     | [5, 0, 5, 0, 0, 9, 0, 0, 0, 0, 0, 0] | true      || HobnobTrouble.Kind.FAILED
            'finds a host that then says nothing'  | [5, 0, 5, 0, 0, 1, 0, 0, 0, 0, 0, 0] | true      || HobnobTrouble.Kind.TIMED_OUT
            'finds a host that then hangs up'      | [5, 0, 5, 0, 0, 1, 0, 0, 0, 0, 0, 0] | false     || HobnobTrouble.Kind.FAILED
    }

    @Rollup
    def 'It does not matter in which form the program says where the host is'() {
        reportInfo """
            When the program has found the host, its answer ends with an address, for which the standard, RFC 1928, has three forms. The address
            means nothing here, but Hobnob has to know where it ends, as the first bytes of the host come right after it.
        """
        given: 'a host'
            var host = open(program.settingsFor(ada, CHESS))
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address), [HobnobWay.SLOW])

        when: 'a guest connects, and the program answers with #form'
            program.serveGuest = { Socket socket -> program.leadToHost(socket, answer) }
            var connection = connect(open(program.settingsFor(HobnobPeerSecret.random(), CHESS)), ada.peerId()) as HobnobConnection.Connected

        then: 'the two understand each other'
            talk(connection.door()) == 'HELLO'

        where:
            form              | answer
            'an IPv4 address' | [5, 0, 0, 1] + [0] * 6
            'an IPv6 address' | [5, 0, 0, 4] + [0] * 18
            'a name'          | [5, 0, 0, 3, 4] + [*'here'.bytes] + [0] * 2
    }

    def 'When the program ends, the connection is lost, and connecting again starts it again'() {
        reportInfo """
            Without the program there is no slow way. Hobnob notices at once when it is gone, and says `Lost`, as with
            any other connection that breaks. Its app connects again as usual.
        """
        given: 'a guest that is connected on the slow way'
            var host = open(program.settingsFor(ada, CHESS))
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address), [HobnobWay.SLOW])
            var programsOfHost = program.running()*.pid()
            var guest = open(program.settingsFor(HobnobPeerSecret.random(), CHESS))
            var before = connect(guest, ada.peerId()) as HobnobConnection.Connected
            var programOfGuest = program.running().find { !(it.pid() in programsOfHost) }

        when: 'something ends the program of the guest'
            programOfGuest.destroyForcibly()

        then: 'the connection is lost'
            soon.eventually { assert guest.state().connectionTo(ada.peerId()).get() == new HobnobConnection.Lost() }

        when: 'the app of the guest connects again'
            var after = connect(guest, ada.peerId()) as HobnobConnection.Connected

        then: 'it gets an answer through another door'
            after.door() != before.door()
            talk(after.door()) == 'HELLO'
    }

    def 'A guest that disconnects ends its sockets on the slow way too, and keeps the program for the next connection'() {
        reportInfo """
            Starting the program and finding a way through its network takes long, so Hobnob keeps the program running until it is closed. That must not
            keep a stream alive: the server of the host hears that the guest is gone, also when nobody was saying anything.
        """
        given: 'a guest that has a socket to the server of the host, on which the server waits'
            var ends = new LinkedBlockingQueue<String>()
            var server = closedLater(new TcpServer({ Socket socket ->
                say(socket, '!')
                try { socket.inputStream.readAllBytes() } finally { ends << 'over' }
            }))
            var host = open(program.settingsFor(ada, CHESS))
            startHosting(host, HobnobListeners.at(server.address), [HobnobWay.SLOW])
            var guest = open(program.settingsFor(HobnobPeerSecret.random(), CHESS))
            var socket = enter((connect(guest, ada.peerId()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes)
            assert socket.inputStream.read() == ('!' as char) as int
            var programs = program.running()*.pid().toSet()

        when: 'the app of the guest tells it to disconnect'
            guest.tell(new HobnobCommand.Disconnect(ada.peerId()))

        then: 'the server of the host hears that the socket is over'
            ends.poll(10, TimeUnit.SECONDS) == 'over'

        and: 'the program of the guest still runs, and serves the next connection'
            connect(guest, ada.peerId()) instanceof HobnobConnection.Connected
            program.running()*.pid().toSet() == programs
    }

    def 'A guest with a silent socket on the slow way is closed as quickly as any other'() {
        reportInfo """
            A chat keeps a socket open on which mostly nothing happens. When the person closes the app, they do not want to wait
            until somebody says something.
        """
        given: 'a guest that has a socket to a server that says nothing'
            var host = open(program.settingsFor(ada, CHESS))
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.silent()).address), [HobnobWay.SLOW])
            var guest = open(program.settingsFor(HobnobPeerSecret.random(), CHESS))
            var socket = enter((connect(guest, ada.peerId()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes)
            say(socket, 'is anybody there?')

        when: 'the app of the guest closes its Hobnob'
            var start = System.nanoTime()
            guest.close()

        then: 'this takes less than 5 seconds, and only the program of the host still runs'
            Duration.ofNanos(System.nanoTime() - start) < Duration.ofSeconds(5)
            program.running().size() == 1
    }

    @Rollup
    def 'Somebody who finds the host on the slow way without being a Hobnob does not get to its server, saying #what'() {
        reportInfo """
            Everybody who knows the peer id of a host can send it something on the slow way, with any program. The host's server should not have
            to deal with that. Hobnob brings only those there who begin with the name of the protocol.
        """
        given: 'a host'
            var server = closedLater(TcpServer.shouting())
            var host = open(program.settingsFor(ada, CHESS))
            startHosting(host, HobnobListeners.at(server.address), [HobnobWay.SLOW])

        when: 'somebody comes in through the network of the slow way, and says something else than the name of the protocol'
            var wayIn = program.waysIn.first()
            var stranger = closedLater(new Socket(wayIn.address, wayIn.port))
            stranger.soTimeout = 10_000
            say(stranger, words)

        then: 'nobody answers, and the server of the host has not heard of it'
            readUntilItEnds(stranger) == ''
            server.callers.empty

        where:
            what                    | words
            'a web request'         | 'GET / HTTP/1.1\r\nHost: ada\r\n\r\n'
            'another protocol'      | 'chess/2\n'
            'a line without an end' | 'x' * 10_000
    }

    /** Says hello through `door`, or asks for the page `hello`, and gives the answer. */
    private String talk(HobnobDoor door) {
        if (door instanceof HobnobDoor.Http) return door.base().resolve('hello').toURL().text
        var socket = enter(door as HobnobDoor.Bytes)
        sayAndFinish(socket, 'hello')
        return readAll(socket)
    }
}
