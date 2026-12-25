![Ada's laptop shows a QR code, Ben's phone scans it, and the two are connected: on the fast way, or on the slow one](docs/images/hobnob.svg)

# Hobnob

> **to hobnob**: to spend time talking with somebody in a friendly way

Hobnob is a Java library that connects two devices, wherever they are, with nothing but a short text that one shows to the
other. There is no server to run, no domain name to buy and no account to make. What the two say to each other
is encrypted from one device to the other, always.

```java
// Ada's app has a server socket on her own device, as any program can have one. She lets others come to it:
var ada = HobnobCore.open(HobnobSettings.of(HobnobPeerSecret.random(), HobnobProtocol.bytes("my-chess/1")));
ada.tell(new HobnobCommand.StartHosting(HobnobListeners.at(new InetSocketAddress("127.0.0.1", 5000))));
String forQrCode = ada.state().self().text(); // such as "lou2olijaglqtf7vtvvnnyf7sk5c5qswoeaih2mc3yvfpeqbadaq"
```

After some seconds, others can find her. Ben may be anywhere:

```java
// Ben's app reads the QR code, and connects:
var ben = HobnobCore.open(HobnobSettings.of(HobnobPeerSecret.random(), HobnobProtocol.bytes("my-chess/1")));
ben.tell(new HobnobCommand.Connect(new HobnobPeerId(fromQrCode)));
```

A moment later, Ben's app has an address on *his own* device, and a socket that it opens there comes out at Ada's server
socket.

## Why

![The usual way takes a server with a domain name, a certificate and a bill. With Hobnob, the two devices talk to each other](docs/images/without-a-server.svg)

Two people sit in the same city, or the same room, and want their computers to talk. Both computers could easily do that.
But the internet has become a place where this takes a third computer in the middle: rented, named, certified, updated and paid
for, or owned by a company that has its own plans with what passes through it. So the small things do not get made: the
game for one evening, the chat for one family, the tool that shows on your phone what runs on your machine at home.

Hobnob is for those. A device makes itself a peer id, shows it to a friend, and that is all the administration there is.

The ideas behind it:

- **It should just connect.** When the network blocks the fast way, Hobnob takes a slow one that was made to get
  through. The app brings a program along for that, and does nothing else about it.
- **Nothing to get wrong.** Encryption cannot be turned off or forgotten. A guest reaches the peer it asked for, or nobody.
- **It stays out of the way.** The apps speak through ordinary sockets, with any protocol and any library. Nothing in the
  API says which technology carries them, so that can change without changing an app.
- **Everything is a value.** What an app gives to Hobnob and gets from it never changes under its hands. One interface with four
  methods is the only thing that does.

## How to use it

Hobnob runs on Java 25 or later. It is not in Maven Central yet. The easiest way is to take [a single jar from its releases](#a-single-jar-for-one-platform-or-for-all).

Or you build it yourself, for which you need a JDK 27. `./gradlew publishToMavenLocal`
puts it into the repository on your own computer, and then a project can use it with Gradle:

```kotlin
repositories { mavenLocal(); mavenCentral() }
dependencies { implementation("dev.hobnob:hobnob-core:0.0.0") }
```

It brings about 30 MB of libraries along, nearly all of it for other platforms than yours. If that is too much, take a single jar.

### A single jar, for one platform or for all

`./gradlew platformJars` packs Hobnob into single jars, in `platforms/build/libs`, each with the native libraries that it needs and no others:

| Task                       | Jar                             | Runs on                                 | Size    |
|----------------------------|---------------------------------|-----------------------------------------|---------|
| `:platforms:linuxX64`      | `hobnob-0.0.0-linux-x64.jar`    | Linux on Intel and AMD                  | 8.1 MB  |
| `:platforms:linuxArm64`    | `hobnob-0.0.0-linux-arm64.jar`  | Linux on ARM                            | 7.7 MB  |
| `:platforms:linux`         | `hobnob-0.0.0-linux.jar`        | Linux on both                           | 14.7 MB |
| `:platforms:windowsX64`    | `hobnob-0.0.0-windows-x64.jar`  | Windows on Intel and AMD                | 6.9 MB  |
| `:platforms:macosArm64`    | `hobnob-0.0.0-macos-arm64.jar`  | macOS on Apple's processors             | 6.6 MB  |
| `:platforms:allPlatforms`  | `hobnob-0.0.0-all-platforms.jar`| all of these                            | 26.0 MB |

Linux needs glibc 2.34 or later, as Ubuntu 22.04, Debian 12, Fedora 35 and all later ones have it. On an older one, or with musl, as in Alpine, only the slow way works.
The program for the slow way is not in it.

The jars of each version are at the [releases](https://github.com/Gleethos/hobnob/releases), and Gradle can fetch them from there. Such a jar takes the place of `hobnob-api`, `hobnob-core`,
`iroh` and `jna`, so an app has none of these next to it. It still needs the ordinary libraries, which many apps have anyway, and which are 3.5 MB otherwise:

```kotlin
repositories {
    mavenCentral()
    exclusiveContent {
        forRepository {
            ivy("https://github.com/Gleethos/hobnob/releases/download") {
                patternLayout { artifact("v[revision]/[module]-[revision]-[classifier].[ext]") }
                metadataSources { artifact() }
            }
        }
        filter { includeModule("dev.hobnob", "hobnob") }
    }
}

dependencies {
    implementation("dev.hobnob:hobnob:0.0.0:linux-x64@jar")
    implementation("io.github.globaltcad:sprouts:2.8.1")
    runtimeOnly("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    runtimeOnly("org.jetbrains.kotlin:kotlin-stdlib:2.2.21")
}
```

### What to know at the start

Java prints warnings when it starts, unless you run it with `--enable-native-access=ALL-UNNAMED`, and your
project has an implementation of [SLF4J](https://www.slf4j.org), such as `slf4j-nop`.

Everything that an app uses is in the package `dev.hobnob.api`, but for `dev.hobnob.core.HobnobCore`, where it begins. There are a few words with one meaning each,
such as *listener*, for the server socket of the host's app, and *door*, for the address that a guest's app gets. The
[description of the package](api/src/main/java/dev/hobnob/api/package-info.java) explains them all.

### One interface

| A `Hobnob` …                 | … does this                                                                       |
|------------------------------|-----------------------------------------------------------------------------------|
| `tell(command)`              | `StartHosting`, `StopHosting`, `Connect` or `Disconnect`. It does not wait.        |
| `state()`                    | says everything there is to know now, as one value                                 |
| `watch(whenChanged)`         | calls you when there is something new in the state, from then on                    |
| `close()`                    | ends all of it, and leaves nothing behind                                          |

It works in the background, and does not keep your program running. A host whose `main` returns is gone.

### Being a host

The state says for each of the two ways whether others can get in. It takes some seconds until they can, so an app shows its QR code when one of them is
ready:

```java
static String describe(HobnobHosting hosting) {
    return switch (hosting) {
        case HobnobHosting.Off _ -> "Nobody can connect to you.";
        case HobnobHosting.On(var _, HobnobReadiness.Ready _, var _) -> "Your friends can connect to you.";
        case HobnobHosting.On(var _, var _, HobnobReadiness.Ready _) -> "Your friends can connect to you, but slowly.";
        case HobnobHosting.On(var _, HobnobReadiness.TryingAgain _, var _) -> "Are you offline? Trying again...";
        case HobnobHosting.On(var _, HobnobReadiness.Unavailable _, HobnobReadiness.Unavailable _) -> "This device cannot host.";
        case HobnobHosting.On _ -> "One moment...";
    };
}
```

### Being a guest

The state has a `HobnobConnection` for each host that the app wants to be connected to. This is how an app can show it to
a person, and what it can do next:

```java
static String describe(HobnobConnection connection) {
    return switch (connection) {
        case HobnobConnection.Connecting(HobnobWay trying) when trying == HobnobWay.FAST -> "Connecting...";
        case HobnobConnection.Connecting _ -> "This network makes it difficult. Trying another way...";
        case HobnobConnection.Connected(HobnobDoor door, HobnobWay way) -> way == HobnobWay.FAST ? "Connected" : "Connected, but slow";
        case HobnobConnection.Unreachable(HobnobTrouble fast, HobnobTrouble slow)
                when Stream.of(fast, slow).anyMatch(trouble -> trouble.kind() == HobnobTrouble.Kind.OTHER_PROTOCOL) ->
                "One of you needs a newer version of this app.";
        case HobnobConnection.Unreachable _ -> "There is nobody. Is the other app open?";
        case HobnobConnection.Lost _ -> "The connection broke off.";
    };
}
```

Here, `host` is the peer id that Ben got from Ada:

```java
ben.watch(() -> ben.state().connectionTo(host).ifPresent(connection -> show(describe(connection)))); // First watch,
ben.tell(new HobnobCommand.Connect(host));                                                           // then connect.
```

Once it is connected, there is a `HobnobDoor`. With `HobnobProtocol.bytes`, it is a `HobnobDoor.Bytes`. The app can have 16 sockets to it open at a time, and a further one waits
for its turn:

```java
static Socket enter(HobnobDoor.Bytes door) throws IOException {
    var socket = new Socket(door.address().getAddress(), door.address().getPort());
    socket.getOutputStream().write(door.greeting()); // A password that keeps out other programs on this device.
    return socket;                                   // From here on, this is a socket to the host's app.
}
```

When the host leaves, its sockets end, and the state says `Lost`. On the slow way, Hobnob only notices that when the app uses the door, and may need most of
a minute to be sure. So while nothing is said, the connection may look fine, although nobody is there any more. An app that may use the slow way gives each
request a timeout, or has both sides say something now and then, and connects again when nothing comes back.

### Speaking HTTP

If the host has a web server, choose `HobnobProtocol.http("my-recipes/1")` on both sides. The door is then a web address for the HTTP client
that you use anyway. WebSocket works too. Links and redirects of the host have to be relative, such as `soup` instead of `/soup`, as the door's address has a path of its own.
The client may keep as many sockets open, and send as many requests at once, as it likes. 16 requests are under way at a time, and the others wait. One that has waited for 30
seconds is answered with the status 503.

```java
static HttpRequest soup(HobnobDoor.Http door) { return HttpRequest.newBuilder(door.base().resolve("soup")).build(); }
```

### Staying the same peer

`HobnobPeerSecret.random()` makes a new peer each time. To be found under the same QR code tomorrow, keep the 32 bytes of
`secret.bytes()` where you would keep a password, and use `HobnobPeerSecret.of(bytes)`.

### Getting through difficult networks

The slow way needs a program that you ship with your app. [How Hobnob works](docs/HOW-IT-WORKS.md#where-to-get-the-program) says where to get
it. Tell Hobnob where it is, and forget about it:

```java
HobnobSettings.of(secret, protocol).withSlowWayProgram(Path.of("/opt/my-chess/slow-way/tor"))
```

### Trying it out without the internet

Both peers can live in a small world on one device, also with obstacles in it. This is how Hobnob's own specifications
work, and yours can, too. The slow way is only played there: it is faster than the real one, and notices sooner when a host has left.

```java
var world = HobnobNetwork.onThisDevice(directory);
var ada = HobnobCore.open(settingsOfAda.withNetwork(world));
var benInAHotel = HobnobCore.open(settingsOfBen.withNetwork(world.with(HobnobNetwork.Obstacle.FAST_WAY_BLOCKED)));
```

## How it works

![Ben's app opens a socket to the door on his own device. Hobnob carries it, encrypted, to the listener on Ada's device](docs/images/through-the-door.svg)

The text that Ada shows is her **peer id**, a public key. It is an address and a proof in one: whoever answers has to show that they
have the secret key that belongs to it, so nobody can pretend to be Ada.

Hobnob first tries the **fast way**, which leads straight from device to device when the networks allow it, and through a relay that cannot read
anything when they do not. Behind it is [Iroh](https://www.iroh.computer). If there is no answer within a few seconds, it tries the
**slow way**, which gets through many networks that block the fast one, but takes its time. Behind that is [Tor](https://www.torproject.org).

You need no server of your own, but Hobnob does need the internet, and the public servers of these two projects, which
help the devices to find each other. They see that two devices talk, but not what they say.

More about this, about what an attacker can and cannot do, and about the limits is in **[How Hobnob works](docs/HOW-IT-WORKS.md)**.

## What to know before you rely on it

- Hobnob is young. Its API may still change, and nobody from outside has examined its security.
- Whoever knows a peer id can connect to it. A host that is not for everybody asks its guests for a password or a token. The
  [specifications](specs/src/test/groovy/hobnob/Hosting_Guests_Spec.groovy) show how.
- When a connection is lost, the app decides whether to connect again.
- It runs on Linux (x64 and ARM), Windows (x64) and macOS (ARM). So far it has been tested on Linux x64 only. On macOS, hosting works only on the slow way
  for now. Android is not supported yet.

## Learn more from the specifications

Hobnob's tests are written to be read. Each one tells what somebody wants to do, why, and what happens, and all of them use Hobnob
as an app does. `./gradlew test` runs them and makes a report, in `specs/build/spock-reports/index.html`. A good order to read them:

**How it feels to use it**

1. [Connecting two devices](specs/src/test/groovy/hobnob/Connecting_Two_Devices_Spec.groovy)
2. [Falling back to the slow way](specs/src/test/groovy/hobnob/Falling_Back_To_The_Slow_Way_Spec.groovy)
3. [Hosting guests](specs/src/test/groovy/hobnob/Hosting_Guests_Spec.groovy)
4. [Following the state](specs/src/test/groovy/hobnob/Following_The_State_Spec.groovy)
5. [Ending a connection, and losing one](specs/src/test/groovy/hobnob/Ending_A_Connection_Spec.groovy)
6. [Being the same peer again](specs/src/test/groovy/hobnob/Being_The_Same_Peer_Again_Spec.groovy)
7. [Speaking HTTP through the door](specs/src/test/groovy/hobnob/Speaking_Http_Through_The_Door_Spec.groovy)
8. [Asking for many pages at once](specs/src/test/groovy/hobnob/Asking_For_Many_Pages_At_Once_Spec.groovy)
9. [Choosing the settings](specs/src/test/groovy/hobnob/Choosing_The_Settings_Spec.groovy)

**What you can rely on**

10. [Keeping strangers out](specs/src/test/groovy/hobnob/Keeping_Strangers_Out_Spec.groovy)
11. [Staying connected in silence](specs/src/test/groovy/hobnob/Staying_Connected_In_Silence_Spec.groovy)
12. [Running for a long time](specs/src/test/groovy/hobnob/Running_For_A_Long_Time_Spec.groovy)
13. [Connecting over the internet](specs/src/test/groovy/hobnob/Connecting_Over_The_Internet_Spec.groovy)
14. [The shape of the code](specs/src/test/groovy/hobnob/The_Shape_Of_The_Code_Spec.groovy)

**The slow way in detail**

15. [Running the program for the slow way](specs/src/test/groovy/hobnob/Running_The_Slow_Ways_Program_Spec.groovy)
16. [Connecting on the slow way](specs/src/test/groovy/hobnob/Connecting_On_The_Slow_Way_Spec.groovy)
17. [Taking time on the slow way](specs/src/test/groovy/hobnob/Taking_Time_On_The_Slow_Way_Spec.groovy)
18. [When the program for the slow way fails](specs/src/test/groovy/hobnob/When_The_Slow_Ways_Program_Fails_Spec.groovy)

## Working on Hobnob

```
./gradlew build                      compiles, checks and runs the specifications, without the internet
./gradlew platformJars               packs single jars, for one platform or for several
./gradlew :specs:internetTest        connects two peers over the real internet, on both ways
./gradlew test coverage -Pcoverage   shows which code the specifications run
```

The first build downloads the program for the slow way, for Linux, and checks that it is the right one. On other systems the few
scenarios that need it are skipped.

## Where it comes from

Hobnob began as the "meeting point" between two projects: Natter, an app to talk to AI agents, and oillamp, which gives
such agents a computer of their own to work on. Both had one half of it. Hobnob is the whole, for everybody.

It stands on the shoulders of [Iroh](https://www.iroh.computer) and [Tor](https://www.torproject.org), and uses
[Sprouts](https://github.com/globaltcad/sprouts) for its collections. It is under the [MIT license](LICENSE).
