package hobnob

import com.sun.net.httpserver.HttpServer
import dev.hobnob.api.HobnobConnection
import dev.hobnob.api.HobnobDoor
import dev.hobnob.api.HobnobListeners
import dev.hobnob.api.HobnobPeerSecret
import org.spockframework.runtime.model.parallel.ExecutionMode
import spock.lang.Narrative
import spock.lang.Subject
import spock.lang.Title
import spock.lang.Execution

import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@Title('Asking for many pages at once')
@Narrative('''
Up to 16 requests of an app can be under way to a host at a time. An HTTP client knows nothing of that. It opens as many sockets as it likes, and keeps
each of them open after its page has come, for a request that may follow.

So Hobnob listens to what the web server answers. A socket on which everything has been answered makes room as soon as another one needs its
place, and one on which something is still under way never does. The app notices nothing of it: all its sockets stay open, and it can go on using them. When there is no room for half a
minute, the app learns why.
''')
@Subject(HobnobDoor.Http)
@Execution(ExecutionMode.CONCURRENT)
class Asking_For_Many_Pages_At_Once_Spec extends HobnobSpecification {

    private static final String NEWS = 'HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n4\r\nNews\r\n'
    private static final String PAGE = 'HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\nSoup'

    def 'A client that sends 60 requests at the same time gets all the answers, as with #method'() {
        reportInfo """
            The client of the JDK opens a socket for each request that it sends while the others are busy. A request such as `POST`
            must not get lost, as a client may not simply send it again: nobody knows whether the host has heard of it.
        """
        given: 'a web server that needs a moment for each page'
            var server = HttpServer.create(new InetSocketAddress('127.0.0.1', 0), 100)
            server.executor = Executors.newVirtualThreadPerTaskExecutor()
            server.createContext('/') { exchange ->
                var said = new String(exchange.requestBody.readAllBytes(), 'UTF-8')
                Thread.sleep(200)
                var page = "Soup $said".getBytes('UTF-8')
                exchange.sendResponseHeaders(200, page.length)
                exchange.responseBody.withCloseable { it.write(page) }
            }
            server.start()
            closedLater({ server.stop(0) } as AutoCloseable)
        and: 'a guest, and the client as the JDK makes it'
            var base = doorTo(server.address).base()
            var client = closedLater(HttpClient.newHttpClient())

        when: 'the app sends 60 requests without waiting for the answers'
            var start = System.nanoTime()
            var answers = (1..60).collect { number ->
                var body = method == 'POST' ? HttpRequest.BodyPublishers.ofString("with salt $number") : HttpRequest.BodyPublishers.noBody()
                client.sendAsync(HttpRequest.newBuilder(base).method(method, body).build(), HttpResponse.BodyHandlers.ofString())
            }*.join()

        then: 'each of them is answered'
            answers*.statusCode() == [200] * 60
            answers*.body() == (1..60).collect { method == 'POST' ? "Soup with salt $it" : 'Soup ' }

        and: 'none has waited until the client gave up its unused sockets, which takes 30 seconds'
            Duration.ofNanos(System.nanoTime() - start) < Duration.ofSeconds(20)

        where:
            method << ['GET', 'POST']
    }

    def 'A socket makes room for another one when everything on it has been answered: #what'() {
        reportInfo """
            There are several ways in which an answer can end (RFC 9112, section 6.3), and Hobnob has to know them all. The app here keeps its 16 sockets open after the answers.

            Hobnob does not end any of them. A client may send its next request on any socket that it has kept, at any moment, and if the socket ended in the same
            moment, the request would be lost.
        """
        given: 'a web server that gives the same answer to every request, and leaves its sockets open'
            var server = closedLater(new TcpServer({ Socket socket ->
                while (readHead(socket)) say(socket, answer)
            }))
            var door = doorTo(server.address)

        when: 'an app asks for something on 16 sockets, and gets its answers'
            var sockets = (1..16).collect { ask(door, method) }
            var answers = sockets.collect { read(it, answer.length()) }

        then: 'they are what the web server said'
            answers == [answer] * 16

        when: 'the app needs one more socket, and closes none'
            var oneMore = ask(door, method)

        then: 'this one is answered too'
            read(oneMore, answer.length()) == answer

        when: 'the app goes on with the ones that it has kept'
            sockets.each { ask(door, method, '', it) }

        then: 'they are as good as before'
            sockets.collect { read(it, answer.length()) } == [answer] * 16

        where:
            what                                 | method | answer
            'a page of a known length'           | 'GET'  | PAGE
            'an empty page'                      | 'GET'  | 'HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n'
            'a page in chunks'                   | 'GET'  | 'HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nSo\r\n2;salt=1\r\nup\r\n0\r\n\r\n'
            'a page in chunks, and a last word'  | 'GET'  | 'HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n4\r\nSoup\r\n0\r\nCooked-By: Ada\r\n\r\n'
            'only the length of the page'        | 'HEAD' | 'HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\n'
            'no page'                            | 'GET'  | 'HTTP/1.1 204 No Content\r\n\r\n'
            'the page is still the same'         | 'GET'  | 'HTTP/1.1 304 Not Modified\r\nContent-Length: 4\r\n\r\n'
            'a hint, and then the page'          | 'GET'  | 'HTTP/1.1 103 Early Hints\r\nLink: <salt>\r\n\r\n' + PAGE
    }

    def 'A socket on which something is under way never makes room: #what'() {
        reportInfo """
            Some answers take long on purpose. A server that has news from time to time sends them as one long answer. If Hobnob took such a
            socket for unused, the app would miss the news. When it cannot tell, it leaves the socket alone too.

            On each socket here, the app has got a page before. So it was unused for a moment, and is not any more.
        """
        given: 'a web server that has a page, and then says only a part of its next answer for now'
            var goOn = new CountDownLatch(1)
            var asked = new AtomicInteger()
            var server = closedLater(new TcpServer({ Socket socket ->
                readHead(socket)
                say(socket, PAGE)
                readHead(socket)
                asked.incrementAndGet()
                say(socket, beginning)
                goOn.await()
                say(socket, rest)
            }))
            var door = doorTo(server.address)

        and: 'an app that got the page on 16 sockets'
            var sockets = (1..16).collect { ask(door, 'GET') }
            assert sockets.collect { read(it, PAGE.length()) } == [PAGE] * 16

        when: 'the app asks for something else on each of them, and wants one more socket'
            sockets.each { ask(door, 'GET', headers, it) }
            soon.eventually { assert asked.get() == 16 }
            var heard = sockets.collect { read(it, beginning.length()) }
            var oneMore = ask(door, 'GET')
        and: 'some time goes by'
            Thread.sleep(2_000)

        then: 'the web server has not heard of that one'
            server.callers.size() == 16

        when: 'the web server says the rest'
            goOn.countDown()

        then: 'the app gets all of the 16 answers, closes its sockets, and gets the page on the last one too'
            [heard, sockets.collect { it.withCloseable { read(it, rest.length()) } }].transpose()*.join() == [beginning + rest] * 16
            read(oneMore, PAGE.length()) == PAGE

        where:
            what                                  | headers                | beginning                                                               | rest
            'there is no answer yet'              | ''                     | ''                                                                      | PAGE
            'the headers have only begun'         | ''                     | 'HTTP/1.1 200 OK\r\nContent-'                                           | 'Length: 4\r\n\r\nSoup'
            'half of the page is missing'         | ''                     | 'HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\nSo'                        | 'up'
            'news come in chunks'                 | ''                     | 'HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n4\r\nNews\r\n'    | '4\r\nMore\r\n0\r\n\r\n'
            'the page has no length'              | ''                     | 'HTTP/1.1 200 OK\r\n\r\nSo'                                             | 'up'
            'it is an answer of an older kind'    | ''                     | 'HTTP/1.0 200 OK\r\nContent-Length: 4\r\n\r\nSoup'                      | ''
            'there was only a hint so far'        | ''                     | 'HTTP/1.1 103 Early Hints\r\n\r\n'                                      | PAGE
            'it is a WebSocket'                   | 'Upgrade: websocket'   | 'HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\n\r\n'        | 'HTTP/1.1 is not spoken here'
            'the request itself is not complete'  | 'Content-Length: 1000' | PAGE                                                                    | ''
    }

    def 'A client may wait for the end of its socket when #who has said that there will be no other request'() {
        reportInfo """
            Simple clients read until the socket ends. With the header `Connection: close`, either side can say that this is going to happen after the answer.
        """
        given: 'a web server that ends each socket after one answer, once it is told to go on'
            var goOn = new CountDownLatch(1)
            var server = closedLater(new TcpServer({ Socket socket ->
                readHead(socket)
                goOn.await()
                say(socket, answer)
                Thread.sleep(300)
            }))
            var door = doorTo(server.address)

        when: 'an app has more requests than there is room for'
            var sockets = (1..40).collect { ask(door, 'GET', headers) }
            soon.eventually { assert server.callers.size() == 16 }
            goOn.countDown()

        then: 'each socket ends after its answer, also while the app has not closed the ones before'
            sockets.collect { readAll(it) } == [answer] * 40

        where:
            who              | headers                         | answer
            'the client'     | 'Connection: close'             | PAGE
            'the web server' | ''                              | PAGE.replace('Content', 'Connection: close\r\nContent')
            'one of several' | 'connection: keep-alive, Close' | PAGE
    }

    def 'An app can open one stream of news after the other, although the web server does not notice that it has left the ones before'() {
        reportInfo """
            A page on a phone listens to the news of a server, is reloaded, and listens again. A web server that has nothing to say for now does not look whether
            somebody is still there. So Hobnob ends its socket when the guest is gone. Otherwise the ones that nobody listens to would add
            up, until the guest gets nothing any more.
        """
        given: 'a web server that sends one piece of news on each socket, and then none for hours'
            var left = new AtomicInteger()
            var server = closedLater(new TcpServer({ Socket socket ->
                readHead(socket)
                say(socket, NEWS)
                try { while (true) { Thread.sleep(200); socket.sendUrgentData(0) } } catch (IOException ignored) { left.incrementAndGet() }
            }))
            var door = doorTo(server.address)

        when: 'an app listens 50 times, and leaves each time after the first piece'
            var heard = (1..50).collect { ask(door, 'GET').withCloseable { read(it, NEWS.length()) } }

        then: 'it got the news each time'
            heard == [NEWS] * 50

        and: 'the web server is rid of all these sockets but the 16 whose places nobody has needed yet'
            soon.eventually { assert left.get() >= 34 }
    }

    def 'A client may open hundreds of sockets at the same moment'() {
        given: 'a web server with a page'
            var server = closedLater(new TcpServer({ Socket socket -> while (readHead(socket)) say(socket, PAGE) }))
            var door = doorTo(server.address)

        when: 'an app opens 500 sockets, and asks for the page on each only after that'
            var sockets = (1..500).collect { closedLater(new Socket(door.base().host, door.base().port)) }
            sockets.each { ask(door, 'GET', '', it) }

        then: 'it gets all the answers'
            sockets.collect { read(it, PAGE.length()) } == [PAGE] * 500
    }

    def 'A client may send its next request before it has the answer to the last one, also when others wait for room'() {
        given: 'a web server that answers one request after the other, once it is told to go on'
            var goOn = new CountDownLatch(1)
            var server = closedLater(new TcpServer({ Socket socket ->
                while (readHead(socket)) {
                    goOn.await()
                    say(socket, PAGE)
                }
            }))
            var door = doorTo(server.address)

        when: 'an app asks for a page on 16 sockets, and on one more, for which there is no room'
            var sockets = (1..16).collect { ask(door, 'GET') }
            soon.eventually { assert server.callers.size() == 16 }
            var oneMore = ask(door, 'GET')
        and: 'it asks for a second page on each of the 16, and only then the web server goes on'
            sockets.each { ask(door, 'GET', '', it) }
            goOn.countDown()

        then: 'all requests are answered'
            sockets.collect { read(it, 2 * PAGE.length()) } == [PAGE + PAGE] * 16
            read(oneMore, PAGE.length()) == PAGE
    }

    def 'When the app closes its Hobnob, a request that waits for room does not hold it up'() {
        given: 'a web server that never answers, and an app with 17 requests to it'
            var server = closedLater(TcpServer.silent())
            var host = open(HobnobPeerSecret.random(), RECIPES)
            startHosting(host, HobnobListeners.at(server.address))
            var guest = open(HobnobPeerSecret.random(), RECIPES)
            var door = (connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Http
            16.times { ask(door, 'GET') }
            soon.eventually { assert server.callers.size() == 16 }
            var waiting = ask(door, 'GET')

        when: 'the app closes its Hobnob'
            var start = System.nanoTime()
            guest.close()

        then: 'that is done soon, and the socket of the last request has ended'
            Duration.ofNanos(System.nanoTime() - start) < Duration.ofSeconds(5)
            readUntilItEnds(waiting) == ''
    }

    def 'A request for which there is no room for 30 seconds is answered by the door itself'() {
        given: 'a web server that has news from time to time, and an app that waits for them on 16 sockets'
            var server = closedLater(new TcpServer({ Socket socket ->
                readHead(socket)
                say(socket, 'HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n')
                socket.inputStream.readAllBytes()
            }))
            var door = doorTo(server.address)
            16.times { ask(door, 'GET') }
            soon.eventually { assert server.callers.size() == 16 }

        when: 'the app asks for one more page'
            var start = System.nanoTime()
            var oneMore = ask(door, 'GET')
            oneMore.soTimeout = 60_000
            var answer = readAll(oneMore)

        then: 'it gets an answer that says why there is none, and that the host knows nothing of the request'
            answer.startsWith('HTTP/1.1 503 Service Unavailable\r\n')
            answer.contains('The app has too many requests under way at the same time. The host has not heard of this one.')
            server.callers.size() == 16

        and: 'it did not come before half a minute was over'
            Duration.ofNanos(System.nanoTime() - start) > Duration.ofSeconds(28)
    }

    /** The door of a guest to a host with the web server at `address`. */
    private HobnobDoor.Http doorTo(InetSocketAddress address) {
        var host = open(HobnobPeerSecret.random(), RECIPES)
        startHosting(host, HobnobListeners.at(address))
        return (connect(open(HobnobPeerSecret.random(), RECIPES), host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Http
    }

    /** Sends a request on `socket`, or on a new one. */
    private Socket ask(HobnobDoor.Http door, String method, String headers = '', Socket socket = closedLater(new Socket(door.base().host, door.base().port))) {
        socket.soTimeout = 20_000
        say(socket, "$method ${door.base().path}soup HTTP/1.1\r\nHost: door\r\n${headers ? headers + '\r\n' : ''}\r\n")
        return socket
    }

    /** Whether there was a request on `socket`, whose head was read. */
    private static boolean readHead(Socket socket) {
        var head = new StringBuilder()
        while (!head.toString().endsWith('\r\n\r\n')) {
            int next = socket.inputStream.read()
            if (next < 0) return false
            head.append(next as char)
        }
        return true
    }

    private static String read(Socket socket, int letters) { new String(socket.inputStream.readNBytes(letters), 'UTF-8') }
}
