package hobnob

import dev.hobnob.api.HobnobCommand
import dev.hobnob.api.HobnobConnection
import dev.hobnob.api.Hobnob
import dev.hobnob.api.HobnobState
import dev.hobnob.api.HobnobHosting
import dev.hobnob.api.HobnobPeerSecret
import dev.hobnob.api.HobnobListeners
import spock.lang.Narrative
import spock.lang.Subject
import spock.lang.Title

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@Title('Following the state')
@Narrative('''
Everything that an app can know about its Hobnob is in one value, its state. The app reads it when it likes, for example each time
it draws its window. A state never changes: when something happens, there is a new one. So an app can keep a state,
compare it with a later one, or hand it to another thread, without caring what Hobnob does in the meantime.

To find out when it is time to look again, an app watches.
''')
@Subject([Hobnob, HobnobState])
class Following_The_State_Spec extends HobnobSpecification {

    def 'A peer that was just opened says who it is, and nothing else'() {
        given: 'the secret of a peer'
            var secret = HobnobPeerSecret.random()

        when: 'an app opens a peer with it'
            var peer = open(secret, CHESS)

        then: 'the state has the peer id. It does not host, and is connected to nobody'
            peer.state().self() == secret.peerId()
            peer.state().hosting() == new HobnobHosting.Off()
            peer.state().connections().empty
            peer.state().connectionTo(HobnobPeerSecret.random().peerId()).empty
    }

    def 'What a command changes at once is in the state right after it'() {
        reportInfo """
            `tell` does not wait for the network, but an app that draws its window right after it should not show the old
            state for a moment. So the state already says that Hobnob is hosting, or that it is connecting.
        """
        given: 'a peer'
            var peer = open(HobnobPeerSecret.random(), CHESS)
            var friend = HobnobPeerSecret.random().peerId()

        when: 'its app tells it to host and to connect'
            peer.tell(new HobnobCommand.StartHosting(HobnobListeners.at(closedLater(TcpServer.silent()).address)))
            var hosting = peer.state().hosting()
            peer.tell(new HobnobCommand.Connect(friend))
            var connection = peer.state().connectionTo(friend)

        then: 'both were in the state right after each command'
            hosting instanceof HobnobHosting.On
            connection.present
    }

    def 'An app that watches is called when something has changed, and finds the new state'() {
        reportInfo """
            The app gives `watch` something to run. It is run without the new state, on purpose: it asks for the
            state when it gets to it, and then always has the newest one. An app with a window would have it draw the window anew.
        """
        given: 'a peer, and an app that notes the hosting it sees each time it is called'
            var peer = open(HobnobPeerSecret.random(), CHESS)
            var seen = new CopyOnWriteArrayList<HobnobHosting>()
            peer.watch { seen << peer.state().hosting() }
            var listeners = HobnobListeners.at(closedLater(TcpServer.silent()).address)

        when: 'the peer starts to host'
            startHosting(peer, listeners)

        then: 'the last thing that the app has seen is what is in the state now'
            soon.eventually { assert !seen.empty && seen.last() == peer.state().hosting() }
    }

    def 'An app that is slow is not called for every change, but it never misses the last one'() {
        reportInfo """
            Drawing a window may take longer than the next change. Hobnob does not wait for that, and does not call the app a second time while
            the first call goes on. When it is done, it is called once more if there was any change in the meantime, however many.
        """
        given: 'a peer, and an app that is held up in its first call'
            var peer = open(HobnobPeerSecret.random(), CHESS)
            var calls = new AtomicInteger()
            var atOnce = new AtomicInteger()
            var mostAtOnce = new AtomicInteger()
            var isInFirstCall = new CountDownLatch(1)
            var goOn = new CountDownLatch(1)
            var lastSeen = new CopyOnWriteArrayList<Integer>()
            peer.watch {
                mostAtOnce.accumulateAndGet(atOnce.incrementAndGet(), Math::max)
                if (calls.incrementAndGet() == 1) {
                    isInFirstCall.countDown()
                    goOn.await(10, TimeUnit.SECONDS)
                }
                lastSeen << peer.state().connections().size()
                atOnce.decrementAndGet()
            }

        when: 'there is one change, and 20 more while the app is in the call for the first one'
            peer.tell(new HobnobCommand.Connect(HobnobPeerSecret.random().peerId()))
            isInFirstCall.await(10, TimeUnit.SECONDS)
            20.times { peer.tell(new HobnobCommand.Connect(HobnobPeerSecret.random().peerId())) }
            soon.eventually { assert peer.state().connections().every { it.second() instanceof HobnobConnection.Unreachable } }

        then: 'the peer went on without waiting for the app'
            calls.get() == 1

        when: 'the call is done'
            goOn.countDown()

        then: 'the app is called once more, sees all 21 connections, and never had two calls at once'
            soon.eventually { assert calls.get() == 2 && atOnce.get() == 0 }
            lastSeen.last() == 21
            mostAtOnce.get() == 1
    }

    def 'An app that does not want to watch any more is not called'() {
        given: 'a peer with two parts of an app that watch it'
            var peer = open(HobnobPeerSecret.random(), CHESS)
            var callsOfFirst = new AtomicInteger()
            var callsOfSecond = new AtomicInteger()
            var first = peer.watch { callsOfFirst.incrementAndGet() }
            peer.watch { callsOfSecond.incrementAndGet() }

        when: 'the first one stops watching, and then something changes'
            first.close()
            peer.tell(new HobnobCommand.Connect(HobnobPeerSecret.random().peerId()))

        then: 'only the second one is called'
            soon.eventually { assert callsOfSecond.get() > 0 }
            callsOfFirst.get() == 0
    }

    def 'Many threads give commands at the same time, and none of them gets lost'() {
        reportInfo """
            The parts of an app run on threads of their own, and none has to know what the others do. Every method of a Hobnob may be called from
            any thread at any time.
        """
        given: 'a peer, and 8 parts of an app, each with 25 friends of its own'
            var peer = open(HobnobPeerSecret.random(), CHESS)
            var friendsOfParts = (1..8).collect { (1..25).collect { HobnobPeerSecret.random().peerId() } }
            var allAtOnce = { Closure<?> what -> friendsOfParts.collect { friends -> Thread.ofVirtual().start { what(friends) } }*.join() }

        when: 'each part tells the peer to connect to its friends, all at the same time'
            allAtOnce { friends -> friends.each { peer.tell(new HobnobCommand.Connect(it)) } }

        then: 'all 200 are in the state'
            peer.state().connections().keySet().toSet() == friendsOfParts.flatten().toSet()

        when: 'each part tells it to disconnect from all but its first friend'
            allAtOnce { friends -> friends.tail().each { peer.tell(new HobnobCommand.Disconnect(it)) } }

        then: 'the 8 first friends are left'
            peer.state().connections().keySet().toSet() == friendsOfParts*.first().toSet()
    }

    def 'An app that watches may do anything with its Hobnob while it is called'() {
        reportInfo """
            The best moment to react to a change is when the app hears of it. It may give a command right there, stop watching, or
            even close its Hobnob, for example a program that only wanted to know whether a host can be reached.
        """
        given: 'an app that stops watching and closes its Hobnob as soon as it sees how the attempt to connect ended'
            var peer = open(HobnobPeerSecret.random(), CHESS)
            var friend = HobnobPeerSecret.random().peerId()
            var isClosed = new CountDownLatch(1)
            Hobnob.Subscription watching
            watching = peer.watch {
                if (peer.state().connectionTo(friend).orElse(null) instanceof HobnobConnection.Unreachable) {
                    watching.close()
                    peer.close()
                    isClosed.countDown()
                }
            }

        when: 'the app tells its peer to connect to somebody who does not host'
            peer.tell(new HobnobCommand.Connect(friend))

        then: 'soon it is closed'
            isClosed.await(10, TimeUnit.SECONDS)
            peer.state().connections().empty
    }

    def 'Whoever watches a Hobnob that is closed is not called, as nothing changes any more'() {
        given: 'a peer that is closed'
            var peer = open(HobnobPeerSecret.random(), CHESS)
            peer.close()

        when: 'a part of its app that does not know this watches it, and gives a command'
            var calls = new AtomicInteger()
            var watching = peer.watch { calls.incrementAndGet() }
            peer.tell(new HobnobCommand.Connect(HobnobPeerSecret.random().peerId()))
            Thread.sleep(200)

        then: 'it was not called, and can stop watching as always'
            calls.get() == 0
            watching.close()
    }

    def 'A mistake in one part of an app that watches does not keep the others from being called'() {
        reportInfo """
            When something that watches throws an exception, that is a mistake in the app. It ends up where Java reports exceptions that
            nobody caught. The connection has nothing to do with it and goes on, and so do the others that watch.
        """
        given: 'a peer that is watched by a part of an app that always fails, and by one that works'
            var peer = open(HobnobPeerSecret.random(), CHESS)
            var callsOfFailing = new AtomicInteger()
            var callsOfWorking = new AtomicInteger()
            var reported = new CopyOnWriteArrayList<Throwable>()
            var reporter = Thread.defaultUncaughtExceptionHandler
            Thread.defaultUncaughtExceptionHandler = { Thread thread, Throwable failed -> reported << failed }
            peer.watch {
                callsOfFailing.incrementAndGet()
                throw new IllegalStateException('a mistake')
            }
            peer.watch { callsOfWorking.incrementAndGet() }

        when: 'something changes, and later something else'
            peer.tell(new HobnobCommand.Connect(HobnobPeerSecret.random().peerId()))
            soon.eventually { assert callsOfWorking.get() > 0 && callsOfFailing.get() > 0 }
            var callsBefore = callsOfFailing.get()
            peer.tell(new HobnobCommand.Connect(HobnobPeerSecret.random().peerId()))

        then: 'both are called again, and the mistake was reported'
            soon.eventually { assert callsOfFailing.get() > callsBefore }
            soon.eventually { assert callsOfWorking.get() > 1 }
            reported.any { it.message == 'a mistake' }

        cleanup:
            Thread.defaultUncaughtExceptionHandler = reporter
    }
}
