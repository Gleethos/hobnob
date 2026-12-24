# How Hobnob works

This is for people who work on Hobnob, who bring its slow way along with an app, or who want to know what they trust.
To use Hobnob you need none of it: the API does not name any of the technologies below, so that each can be replaced.

## The parts

| Module  | What is in it                                                                                      |
|---------|----------------------------------------------------------------------------------------------------|
| `api`   | `dev.hobnob.api`: values, and the one interface `Hobnob`. Apps are written against this.            |
| `core`  | `dev.hobnob.core`: what makes it work. Its one public class is `HobnobCore`, with the method `open`. |
| `specs` | The specifications. They use what an app uses, and nothing else.                                    |

## Who is who

A `HobnobPeerSecret` is an Ed25519 private key of 32 bytes. The `HobnobPeerId` is its public key, written in
Base32: 52 lowercase letters and digits. Because the peer id *is* the key, a guest needs no certificate and no server that
vouches for a host: whoever answers has to prove that it has the secret key that belongs to the peer id.

A guest does not show a host its own peer id. It uses another key for each host, `SHA-256(secret || public key of the host)`,
so two hosts cannot find out that they have the same guest. One host sees the same guest again each time.

## The fast way: Iroh

The [fast way](https://www.iroh.computer) is QUIC between the two devices, with TLS 1.3 and the keys above. Hosts tell public
servers of the Iroh project where they are, under their peer id, and guests ask those. The devices then try to reach each other directly,
through their routers. If that fails, a public relay passes on what they send. The relay sees who talks to
whom and how much, but not what.

The name of the app's `HobnobProtocol` is the ALPN of the connection. A guest with another one is turned away during the handshake.

A host has room for 16 guests on this way. Further ones find no place, and come in on the slow way. When all places are taken,
the host lets go of the guest that has been silent for the longest time, if that is 30 seconds for one that the app's listener has
never answered, or 10 minutes for another. Otherwise nobody has to leave.

The way in is `Ready` once the host is connected to one of the servers through which others find it. Hobnob checks that every 5 seconds.

## The slow way: Tor

The [slow way](https://www.torproject.org) is an onion service. The address of one is derived from an Ed25519 public key, so the same peer
id leads to the host here too, and nobody else can answer under it. Both sides only make outgoing connections,
which look like common TLS from the outside. That gets through many networks which block the fast way.

Tor is a program and not a library. Hobnob starts it with an empty configuration, in a temporary directory of its own,
listening only on this device. It commands it through its control port, with a cookie from that directory. The
program ends when Hobnob is closed, and by itself when the app's process is gone. An app that is killed leaves the temporary
directory behind, which holds nothing of use any more.

- A **host** runs it while it hosts, and has it make an onion service with port 80. If the program ends, it is started again after 10
  seconds. The way in is `Ready` once the program has a connection through the Tor network, and has announced there where guests get to the host.
  Before it ends, the host takes the onion service back, so that guests do not wait for it. The program notices only after minutes when the device
  goes offline, so the state may be wrong for that long.
- A **guest** starts it only once the fast way has failed, and keeps it until Hobnob is closed.

Tor alone would sometimes wait for minutes, although the host is there. Hobnob knows three reasons, and does something about each:

- **The host has started again.** Each time, it can be found at other relays, but Tor remembers the old ones for hours, and these may still say that the
  host is on its way. So Hobnob has Tor forget what it knows (`SIGNAL NEWNYM`) when a guest connects again to a host, and when it has not got there 10, 30 and 70
  seconds after Tor was connected.
- **A relay does not answer.** Tor picks them at random, and waits for one that is silent, also when it is asked again. So every 10 seconds, Hobnob
  asks the same program for another route, next to the ones that are under way, until its patience is over. The first one that arrives is used, also for all further streams. It gets
  another route by logging in to the SOCKS port under another name, as Tor keeps those apart that log in differently.
- **Tor does not get into its network.** When a program makes no progress for 30 seconds before it is connected, Hobnob ends it and starts another one. One that gets on slowly may go on.
  Each time, the next one has twice as long, up to 5 minutes, so that this ends well in a very slow network too.

### Where to get the program

Take the *Tor Expert Bundle* for each platform from <https://www.torproject.org/download/tor/>, check its signature or checksum, put it next to your
app, and give the path of the file `tor` in it to `HobnobSettings.withSlowWayProgram`. The libraries of the bundle have to stay
next to the program. Hobnob's own build does this for its tests: `buildSrc/src/main/kotlin/FetchTor.kt` downloads the
versions in `gradle/tor-bundles.properties` and refuses a file whose checksum is another one.

## From one app to the other

```
guest's app → door → [ way ] → bridge → host's listener
```

**The door** is a server socket on `127.0.0.1` of the guest's device. All programs on a device can connect to such a socket, so the
door has a random password of 144 bits, which only the guest's app knows. The host hears nothing of a socket that does not begin with it. With an
HTTP protocol, the password is the first part of the path. Hobnob takes it out of the path and the headers of each request, where a browser
repeats it as the `Referer`, so neither the host's web server nor its logs see it. For the same reason it leaves out a client's offer to go on with HTTP/2 on the same
socket. A request without the password gets an answer with the status 403, which says what is wrong. With a protocol of bytes, up to 16 sockets of the app can be open at a time, and further ones wait for up to
30 seconds. One on which the app has finished sending counts for as long as the host may still
answer. When the app needs a place for another one, the host has to have said nothing on it for 30 seconds before Hobnob ends it.

HTTP clients keep a socket open after its request was answered, for one that may follow. Hobnob listens to where each answer ends. Then the place, and the stream to the host that goes with it, go to
another socket if one needs them. The app's socket stays open, and its next request gets a new stream, once it is its turn. So with HTTP only the requests that are under way count.
An answer that is still coming, such as a stream of events, and a WebSocket keep their place. A request that finds none in time gets an
answer with the status 503, and the host has not heard of it. An app that has closed its side looks as if it was still waiting, but clients keep their side open, so after a second
without a word from the host, others may have its place. Hobnob takes a socket for used when it does not understand the answers on it, such as those of HTTP/1.0.

When a guest on the fast way leaves a stream before the end, the host gives the app's listener everything that the guest has sent, and then ends its socket to it. A web server that has nothing to say for the moment would otherwise not notice. A listener that takes nothing for 30 seconds is cut off. As with any socket, an app that has to be sure that everything has arrived waits for an answer before it closes.

Sockets that have not said the password yet do not count, and are closed after 5 seconds. Up to 1024 of them can wait. When another one comes, the
one that has waited for the longest time is closed, so that another program cannot keep the app out.

**The bridge** opens a socket to the host's own listener for each stream. For guests of the fast way,
that socket comes from an address such as `127.1.0.1`, a different one for each guest, so a listener can tell them
apart and, for example, lock one out after too many wrong passwords. Somebody who makes a new secret, and so a new peer, for each attempt gets a new address
each time, so this helps against impatience, but not against a password that is short enough to guess. Guests of the slow way are anonymous. They all
come from `127.0.0.1`, and a host can give them a listener of their own.

### What is sent

| Protocol               | Fast way                                             | Slow way                                        |
|------------------|------------------------------------------------------|-------------------------------------------------|
| `HobnobProtocol.http`  | One QUIC stream for each socket, with HTTP/1.1 in it | One Tor stream for each socket, the same in it  |
| `HobnobProtocol.bytes` | The same, with a greeting and frames                 | The same, with a greeting and frames            |

HTTP is sent as it is, so that Natter and oillamp, from which Hobnob was made, understand it in the versions that do not have Hobnob
yet.

With other protocols, each stream begins with the name of the protocol and a line feed, first from the guest and then from the host. A
host learns of a QUIC stream only when something comes through it, and with this it does even when the host's app is the one who speaks
first. On the slow way, this is also how each side finds out whether the other speaks the same protocol: a guest is only `Connected` once the host has
answered. A host waits 15 seconds for the greeting. After it, each direction is a
sequence of frames: two bytes with a length, the higher one first, and then as many bytes. The length zero is the end of
this direction. A stream that ends without it was cut off. Tor needs this too, as it cannot end one direction
alone.

## Finding the way

```mermaid
stateDiagram-v2
    [*] --> Fast: Connect
    Fast: Connecting (fast)
    Slow: Connecting (slow)
    Fast --> Connected: an answer
    Fast --> Slow: none within 3 seconds
    Slow --> Connected: an answer
    Slow --> Unreachable: none within 45 seconds
    Connected --> Lost: the connection breaks (noticed on the slow way when the app uses it)
    Lost --> Fast: Connect
    Unreachable --> Fast: Connect
```

On the internet, the fast way usually answers within a second. The slow way takes 5 to 60 seconds, and longer when the host
has only just begun to host. The times are those of `HobnobPatience.DEFAULT`.

## What an attacker can and cannot do

- **Someone who listens** on the network, or runs a relay, sees that two devices talk, when and how much. They cannot read or
  change anything.
- **Someone who pretends to be the host** fails, as they do not have the secret key.
- **Another program on the guest's device** can connect to the door, but does not get further without the password. A program that can read the memory
  of the app can do whatever the app can.
- **Someone who knows a host's peer id** can connect to it, and take up places for as long as they keep using them. A peer id is an address and not a password: the
  host's app has to decide whom it lets do what, as every server on the internet has to.
- **A web page of the host** that the guest's app shows in a browser can read its own address, and so the password of the door. That gives it nothing it does
  not have: the door leads to its own host.
- **Someone who gets the secret** of a peer *is* that peer from then on. Store it as you would store a password.

## Where it differs from Natter's and oillamp's own code

Hobnob was made from the code of these two, and does the same in the same order with the same times, except for this:

| Before                                                                 | Hobnob                                                                         |
|------------------------------------------------------------------------|--------------------------------------------------------------------------------|
| The guest's HTTP client must not use a socket twice                     | It may, as the password is taken out of every request                           |
| After the fast way failed, up to a second went into closing it          | It is closed in the background while the slow way starts                        |
| A lost connection showed when the next request failed                   | The state says `Lost`: on the fast way as soon as Hobnob notices, on the slow way when the app needs the host and it is gone |
| A 17th socket at the guest's door is closed                             | It waits for up to 30 seconds until there is room. With HTTP, only the requests that are under way count |
| A guest whose protocol the host does not speak tries the slow way too   | It learns at once that this is the reason                                       |
| A guest that opens no stream for 30 seconds, or no *new* one for 10 minutes, is dropped | Only when a new guest needs its place |
| All guests of the fast way share 32 streams                             | Each guest has 32                                                               |
| When the list of guests is full, any of them is forgotten               | The one that was not seen for the longest time                                  |
| A first stream on the slow way that was not used is used however old it is | After 10 seconds a new one is made, as web servers close idle sockets           |
| When Tor waits for a relay that does not answer, or for a host that has started again since, so does everybody | After 10 seconds Hobnob looks for the host afresh, and on another route too. A program that does not get into the network is replaced |
| A host that ends lets its onion service end with the program            | It takes it back before, so that guests learn sooner that it is gone            |
| A way in counts as ready when it is open on the device                  | Only when others can find it. The state says when the fast way loses that connection |
| Failures go to a log                                                    | They are in the state                                                           |

## What is not there yet

- **Connecting again by itself.** An app sees `Lost` or `Unreachable` and decides when to send `Connect` again.
- **Both ways at once.** The slow way only starts when the fast one failed.
- **Proof of who a guest is.** A host can tell guests apart, but gets no peer id of theirs.
- **Datagrams,** for games that would rather lose a message than wait for it.
- **Two devices in the same room without the internet.** They need it to find each other.
- **Android and iOS.** On the desktop, the fast way works on Linux (x64, ARM), macOS (ARM) and Windows (x64).
- **Hosting on macOS.** It does not have the addresses `127.1.x.x` unless somebody adds them.
