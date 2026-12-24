package hobnob

import dev.hobnob.api.HobnobCommand
import dev.hobnob.api.HobnobConnection
import dev.hobnob.api.Hobnob
import dev.hobnob.api.HobnobHosting
import dev.hobnob.api.HobnobPeerSecret
import dev.hobnob.api.HobnobListeners
import dev.hobnob.api.HobnobDoor
import dev.hobnob.api.HobnobNetwork
import dev.hobnob.api.HobnobPeerId
import dev.hobnob.api.HobnobProtocol
import dev.hobnob.api.HobnobReadiness
import dev.hobnob.api.HobnobSettings
import dev.hobnob.api.HobnobWay
import dev.hobnob.core.HobnobCore
import spock.lang.Narrative
import spock.lang.Subject
import spock.lang.Title

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@Title('Connecting two devices')
@Narrative('''
Two people want their devices to talk to each other: to play a game, to chat, or to look at something
that is on the other one's device. Usually this takes a server on the internet that both can reach, with
a domain name, a certificate and somebody who keeps it running.

With Hobnob it takes none of that. One device is the host. It shows its "peer id", a short text that fits
into a QR code. The other device is the guest, and connects to that peer id, wherever the host is. After that,
both apps use ordinary sockets on their own device, and Hobnob carries what goes through them to the
other side, encrypted.

An app gets its Hobnob from `HobnobCore.open`. The first scenario shows every step of that. The others leave
out what is the same each time.

In these scenarios both peers are on one device, in a small world of their own without the internet:
`HobnobNetwork.onThisDevice`. The connections between them are as real, and as encrypted, as over the internet.
''')
@Subject(Hobnob)
class Connecting_Two_Devices_Spec extends HobnobSpecification {

    def 'A guest that knows the peer id of a host opens sockets to a server on the host\'s device'() {
        reportInfo """
            Let's say Ada has a chess program that waits for an opponent on a local port, `127.0.0.1` and some number.
            Only programs on her own device can open a socket to it. Her app tells Hobnob to host, with
            this address as the listener, and shows her `HobnobPeerId` as a QR code.

            Ben's app reads the QR code and tells its own Hobnob to connect. When that worked, its state has a
            `HobnobDoor`: a local address on *Ben's* device. A socket that Ben's app opens to the door comes out at
            Ada's chess program, as if Ben sat at her device.

            So neither app has to know how the two devices found each other. Both speak through
            plain sockets, which every programming language and every library can use.
        """
        given: 'a program on the device of Ada, which answers in uppercase whatever is said to it'
            var chessProgram = closedLater(TcpServer.shouting())
        and: 'the settings of the two apps: the same protocol, and a secret for each'
            var protocol = HobnobProtocol.bytes('chess/1')
            var settingsOfAda = HobnobSettings.of(HobnobPeerSecret.random(), protocol).withNetwork(HobnobNetwork.onThisDevice(noticeBoard))
            var settingsOfBen = HobnobSettings.of(HobnobPeerSecret.random(), protocol).withNetwork(HobnobNetwork.onThisDevice(noticeBoard))

        when: 'the app of Ada opens its Hobnob, and tells it to host and to bring guests to that program'
            var ada = closedLater(HobnobCore.open(settingsOfAda))
            ada.tell(new HobnobCommand.StartHosting(HobnobListeners.at(chessProgram.address)))
        then: 'soon the state says that others can get in'
            soon.eventually { assert (ada.state().hosting() as HobnobHosting.On).fastWay() instanceof HobnobReadiness.Ready }

        when: 'Ada shows her peer id as a QR code, and the app of Ben connects to what it reads there'
            String qrCode = ada.state().self().text()
            var ben = closedLater(HobnobCore.open(settingsOfBen))
            ben.tell(new HobnobCommand.Connect(new HobnobPeerId(qrCode)))
        then: 'soon the state of Ben says that they are connected'
            soon.eventually { assert ben.state().connectionTo(new HobnobPeerId(qrCode)).get() instanceof HobnobConnection.Connected }

        when: 'the app of Ben opens a socket to the door, sends the greeting of the door and then a move'
            var connection = ben.state().connectionTo(new HobnobPeerId(qrCode)).get() as HobnobConnection.Connected
            var door = connection.door() as HobnobDoor.Bytes
            var socket = closedLater(new Socket(door.address().address, door.address().port))
            socket.outputStream.write(door.greeting())
            socket.outputStream.write('pawn to e4'.bytes)
            socket.shutdownOutput()

        then: 'the program of Ada got the move without the greeting, and Ben reads its answer'
            new String(socket.inputStream.readAllBytes()) == 'PAWN TO E4'

        and: 'the connection is on the fast way, so nobody has to wait long for the next move'
            connection.way() == HobnobWay.FAST
    }

    def 'A guest sends ordinary HTTP requests to a web server on the host\'s device'() {
        reportInfo """
            Many apps speak HTTP already, and there is a client for it everywhere. For them, both sides choose a
            protocol made with `HobnobProtocol.http`. The door is then a web address, a `HobnobDoor.Http`. Its
            `base()` takes the place of the host's address: what is `/soup` at the host is `soup` below the base.

            This is how a chat app on a phone can reach a server on a computer at home, for example.
        """
        given: 'Ada has a web server with a recipe on her device, and hosts it'
            var recipes = closedLater(new WebServer('/soup': 'Boil the water first.'))
            var ada = open(HobnobPeerSecret.random(), RECIPES)
            startHosting(ada, HobnobListeners.at(recipes.address))

        when: 'Ben connects, and his app gets the page `soup` below the base of the door'
            var ben = open(HobnobPeerSecret.random(), RECIPES)
            var connection = connect(ben, ada.state().self()) as HobnobConnection.Connected
            var base = (connection.door() as HobnobDoor.Http).base()
            var page = base.resolve('soup').toURL().text

        then: 'it is the page of the web server of Ada, which was asked for `/soup`'
            page == 'Boil the water first.'
            recipes.requests == ['GET /soup']

        when: 'his app sends a comment to the same page'
            var request = base.resolve('soup').toURL().openConnection() as HttpURLConnection
            request.requestMethod = 'POST'
            request.doOutput = true
            request.outputStream.withCloseable { it.write('More salt!'.bytes) }

        then: 'the web server got the comment too'
            request.responseCode == 200
            recipes.requests.last() == 'POST /soup: More salt!'
    }

    def 'Two peers are host and guest of each other at the same time'() {
        reportInfo """
            "Host" and "guest" say who waits and who connects, and nothing about the kind of device.
            In a chat between friends, for example, every app does both: it hosts, so that the friends can write at any time,
            and it is a guest of each friend it writes to. One Hobnob is enough for that.
        """
        given: 'the apps of Ada and Ben both have a program that answers in uppercase, and both host it'
            var ada = open(HobnobPeerSecret.random(), CHESS)
            var ben = open(HobnobPeerSecret.random(), CHESS)
            startHosting(ada, HobnobListeners.at(closedLater(TcpServer.shouting()).address))
            startHosting(ben, HobnobListeners.at(closedLater(TcpServer.shouting()).address))

        when: 'each of the two connects to the other, and says hello through the door'
            var fromAda = enter((connect(ada, ben.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes)
            var fromBen = enter((connect(ben, ada.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes)
            sayAndFinish(fromAda, 'hello ben')
            sayAndFinish(fromBen, 'hello ada')

        then: 'both get their answer'
            readAll(fromAda) == 'HELLO BEN'
            readAll(fromBen) == 'HELLO ADA'
    }

    def 'A peer can be its own guest'() {
        reportInfo """
            Somebody who tries out a chat app has no friend yet who uses it, and writes to their own peer id. The app does not have to treat
            that in any special way.
        """
        given: 'a peer that hosts a program which answers in uppercase'
            var peer = open(HobnobPeerSecret.random(), CHESS)
            startHosting(peer, HobnobListeners.at(closedLater(TcpServer.shouting()).address))

        when: 'it connects to its own peer id, and says something through the door'
            var socket = enter((connect(peer, peer.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes)
            sayAndFinish(socket, 'note to self')

        then: 'it gets the answer'
            readAll(socket) == 'NOTE TO SELF'
    }

    def 'Several guests are connected to one host, and each gets its own answers'() {
        reportInfo """
            A quiz in a living room: one device is the host, its peer id is on the screen as a QR code, and
            everybody scans it. The host's server sees one socket for each socket of a guest, as if the guests were
            programs on its own device.
        """
        given: 'a host with a program that answers in uppercase'
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address))

        when: 'five guests connect, and each says its name'
            var names = ['ada', 'ben', 'cleo', 'dan', 'eva']
            var sockets = names.collect { name ->
                var guest = open(HobnobPeerSecret.random(), CHESS)
                var socket = enter((connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes)
                sayAndFinish(socket, name)
                return socket
            }

        then: 'each of them reads its own name in uppercase'
            sockets.collect { readAll(it) } == ['ADA', 'BEN', 'CLEO', 'DAN', 'EVA']
    }

    def 'The host may speak first, before the guest has said anything'() {
        reportInfo """
            In some protocols the server begins, for example with the rules of the game. This has to work also when the
            guest waits for that and says nothing. It does not go without saying: the technology underneath
            tells a host about a new socket only when something comes through it, so Hobnob itself
            sends something first, which it takes out again on the other side.
        """
        given: 'a program on the device of the host that greets everybody, and then says nothing more'
            var greeter = closedLater(new TcpServer({ Socket socket -> socket.outputStream.write('White begins.'.bytes) }))
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(greeter.address))

        when: 'a guest opens a socket through the door, and only listens'
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var socket = enter((connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes)

        then: 'it reads what the host said'
            readAll(socket) == 'White begins.'
    }

    def 'Both sides talk through one socket for as long as they like, and in any order'() {
        reportInfo """
            A chat keeps one socket open, and sends something whenever somebody has typed it. Each message has to arrive
            at once, and not only when the socket is closed or some buffer is full.
        """
        given: 'a program on the device of the host that answers each line on its own, for as long as lines come'
            var parrot = closedLater(new TcpServer({ Socket socket ->
                socket.inputStream.newReader('UTF-8').eachLine { line -> say(socket, "$line, too\n") }
            }))
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(parrot.address))
        and: 'a guest with one socket through the door'
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var socket = enter((connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes)
            var answers = socket.inputStream.newReader('UTF-8')

        when: 'the guest sends a line and waits for the answer, three times'
            var heard = ['good morning', 'nice to see you', 'good night'].collect { line ->
                say(socket, line + '\n')
                return answers.readLine()
            }

        then: 'each answer came before the next line was sent'
            heard == ['good morning, too', 'nice to see you, too', 'good night, too']
    }

    def 'The server may finish first, and still hear what the guest has to say'() {
        reportInfo """
            Finishing means "I have said everything", and not "I am leaving". Each side does it when it is ready, with `shutdownOutput()`.
            Here the server of the host asks a question and finishes, and then waits for the answer.
        """
        given: 'a server that asks a question, finishes, and then listens'
            var heard = new LinkedBlockingQueue<String>()
            var server = closedLater(new TcpServer({ Socket socket ->
                sayAndFinish(socket, 'Your name?')
                heard << readAll(socket)
            }))
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(server.address))

        when: 'a guest reads until the server has finished, and only then says something, 100 times'
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var door = (connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes
            var talks = (1..100).collect {
                enter(door).withCloseable { socket ->
                    var question = readAll(socket)
                    sayAndFinish(socket, 'Ben')
                    return [question, heard.poll(10, TimeUnit.SECONDS)]
                }
            }

        then: 'both understood each other each time'
            talks == [['Your name?', 'Ben']] * 100
    }

    def 'The last words of a guest arrive, also when it leaves while the server is still talking'() {
        reportInfo """
            Somebody types "save and quit" while the server is still sending the map of the game. The app of the guest closes its socket at once and does not read
            the rest. The server must hear that, or the game is not saved.
        """
        given: 'a server that sends 3 megabytes to everybody, and listens at the same time'
            var heard = new LinkedBlockingQueue<String>()
            var server = closedLater(new TcpServer({ Socket socket ->
                Thread.ofVirtual().start {
                    try { 300.times { socket.outputStream.write(new byte[10_000]) } } catch (IOException ignored) { /* The guest has left. */ }
                }
                heard << new BufferedReader(new InputStreamReader(socket.inputStream)).readLine()
            }))
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(server.address))
            var door = (connect(open(HobnobPeerSecret.random(), CHESS), host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes

        when: 'a guest hears only the beginning, says its last words and leaves, 500 times'
            var words = (1..500).collect {
                enter(door).withCloseable { socket ->
                    socket.inputStream.readNBytes(1000)
                    say(socket, 'save and quit\n')
                }
                return heard.poll(10, TimeUnit.SECONDS)
            }

        then: 'the server heard them each time'
            words == ['save and quit'] * 500
    }

    def 'A socket from which nobody reads does not hold up the others, and loses nothing'() {
        reportInfo """
            A phone downloads 15 films and pauses all of them. The server of the host cannot send any more on these sockets, as
            on any socket from which nobody reads. The 16th socket, on which somebody chats, goes on as if nothing was. When the first film is played
            again, the rest of it comes, and not a byte is missing.
        """
        given: 'a host with a server that sends 20 megabytes to whoever says "film", and otherwise repeats what was said'
            byte[] film = new byte[20 * 1024 * 1024]
            new Random(7).nextBytes(film)
            var server = closedLater(new TcpServer({ Socket socket ->
                var wish = socket.inputStream.newReader('UTF-8').readLine()
                socket.outputStream.write(wish == 'film' ? film : wish.bytes)
            }))
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(server.address))
        and: 'a guest that wants the film on 15 sockets, and reads the first bytes on each and then no more'
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var door = (connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes
            var paused = (1..15).collect { enter(door) }
            paused.each { say(it, 'film\n') }
            var beginnings = paused.collect { it.inputStream.readNBytes(1000) }

        when: 'it says something on another socket'
            var chat = enter(door)
            say(chat, 'still there?\n')

        then: 'it gets its answer'
            readAll(chat) == 'still there?'

        when: 'it goes on with the first film'
            var watched = new ByteArrayOutputStream()
            watched.write(beginnings.first())
            paused.first().inputStream.transferTo(watched)
            var isComplete = Arrays.equals(watched.toByteArray(), film)

        then: 'the film is complete'
            isComplete
    }

    def 'A large file arrives complete and unchanged, in both directions at once'() {
        reportInfo """
            Hobnob does not look at the bytes it carries, and does not hold them all in memory. Here a guest sends 8 megabytes of
            random bytes, and the host sends them back while they are still coming in.
        """
        given: 'a program on the device of the host that sends back every byte as it comes'
            var echo = closedLater(new TcpServer({ Socket socket -> socket.inputStream.transferTo(socket.outputStream) }))
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(echo.address))
        and: 'a guest that is connected, and 8 megabytes of random bytes'
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var socket = enter((connect(guest, host.state().self()) as HobnobConnection.Connected).door() as HobnobDoor.Bytes)
            byte[] file = new byte[8 * 1024 * 1024]
            new Random(42).nextBytes(file)

        when: 'the guest sends all of them, and reads at the same time'
            Thread.ofVirtual().start {
                socket.outputStream.write(file)
                socket.shutdownOutput()
            }
            byte[] back = socket.inputStream.readAllBytes()

        then: 'the same bytes came back'
            Arrays.equals(back, file)
    }

    def 'Telling a peer twice to connect to the same host makes one connection'() {
        reportInfo """
            Several parts of an app may need the same host at the same time, and none of them knows about the others. Each just
            says so. While there is a connection, or one is being made, `HobnobCommand.Connect` changes nothing.
        """
        given: 'a host, and a guest that is connected to it'
            var host = open(HobnobPeerSecret.random(), CHESS)
            startHosting(host, HobnobListeners.at(closedLater(TcpServer.shouting()).address))
            var guest = open(HobnobPeerSecret.random(), CHESS)
            var before = connect(guest, host.state().self())

        when: 'the app tells the guest to connect again'
            guest.tell(new HobnobCommand.Connect(host.state().self()))

        then: 'the connection is still the same one, with the same door'
            guest.state().connectionTo(host.state().self()).get() == before
            guest.state().connections().size() == 1
    }
}
