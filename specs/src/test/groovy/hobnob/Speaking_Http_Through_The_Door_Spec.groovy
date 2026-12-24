package hobnob

import dev.hobnob.api.Connection
import dev.hobnob.api.Identity
import dev.hobnob.api.Listeners
import dev.hobnob.api.LocalDoor
import spock.lang.Narrative
import spock.lang.Subject
import spock.lang.Title

import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

@Title('Speaking HTTP through the door')
@Narrative('''
With an HTTP protocol, a guest's app gets a web address, and gives it to the HTTP client that it uses anyway. The
address has the password of the door in its path. The web server of the host must not see that, as it would not know such a
path. So Hobnob takes it out of each request.

Almost everything else gets through as it is, in all the forms that HTTP/1.1 has for sending something. The one
exception is the offer to go on with HTTP/2, which Hobnob leaves out.
''')
@Subject(LocalDoor.Http)
class Speaking_Http_Through_The_Door_Spec extends HobnobSpecification {

    WebServer recipes
    URI base

    def setup() {
        recipes = closedLater(new WebServer('/': 'All recipes', '/soup': 'Boil the water first.', '/cake': 'Beat the eggs.'))
        var host = open(Identity.random(), RECIPES)
        startHosting(host, Listeners.at(recipes.address))
        var guest = open(Identity.random(), RECIPES)
        base = ((connect(guest, host.state().self()) as Connection.Connected).door() as LocalDoor.Http).base()
    }

    def 'A client sends several requests on one socket, as most clients do'() {
        reportInfo """
            Opening a socket takes time, so HTTP clients keep it for the next request. Hobnob has to find
            the beginning of each request in what comes through the socket, to take the password out of all of them.
            Here an app writes three requests to one socket: one without a body, one with a body of a known length, and one more.
        """
        given: 'an app with one socket to the port of the door'
            var socket = closedLater(new Socket(base.host, base.port))
            socket.soTimeout = 10_000

        when: 'it writes three requests, and reads until the web server closes the socket'
            say(socket, "GET ${base.path}soup HTTP/1.1\r\nHost: door\r\n\r\n")
            say(socket, "POST ${base.path}cake HTTP/1.1\r\nHost: door\r\nContent-Length: 13\r\n\r\nGET /a HTTP\r\n")
            say(socket, "GET ${base.path} HTTP/1.1\r\nHost: door\r\nConnection: close\r\n\r\n")
            var answers = readAll(socket)

        then: 'the web server of the host got three requests without the password, and the body as it was'
            recipes.requests == ['GET /soup', 'POST /cake: GET /a HTTP\r\n', 'GET /']

        and: 'the app got the three answers, in the same order'
            answers.findAll('Boil the water first.|Beat the eggs.|All recipes') == ['Boil the water first.', 'Beat the eggs.', 'All recipes']
    }

    def 'A client sends a body whose length it does not know yet, in chunks'() {
        reportInfo """
            A client that sends something while it is still being made does not know how long it will be. It then sends it in
            chunks, each with its length before it: `Transfer-Encoding: chunked`. The next request on the same socket begins after the
            last chunk, which is empty.
        """
        given: 'an app with one socket to the port of the door'
            var socket = closedLater(new Socket(base.host, base.port))
            socket.soTimeout = 10_000

        when: 'it sends `More salt!` in two chunks, and another request after it'
            say(socket, "POST ${base.path}soup HTTP/1.1\r\nHost: door\r\nTransfer-Encoding: chunked\r\n\r\n")
            say(socket, '5\r\nMore \r\n5\r\nsalt!\r\n0\r\n\r\n')
            say(socket, "GET ${base.path}cake HTTP/1.1\r\nHost: door\r\nConnection: close\r\n\r\n")
            readAll(socket)

        then: 'the web server of the host got both'
            recipes.requests == ['POST /soup: More salt!', 'GET /cake']
    }

    def 'Apart from the password, the web server gets every byte as the client sent it'() {
        reportInfo """
            Hobnob reads the headers only to find out where a request ends. It does not put them into another order, or
            write them in another way, as a web server may depend on such things, for example to check a signature.

            The server here answers with exactly what it got. The first request has a body in chunks, with everything that
            the standard allows for chunks: a remark behind a length, and headers after the last chunk.
        """
        given: 'a host with a server that sends back what it got, once the guest has finished'
            var mirror = closedLater(new TcpServer({ Socket socket -> socket.outputStream.write(socket.inputStream.readAllBytes()) }))
            var host = open(Identity.random(), RECIPES)
            startHosting(host, Listeners.at(mirror.address))
        and: 'a guest with a socket to the port of its door'
            var guest = open(Identity.random(), RECIPES)
            var door = (connect(guest, host.state().self()) as Connection.Connected).door() as LocalDoor.Http
            var socket = closedLater(new Socket(door.base().host, door.base().port))
            socket.soTimeout = 10_000
        and: 'two requests, with headers in an unusual form'
            var requests = { String path ->
                "POST ${path}soup HTTP/1.1\r\nhOST:door\r\nX-Twice: a\r\nTRANSFER-encoding:  Chunked\r\nX-Twice: b\r\n\r\n" +
                '5;note=first\r\nMore \r\nA\r\n0\r\n\r\nsalt!\r\n0\r\nAfterwards: yes\r\n\r\n' +
                "GET ${path} HTTP/1.1\r\nHost: door\r\n\r\n"
            }

        when: 'its app sends both, with the path of the door in each'
            sayAndFinish(socket, requests(door.base().path))

        then: 'the server got the same bytes, with `/` in place of the path of the door'
            readAll(socket) == requests('/')
    }

    def 'The HTTP client of the JDK works with the door without any settings'() {
        reportInfo """
            `java.net.http.HttpClient` keeps its sockets for the next request, and offers in the first one on each to go on with HTTP/2.
            Hobnob leaves that offer out, as the password of the door would get through to the host otherwise. So both go on with
            HTTP/1.1, whether the web server knows HTTP/2 or not.
        """
        given: 'the client as the JDK makes it'
            var client = closedLater(HttpClient.newHttpClient())
            var get = { String page ->
                client.send(HttpRequest.newBuilder(base.resolve(page)).build(), HttpResponse.BodyHandlers.ofString()).body()
            }

        expect: 'that it gets one page after the other'
            ['soup', 'cake', 'soup', '.'].collect(get) == ['Boil the water first.', 'Beat the eggs.', 'Boil the water first.', 'All recipes']
            recipes.requests == ['GET /soup', 'GET /cake', 'GET /soup', 'GET /']

        and: 'that the web server was never offered HTTP/2'
            !recipes.headers.any { it.equalsIgnoreCase('Upgrade') || it.equalsIgnoreCase('HTTP2-Settings') }
    }

    def 'A path keeps its question mark, its escapes and everything else that is in it'() {
        when: 'an app asks for an address below the base that has a query and escaped characters'
            URI.create(base.toString() + 'soup?with=p%C3%A4prika&for=2%20people').toURL().text

        then: 'the web server of the host was asked for exactly that'
            recipes.requests == ['GET /soup?with=p%C3%A4prika&for=2%20people']
    }

    def 'After a request for WebSocket, both sides send whatever they like'() {
        reportInfo """
            WebSocket begins as an HTTP request with the header `Upgrade: websocket`. Once the server agreed, the two send
            messages in a form that is not HTTP any more. From this request on, Hobnob passes on everything without looking
            at it. The server here agrees, and then sends back every byte.
        """
        given: 'a host with a server that agrees to every request to change the protocol, and then echoes'
            var echo = closedLater(new TcpServer({ Socket socket ->
                var input = socket.inputStream
                var head = new StringBuilder()
                while (!head.toString().endsWith('\r\n\r\n')) head.append(input.read() as char)
                say(socket, 'HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n')
                input.transferTo(socket.outputStream)
            }))
            var host = open(Identity.random(), RECIPES)
            startHosting(host, Listeners.at(echo.address))
        and: 'a guest that is connected to it'
            var guest = open(Identity.random(), RECIPES)
            var door = (connect(guest, host.state().self()) as Connection.Connected).door() as LocalDoor.Http
            var socket = closedLater(new Socket(door.base().host, door.base().port))
            socket.soTimeout = 10_000

        when: 'its app asks for WebSocket, and then sends bytes that are no HTTP'
            say(socket, "GET ${door.base().path}talk HTTP/1.1\r\nHost: door\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n\r\n")
            sayAndFinish(socket, '\u0001\u0002 not a request\r\n\r\n GET /')

        then: 'they come back unchanged after the answer of the server'
            readAll(socket).endsWith('\r\n\r\n\u0001\u0002 not a request\r\n\r\n GET /')
    }

    def 'When the host declines WebSocket, the client goes on with ordinary requests'() {
        reportInfo """
            A web server that has no WebSocket at an address answers with an error, and the client may use the same
            socket for its next request. Hobnob recognizes that by the password in it, and takes that out as always.
        """
        given: 'an app with one socket to the port of the door'
            var socket = closedLater(new Socket(base.host, base.port))
            socket.soTimeout = 10_000

        when: 'it asks for WebSocket at an address with an ordinary page, reads the answer, and then asks for another page'
            say(socket, "GET ${base.path}soup HTTP/1.1\r\nHost: door\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n\r\n")
            var answer = ''
            while (!answer.endsWith('Boil the water first.')) answer += socket.inputStream.read() as char
            say(socket, "GET ${base.path}cake HTTP/1.1\r\nHost: door\r\nConnection: close\r\n\r\n")

        then: 'the web server got both requests without the password'
            readAll(socket).endsWith('Beat the eggs.')
            recipes.requests == ['GET /soup', 'GET /cake']
    }

    def 'A later request on a socket that does not have the password ends the socket'() {
        reportInfo """
            A web page from the host may have a link that begins with `/`, which leads to the port of the door, but
            without the password. It could even be sent on a socket that has been used with the password before. The host does not
            get it, and the app sees at once that this leads nowhere, and does not wait for an answer.
        """
        given: 'an app with one socket to the port of the door'
            var socket = closedLater(new Socket(base.host, base.port))
            socket.soTimeout = 10_000

        when: 'it writes a request with the password, reads the answer, and writes one without it'
            say(socket, "GET ${base.path}soup HTTP/1.1\r\nHost: door\r\n\r\n")
            var answer = ''
            while (!answer.endsWith('Boil the water first.')) answer += socket.inputStream.read() as char
            say(socket, 'GET /cake HTTP/1.1\r\nHost: door\r\n\r\n')
            var isOver
            try { isOver = socket.inputStream.read() < 0 }
            catch (SocketTimeoutException ignored) { isOver = false }
            catch (IOException ignored) { isOver = true }

        then: 'the socket is over, and the web server of the host got only the first'
            isOver
            recipes.requests == ['GET /soup']
    }
}
