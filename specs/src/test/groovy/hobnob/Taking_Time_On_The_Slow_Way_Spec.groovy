package hobnob

import dev.hobnob.api.HobnobCommand
import dev.hobnob.api.HobnobConnection
import dev.hobnob.api.Hobnob
import dev.hobnob.api.HobnobHosting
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

    def 'The slow way in is ready when the program is connected, and the state says so when that takes too long'() {
        reportInfo """
            The program needs some seconds to connect to its network, and in a bad network a minute. Until then nobody finds the host. An app that
            shows a QR code in the meantime wants to know whether it has to wait a little more, or whether something is wrong. So the state says
            `Preparing` for 20 seconds, and then `TryingAgain`. The program goes on trying all the time, and the way in becomes `Ready` as
            soon as it succeeds.
        """
        given: 'a program that does not get a connection to its network'
            program.isOnline = false
            var host = open(program.settingsFor(ada, CHESS))
            var slowWay = { (host.state().hosting() as HobnobHosting.On).slowWay() }

        when: 'the app tells its peer to host, and 15 seconds go by'
            host.tell(new HobnobCommand.StartHosting(HobnobListeners.at(closedLater(TcpServer.silent()).address)))
            Thread.sleep(15_000)

        then: 'the slow way in is still being prepared'
            slowWay() == new HobnobReadiness.Preparing()

        when: '8 more seconds go by'
            Thread.sleep(8_000)

        then: 'the state says that this takes too long'
            (slowWay() as HobnobReadiness.TryingAgain).why().kind() == HobnobTrouble.Kind.TIMED_OUT

        when: 'the program is connected after all'
            var before = program.running()*.pid()
            program.isOnline = true

        then: 'the slow way in is ready, and still the same program runs'
            soon.eventually { assert slowWay() == new HobnobReadiness.Ready() }
            program.running()*.pid() == before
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
            var page = base.resolve('hello').toURL().text

        then: 'it gets the page'
            page == 'Hi there'
    }
}
