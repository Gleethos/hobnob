package hobnob

import com.sun.management.HotSpotDiagnosticMXBean
import com.sun.management.UnixOperatingSystemMXBean
import dev.hobnob.api.HobnobCommand
import dev.hobnob.api.HobnobConnection
import dev.hobnob.api.Hobnob
import dev.hobnob.api.HobnobPeerSecret
import dev.hobnob.api.HobnobListeners
import dev.hobnob.api.HobnobDoor
import spock.lang.Narrative
import spock.lang.Subject
import spock.lang.Title
import spock.util.concurrent.PollingConditions

import java.lang.management.ManagementFactory
import java.nio.file.Files

@Title('Running for a long time')
@Narrative('''
An app on a computer at home may host for months. Guests come and go, and open thousands of sockets. Everything that belongs
to one of them has to go away with it, however it ended: the files that the system opened for it, the threads, and its place at the door.
Otherwise something runs out one day, and the app stops working for no reason that anybody could see.

These scenarios do in some seconds what otherwise takes days, and count before and after.
''')
@Subject(Hobnob)
class Running_For_A_Long_Time_Spec extends HobnobSpecification {

    def 'A thousand sockets leave nothing behind, however they end'() {
        given: 'a guest that is connected to a host. Its server repeats what is said, until it hears "leave" and closes the socket'
            var server = closedLater(new TcpServer({ Socket socket ->
                for (int next; (next = socket.inputStream.read()) >= 0 && next != ('l' as char) as int; ) socket.outputStream.write(next)
            }))
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(server.address))
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var door = (connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes
        and: 'four ways in which a socket may end'
            var ends = [
                    { Socket socket -> sayAndFinish(socket, 'the guest finishes'); readAll(socket) },
                    { Socket socket -> say(socket, 'leave'); readUntilItEnds(socket) },
                    { Socket socket -> say(socket, 'the guest just goes') },
                    { Socket socket -> say(socket, 'the guest crashes'); socket.setSoLinger(true, 0) }]
            var useSockets = { int howMany ->
                (0..<8).collect { part ->
                    Thread.ofVirtual().start {
                        howMany.intdiv(8).times { number ->
                            new Socket(door.address().address, door.address().port).withCloseable { socket ->
                                socket.soTimeout = 10_000
                                socket.outputStream.write(door.greeting())
                                ends[(part + number) % 4](socket)
                            }
                        }
                    }
                }*.join()
            }

        when: 'the app of the guest has used some sockets, and somebody counts what is open'
            useSockets(80)
            Thread.sleep(1_000)
            var filesBefore = openFiles()
            var threadsBefore = threads()

        and: 'it uses a thousand more, 8 at a time'
            useSockets(1_000)

        then: 'soon there are about as many open files and threads as before'
            soon.eventually { assert openFiles() < filesBefore + 20 }
            soon.eventually { assert threads() < threadsBefore + 20 }

        and: 'all 16 places at the door are free'
            new PollingConditions(timeout: 20, delay: 0.5).eventually {
                var sockets = (1..16).collect { enter(door) }
                try { assert sockets.every { say(it, '!'); it.inputStream.read() == ('!' as char) as int } }
                finally { sockets*.close() }
            }
    }

    def 'Hosting, connecting and disconnecting again and again leaves nothing behind'() {
        given: 'two peers, and what they do again and again'
            var server = closedLater(TcpServer.shouting())
            var host = open(HobnobPeerSecret.random(), CHESS)
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var meet = {
                startHosting(host, HobnobListeners.at(server.address))
                var door = (connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes
                new Socket(door.address().address, door.address().port).withCloseable { it.outputStream.write(door.greeting()) }
                guest.tell(new HobnobCommand.Disconnect(host.state().self()))
                host.tell(new HobnobCommand.StopHosting())
            }

        when: 'they have done so 5 times, and somebody counts what is open'
            5.times { meet() }
            Thread.sleep(1_000)
            var filesBefore = openFiles()
            var threadsBefore = threads()

        and: 'they do it 50 times more'
            50.times { meet() }

        then: 'soon there are about as many open files and threads as before'
            soon.eventually { assert openFiles() < filesBefore + 20 }
            soon.eventually { assert threads() < threadsBefore + 20 }
    }

    /** How many files and sockets this process has open. */
    private static long openFiles() { (ManagementFactory.operatingSystemMXBean as UnixOperatingSystemMXBean).openFileDescriptorCount }

    /** How many threads this process has, with the virtual ones. */
    private int threads() {
        var dump = noticeBoard.resolveSibling("threads-${UUID.randomUUID()}.json")
        ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean).dumpThreads(dump.toString(), HotSpotDiagnosticMXBean.ThreadDumpFormat.JSON)
        try { return Files.readString(dump).count('"tid"') } finally { Files.delete(dump) }
    }
}
