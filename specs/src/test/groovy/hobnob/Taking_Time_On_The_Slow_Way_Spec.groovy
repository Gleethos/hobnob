package hobnob

import dev.hobnob.api.HobnobCommand
import dev.hobnob.api.HobnobConnection
import dev.hobnob.api.Hobnob
import dev.hobnob.api.HobnobHosting
import dev.hobnob.api.HobnobPatience
import dev.hobnob.api.HobnobPeerSecret
import dev.hobnob.api.HobnobListeners
import dev.hobnob.api.HobnobDoor
import dev.hobnob.api.HobnobReadiness
import dev.hobnob.api.HobnobTrouble
import dev.hobnob.api.HobnobWay
import org.spockframework.runtime.model.parallel.ExecutionMode
import spock.lang.Execution
import spock.lang.Narrative
import spock.lang.Subject
import spock.lang.Title

import java.time.Duration

@Title('Taking time on the slow way')
@Narrative('''
On the slow way, some things are a question of seconds: how long the program may need until it is connected, and how long a stream can be
kept for later. These scenarios wait for that.

As in "Connecting on the slow way", a small stand-in takes the place of the program and of its network.
''')
@Subject(Hobnob)
@Execution(ExecutionMode.CONCURRENT)
class Taking_Time_On_The_Slow_Way_Spec extends HobnobSpecification {

    HobnobPeerSecret ada = HobnobPeerSecret.random()
    StandInProgram program

    def setup() { program = closedLater(new StandInProgram(noticeBoard, ada.peerId())) }

    def 'The slow way in is ready when others can find the host, and the state says so when that takes too long'() {
        reportInfo """
            The program needs some seconds to connect to its network, and in a bad network a minute. Until then nobody finds the host. An app that
            shows a QR code in the meantime wants to know whether it has to wait a little more, or whether something is wrong. So the state says
            `Preparing` for 30 seconds, and then `TryingAgain`. The program goes on trying all the time.

            Being connected is not enough. The program also has to announce in its network where the host is now, and only then the way in is `Ready`. A guest that comes
            earlier would learn that there is nobody, or be sent to where the host was before it was started again.
        """
        given: 'a program that does not get a connection to its network'
            program.isOnline = false
            var host = open(program.settingsFor(ada, CHESS))
            var slowWay = { (host.state().hosting() as HobnobHosting.On).slowWay() }

        when: 'the app tells its peer to host, and 25 seconds go by'
            host.tell(new HobnobCommand.StartHosting(HobnobListeners.at(closedLater(TcpServer.silent()).address)))
            Thread.sleep(25_000)

        then: 'the slow way in is still being prepared'
            slowWay() == new HobnobReadiness.Preparing()

        when: '8 more seconds go by'
            Thread.sleep(8_000)

        then: 'the state says that this takes too long'
            (slowWay() as HobnobReadiness.TryingAgain).why().kind() == HobnobTrouble.Kind.TIMED_OUT

        when: 'the program is connected after all'
            program.isAnnouncing = false
            program.isOnline = true
            Thread.sleep(3_000)

        then: 'the slow way in is not ready yet'
            slowWay() instanceof HobnobReadiness.TryingAgain

        when: 'the program has announced the host too'
            program.isAnnouncing = true

        then: 'the slow way in is ready'
            soon.eventually { assert slowWay() == new HobnobReadiness.Ready() }
    }

    def 'An app may take its time before it opens the first socket, also when the web server of the host is impatient'() {
        reportInfo """
            On the slow way, Hobnob opens a stream to find out whether the host is there, and keeps it for the first socket of the app. Many web servers
            close a socket on which no request comes for a while. When a person looks at the screen for some time and then taps on something, their request should not
            end up on a stream that is closed already. So Hobnob uses that first stream only for 10 seconds, and then opens another one.
        """
        given: 'a web server that closes each socket on which no request comes within 10 seconds'
            var server = closedLater(new TcpServer({ Socket socket ->
                socket.soTimeout = 10_000
                socket.inputStream.newReader('UTF-8').readLine()
                sayAndFinish(socket, 'HTTP/1.1 200 OK\r\nContent-Length: 8\r\nConnection: close\r\n\r\nHi there')
            }))
            var host = open(program.settingsFor(ada, RECIPES))
            startHosting(host, HobnobListeners.at(server.address), [HobnobWay.SLOW])
        and: 'a guest that is connected to it'
            var guest = open(program.settingsFor(HobnobPeerSecret.random(), RECIPES))
            var base = ((connect(guest, ada.peerId()) as HobnobConnection.Connected).door() as HobnobDoor.Http).base()

        when: '11 seconds go by, and then the app of the guest asks for a page'
            Thread.sleep(11_000)
            var socket = closedLater(new Socket(base.host, base.port))
            socket.soTimeout = 10_000
            say(socket, "GET ${base.path}hello HTTP/1.1\r\nHost: door\r\n\r\n")
            var answer = readAll(socket)

        then: 'it gets the page at the first attempt'
            answer.endsWith('Hi there')
    }

    def 'When the program gets stuck while it connects, the host starts another one'() {
        reportInfo """
            The program finds its way into its network through others that it picks at random. Now and then it picks some that do not answer, and waits for
            them for minutes. Another program, which makes a new choice, needs only some seconds. So when 30 seconds go by without any progress,
            Hobnob ends the program and starts it again.
        """
        given: 'a program that stops at 14 percent the first time, and is connected at once the second time'
            program.progress = { int number -> number == 1 ? 14 : 100 }
            var host = open(program.settingsFor(ada, CHESS))

        when: 'the app tells its peer to host, and 50 seconds go by'
            host.tell(new HobnobCommand.StartHosting(HobnobListeners.at(closedLater(TcpServer.silent()).address)))
            Thread.sleep(50_000)

        then: 'the slow way in is ready, with the second program'
            (host.state().hosting() as HobnobHosting.On).slowWay() == new HobnobReadiness.Ready()
            program.started.get() == 2
    }

    def 'A program that takes long in a slow network, but gets on, may go on'() {
        reportInfo """
            Before the program is connected, it loads a list of some megabytes. In a slow network that takes minutes. If Hobnob lost its patience then, the program
            would have to load everything again, and would never be done.
        """
        given: 'a program that gets on by one percent every 10 seconds, and is connected after 45 seconds'
            var start = System.nanoTime()
            program.progress = {
                var seconds = (System.nanoTime() - start).intdiv(1_000_000_000) as int
                seconds < 45 ? 50 + seconds.intdiv(10) : 100
            }
            var host = open(program.settingsFor(ada, CHESS))

        when: 'the app tells its peer to host, and 52 seconds go by'
            host.tell(new HobnobCommand.StartHosting(HobnobListeners.at(closedLater(TcpServer.silent()).address)))
            Thread.sleep(52_000)

        then: 'the slow way in is ready, still with the first program'
            (host.state().hosting() as HobnobHosting.On).slowWay() == new HobnobReadiness.Ready()
            program.started.get() == 1
    }

    def 'When the program of a guest gets stuck, the guest gets to the host with another one, without asking again'() {
        reportInfo """
            For the person who waits, this is one attempt that takes a little longer. Without a new program, every
            further attempt would fail as well, as they all use the same one.
        """
        given: 'a host that can be found on the slow way'
            var host = open(program.settingsFor(ada, CHESS))
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address), [HobnobWay.SLOW])
        and: 'the next program, which is that of the guest, is stuck and leads nowhere'
            program.progress = { int number -> number == 2 ? 14 : 100 }
            program.serveGuest = { Socket guest -> program.started.get() == 2 ? waitForTheEndOfTheSecondProgram() : program.leadToHost(guest) }

        when: 'a guest with the usual patience connects'
            var guest = open(program.settingsFor(HobnobPeerSecret.random(), CHESS).withPatience(HobnobPatience.DEFAULT))
            guest.tell(new HobnobCommand.Connect(ada.peerId()))
            Thread.sleep(43_000)

        then: 'it is connected before its patience is over, with the third program'
            guest.state().connectionTo(ada.peerId()).get() instanceof HobnobConnection.Connected
            program.started.get() == 3
    }

    /** One program is left then, that of the host. */
    private void waitForTheEndOfTheSecondProgram() { while (program.running().size() > 1) Thread.sleep(50) }

    def 'A guest finds a host that has started again since they were connected'() {
        reportInfo """
            Somebody restarts the app that hosts, or the whole computer. The host has the same peer id as before, but the network of the slow way finds it at another place. A guest that
            stayed open still knows the old one. When its app needs the host, Hobnob notices that nobody answers there any more, and looks for it afresh.
        """
        given: 'a guest that is connected on the slow way'
            var listeners = HobnobListeners.at(closedLater(TcpServer.shouting()).address)
            var host = open(program.settingsFor(ada, CHESS))
            startHosting(host, listeners, [HobnobWay.SLOW])
            var guest = open(program.settingsFor(HobnobPeerSecret.random(), CHESS))
            var connection = connect(guest, ada.peerId()) as HobnobConnection.Connected

        when: 'the host is closed, and another one opened with the same secret'
            host.close()
            startHosting(open(program.settingsFor(ada, CHESS)), listeners, [HobnobWay.SLOW])
        and: 'the first stream is too old to be used'
            Thread.sleep(10_000)
        and: 'the app of the guest opens a socket and says something'
            var socket = enter(connection.door() as HobnobDoor.Bytes)
            socket.soTimeout = 18_000
            sayAndFinish(socket, 'hello')

        then: 'the new host answers'
            readAll(socket) == 'HELLO'

        when: 'the app connects again instead of waiting'
            var start = System.nanoTime()
            guest.tell(new HobnobCommand.Disconnect(ada.peerId()))
            var next = connect(guest, ada.peerId())

        then: 'that does not take long either'
            next instanceof HobnobConnection.Connected
            Duration.ofNanos(System.nanoTime() - start) < Duration.ofSeconds(8)
    }

    def 'When the way to a host leads through somebody who does not answer, the guest takes another way around'() {
        reportInfo """
            The program is connected here, but one of those through whom it wants to get to the host is silent. It would wait for the better part of a minute, and
            when asked again go on waiting for the same one. So after 10 seconds, Hobnob asks it for another route to the same host, and
            takes whichever is there first. It stays with that one for all sockets of the app.
        """
        given: 'a host that can be found on the slow way, but not on the usual route'
            var host = open(program.settingsFor(ada, CHESS))
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address), [HobnobWay.SLOW])
            program.isUsualRouteStuck = true

        when: 'a guest connects'
            var start = System.nanoTime()
            var door = (connect(open(program.settingsFor(HobnobPeerSecret.random(), CHESS)), ada.peerId()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes
            var seconds = (System.nanoTime() - start) / 1e9

        then: 'it is connected a little more than 10 seconds later'
            seconds > 10
            seconds < 15

        when: 'its app opens two sockets'
            start = System.nanoTime()
            var answers = ['one', 'two'].collect { word ->
                var socket = enter(door)
                sayAndFinish(socket, word)
                readAll(socket)
            }

        then: 'both get their answers without waiting for the usual route again'
            answers == ['ONE', 'TWO']
            System.nanoTime() - start < 5_000_000_000
    }
}
