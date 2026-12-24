package hobnob

import dev.hobnob.api.HobnobConnection
import dev.hobnob.api.HobnobPeerSecret
import dev.hobnob.api.HobnobListeners
import dev.hobnob.api.HobnobDoor
import spock.lang.Narrative
import spock.lang.Rollup
import spock.lang.Subject
import spock.lang.Title

import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

@Title('Speaking HTTP through the door')
@Narrative('''
With an HTTP protocol, a guest's app gets a web address, and gives it to the HTTP client that it uses anyway. The
address has the password of the door in its path. The web server of the host must not see that, as it would not know such a
path. So Hobnob takes it out of each request.

Almost everything else gets through as it is, in all the forms that HTTP/1.1 has for sending something. The one
exception is the offer to go on with HTTP/2, which Hobnob leaves out.
''')
@Subject(HobnobDoor.Http)
class Speaking_Http_Through_The_Door_Spec extends HobnobSpecification {

    WebServer recipes
    URI base

    def setup() {
        recipes = closedLater(new WebServer('/': 'All recipes', '/soup': 'Boil the water first.', '/cake': 'Beat the eggs.'))
        var host = open(HobnobPeerSecret.random(), RECIPES)
        startHosting(host, HobnobListeners.at(recipes.address))
        var guest = open(HobnobPeerSecret.random(), RECIPES)
        base = ((connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Http).base()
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
            var host = open(HobnobPeerSecret.random(), RECIPES)
            startHosting(host, HobnobListeners.at(mirror.address))
        and: 'a guest with a socket to the port of its door'
            var guest = open(HobnobPeerSecret.random(), RECIPES)
            var door = (connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Http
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

    @Rollup
    def 'The host does not learn the password of the door from where a browser came from, such as #referer'() {
        reportInfo """
            When somebody clicks on a link, a browser tells the web server in the header `Referer` on which page the link was. The address of that page
            has the password of the door in it, and web servers like to write this header into their logs. So Hobnob takes the
            password out of all headers, wherever it is.
        """
        given: 'a host with a server that sends back what it got, once the guest has finished'
            var mirror = closedLater(new TcpServer({ Socket socket -> socket.outputStream.write(socket.inputStream.readAllBytes()) }))
            var host = open(HobnobPeerSecret.random(), RECIPES)
            startHosting(host, HobnobListeners.at(mirror.address))
        and: 'a guest with a socket to the port of its door'
            var guest = open(HobnobPeerSecret.random(), RECIPES)
            var door = ((connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Http).base()
            var socket = closedLater(new Socket(door.host, door.port))
            socket.soTimeout = 10_000

        when: 'a browser that comes from there asks for `/cake`'
            var password = door.path.replace('/', '')
            sayAndFinish(socket, "GET ${door.path}cake HTTP/1.1\r\nHost: door\r\nReferer: ${referer.replace('PASSWORD', password)}\r\n\r\n")

        then: 'the server sees where it came from, but not the password'
            readAll(socket) == "GET /cake HTTP/1.1\r\nHost: door\r\nReferer: $seen\r\n\r\n"

        where:
            referer                         || seen
            'http://door/PASSWORD/soup'     || 'http://door/soup'
            'http://door/PASSWORD/'         || 'http://door/'
            'http://door/PASSWORD'          || 'http://door/'
            'http://door/PASSWORD?salt=yes' || 'http://door/?salt=yes'
            'http://other/?from=PASSWORD'   || 'http://other/?from='
    }

    @Rollup
    def 'A request that is unusual but allowed gets through: #what'() {
        reportInfo """
            Not every client is a browser. Some were written long ago, or by hand, and use what the standard for HTTP/1.1, RFC 9112, allows but hardly
            anybody does. Whether a web server likes it is up to the web server, so Hobnob passes it on.
        """
        given: 'an app with one socket to the port of the door'
            var socket = closedLater(new Socket(base.host, base.port))
            socket.soTimeout = 10_000

        when: 'it sends such a request, and an ordinary one after it'
            say(socket, request(base.path))
            say(socket, "GET ${base.path}soup HTTP/1.1\r\nHost: door\r\nConnection: close\r\n\r\n")
            readAll(socket)

        then: 'the web server of the host got both'
            recipes.requests == [seen, 'GET /soup']

        where:
            what                                | request                                                                                                 || seen
            'lines that end without `\\r`'      | { "GET ${it}cake HTTP/1.1\nHost: door\n\n" }                                                            || 'GET /cake'
            'empty lines after a request'       | { "GET ${it}cake HTTP/1.1\r\nHost: door\r\n\r\n\r\n\r\n" }                                              || 'GET /cake'
            'a method that few people know'     | { "PROPFIND ${it}cake HTTP/1.1\r\nHost: door\r\n\r\n" }                                                || 'PROPFIND /cake'
            'a body with a length of 0'         | { "POST ${it}cake HTTP/1.1\r\nHost: door\r\nContent-Length: 0\r\n\r\n" }                               || 'POST /cake'
            'a header with 100,000 characters'  | { "GET ${it}cake HTTP/1.1\r\nHost: door\r\nCookie: ${'x' * 100_000}\r\n\r\n" }                         || 'GET /cake'
            'a body in an empty list of chunks' | { "POST ${it}cake HTTP/1.1\r\nHost: door\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n" }              || 'POST /cake'
            'a header without a value'          | { "GET ${it}cake HTTP/1.1\r\nHost: door\r\nX-Odd:\r\n\r\n" }                                       || 'GET /cake'
            'an offer of HTTP/2, with a body'   | { "POST ${it}cake HTTP/1.1\r\nHost: door\r\nUpgrade: h2c\r\nContent-Length: 2\r\n\r\nhi" }             || 'POST /cake: hi'
    }

    @Rollup
    def 'A request that makes no sense ends the socket, so that nobody waits for an answer: #what'() {
        reportInfo """
            When a client says something that is not HTTP, Hobnob cannot know where its next request begins, and whether the password is in there. The same
            goes for a request that says two things about its length, as the web server may believe the other one. So
            Hobnob passes on nothing more, and closes the socket right away. The app sees that something is wrong with its request.
        """
        given: 'an app with one socket to the port of the door'
            var socket = closedLater(new Socket(base.host, base.port))
            socket.soTimeout = 10_000

        when: 'it sends such a request, and reads until the socket is over'
            say(socket, request(base.path))
            var heard = readUntilItEnds(socket)

        then: 'there was no page'
            !heard.contains('Beat the eggs.')

        where:
            what                                   | request
            'a length that is not a number'        | { "POST ${it}cake HTTP/1.1\r\nHost: door\r\nContent-Length: many\r\n\r\n" }
            'a length below zero'                  | { "POST ${it}cake HTTP/1.1\r\nHost: door\r\nContent-Length: -1\r\n\r\n" }
            'a chunk whose length is not a number' | { "POST ${it}cake HTTP/1.1\r\nHost: door\r\nTransfer-Encoding: chunked\r\n\r\nmany\r\n" }
            'two lengths that differ'              | { "POST ${it}cake HTTP/1.1\r\nHost: door\r\nContent-Length: 2\r\nContent-Length: 3\r\n\r\nhi!" }
            'both a length and chunks'             | { "POST ${it}cake HTTP/1.1\r\nHost: door\r\nContent-Length: 5\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n" }
            'a body that is compressed on the way' | { "POST ${it}cake HTTP/1.1\r\nHost: door\r\nTransfer-Encoding: gzip, chunked\r\n\r\n0\r\n\r\n" }
            'a header that goes on in a new line'  | { "GET ${it}cake HTTP/1.1\r\nHost: door\r\nCookie: a\r\n b\r\n\r\n" }
            'no version'                           | { "GET ${it}cake\r\n\r\n" }
            'no path'                              | { 'GET\r\n\r\n' }
            'no method'                            | { " ${it}cake HTTP/1.1\r\n\r\n" }
            'a header of more than a megabyte'     | { "GET ${it}cake HTTP/1.1\r\nCookie: ${'x' * 1_100_000}\r\n\r\n" }
            'headers without an end'               | { "GET ${it}cake HTTP/1.1\r\n" + "Cookie: ${'x' * 1_000}\r\n" * 1_100 }
    }

    @Rollup
    def 'The host never hears of a request that says two things about its length: #what'() {
        reportInfo """
            Two programs that disagree about where a request ends can be tricked: what one of them takes for the end of the first request is for the other
            the beginning of a second one, which nobody has checked. This is known as "request smuggling". So Hobnob does not leave it to the web server to find that out.
        """
        given: 'a host with a server that writes down every byte'
            var heard = new ByteArrayOutputStream()
            var server = closedLater(new TcpServer({ Socket guest -> guest.inputStream.transferTo(heard) }))
            var host = open(HobnobPeerSecret.random(), RECIPES)
            startHosting(host, HobnobListeners.at(server.address))
        and: 'an app with a socket to the port of its door'
            var door = ((connect(open(HobnobPeerSecret.random(), RECIPES), host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Http).base()
            var socket = closedLater(new Socket(door.host, door.port))
            socket.soTimeout = 10_000

        when: 'it sends such a request'
            say(socket, "POST ${door.path}cake HTTP/1.1\r\nHost: door\r\n" + headers + '\r\n0\r\n\r\n')
            readUntilItEnds(socket)

        then: 'the socket is over, and the server has heard nothing'
            heard.size() == 0

        where:
            what                                          | headers
            'two lengths'                                 | 'Content-Length: 5\r\nContent-Length: 0\r\n'
            'a length, and then chunks'                   | 'Content-Length: 5\r\nTransfer-Encoding: chunked\r\n'
            'chunks, and then a length'                   | 'Transfer-Encoding: chunked\r\nContent-Length: 5\r\n'
            'a coding that Hobnob does not know'          | 'Transfer-Encoding: gzip, chunked\r\n'
            'a length in a header that goes on elsewhere' | 'X-Note: a\r\n Content-Length: 5\r\n'
    }

    def 'A client that finishes in the middle of a request gets no page for it'() {
        reportInfo """
            An app is closed while it sends a photo. The web server of the host must not take the half of it for all of it. It hears that the
            socket is over before the length that was announced is reached, as with any other client.
        """
        given: 'an app with one socket to the port of the door'
            var socket = closedLater(new Socket(base.host, base.port))
            socket.soTimeout = 10_000

        when: 'it announces a body of 100 bytes, sends 9 of them, and finishes'
            sayAndFinish(socket, "POST ${base.path}cake HTTP/1.1\r\nHost: door\r\nContent-Length: 100\r\n\r\nhalf of a")

        then: 'the socket ends, and the web server has not taken this for a request'
            !readUntilItEnds(socket).contains('Beat the eggs.')
            recipes.requests.empty
    }

    @Rollup
    def 'A web server that refuses a large file gets its answer through, before it has read the file, and then #goesOn'() {
        reportInfo """
            Somebody uploads a film to a server that takes no more than a megabyte. The server says so after it has read the headers, and does not
            wait for the rest. The app is still sending at that moment. It should get to see the answer, and not only that its socket
            is over, or the person would never know what was wrong.
        """
        given: 'a host with a server that answers as soon as a request begins'
            var server = closedLater(new TcpServer({ Socket socket ->
                socket.inputStream.read(new byte[1000])
                sayAndFinish(socket, 'HTTP/1.1 413 Content Too Large\r\nContent-Length: 0\r\nConnection: close\r\n\r\n')
                if (goesOn == 'reads the rest') socket.inputStream.transferTo(OutputStream.nullOutputStream())
            }))
            var host = open(HobnobPeerSecret.random(), RECIPES)
            startHosting(host, HobnobListeners.at(server.address))
            var guest = open(HobnobPeerSecret.random(), RECIPES)
            var door = ((connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Http).base()

        when: 'an app sends a file of 20 megabytes on each of 10 sockets, and reads the answers at the same time'
            var answers = (1..10).collect {
                var socket = closedLater(new Socket(door.host, door.port))
                socket.soTimeout = 10_000
                Thread.ofVirtual().start {
                    try {
                        say(socket, "POST ${door.path}films HTTP/1.1\r\nHost: door\r\nContent-Length: 20000000\r\n\r\n")
                        2_000.times { socket.outputStream.write(new byte[10_000]) }
                    } catch (IOException ignored) { /* The server took no more. */ }
                }
                return new String(socket.inputStream.readNBytes(12), 'UTF-8')
            }

        then: 'it gets the answer on each'
            answers == ['HTTP/1.1 413'] * 10

        where:
            goesOn << ['reads the rest', 'closes the socket']
    }

    def 'A client may wait for the web server before it sends a large body'() {
        reportInfo """
            With the header `Expect: 100-continue`, a client asks whether its body is welcome before it sends it. So the headers have to
            get to the web server at once, and its word that the client may go on has to come back, while the request is not complete yet.
        """
        given: 'a client that does this'
            var client = closedLater(HttpClient.newHttpClient())
            var request = HttpRequest.newBuilder(base.resolve('soup')).expectContinue(true)
                    .POST(HttpRequest.BodyPublishers.ofString('More salt!')).timeout(Duration.ofSeconds(10)).build()

        when: 'it sends a comment'
            var answer = client.send(request, HttpResponse.BodyHandlers.ofString())

        then: 'the web server got the comment, and answered'
            answer.body() == 'Boil the water first.'
            recipes.requests == ['POST /soup: More salt!']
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

    @Rollup
    def 'After a request for WebSocket, both sides send whatever they like, such as #what'() {
        reportInfo """
            WebSocket begins as an HTTP request with the header `Upgrade: websocket`. Once the server agreed, the two send
            messages in a form that is not HTTP any more. From this request on, Hobnob passes on everything as it is, also
            what looks like another request. The server here agrees, and then sends back every byte.
        """
        given: 'a host with a server that agrees to every request to change the protocol, and then echoes'
            var echo = closedLater(new TcpServer({ Socket socket ->
                var input = socket.inputStream
                var head = new StringBuilder()
                while (!head.toString().endsWith('\r\n\r\n')) head.append(input.read() as char)
                say(socket, 'HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n')
                input.transferTo(socket.outputStream)
            }))
            var host = open(HobnobPeerSecret.random(), RECIPES)
            startHosting(host, HobnobListeners.at(echo.address))
        and: 'a guest that is connected to it'
            var guest = open(HobnobPeerSecret.random(), RECIPES)
            var door = (connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Http
            var socket = closedLater(new Socket(door.base().host, door.base().port))
            socket.soTimeout = 10_000

        when: 'its app asks for WebSocket, and then sends bytes that are no HTTP'
            say(socket, "GET ${door.base().path}talk HTTP/1.1\r\nHost: door\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n\r\n")
            sayAndFinish(socket, message)

        then: 'they come back unchanged after the answer of the server'
            readAll(socket).endsWith('Connection: Upgrade\r\n\r\n' + message)

        where:
            what                                     | message
            'bytes that are no letters'              | '\u0001\u0002 not a request\r\n\r\n GET /'
            'a request for another path'             | 'GET /soup HTTP/1.1\r\n\r\n'
            'more capital letters than a method has' | 'A' * 100
            'a single letter'                        | 'G'
            'nothing'                                | ''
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
