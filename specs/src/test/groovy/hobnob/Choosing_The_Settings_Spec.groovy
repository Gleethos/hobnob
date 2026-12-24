package hobnob

import dev.hobnob.api.Identity
import dev.hobnob.api.Network
import dev.hobnob.api.Network.Obstacle
import dev.hobnob.api.Patience
import dev.hobnob.api.Protocol
import dev.hobnob.api.Settings
import spock.lang.Narrative
import spock.lang.Rollup
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.Title

import java.nio.file.Path
import java.time.Duration

@Title('Choosing the settings')
@Narrative('''
An app opens its Hobnob with settings: who it is, what it speaks, and where to look for others. Two of them every app has to choose,
its identity and its protocol. The others have values that suit most apps, and which an app can replace one by one.
''')
@Subject([Settings, Patience, Protocol, Network])
class Choosing_The_Settings_Spec extends Specification {

    def 'An app only has to say who it is and what it speaks'() {
        reportInfo """
            The identity decides under which peer id others find this app, and the protocol which apps it understands. On the
            internet, most apps add the program for the slow way with `withSlowWayProgram`: without it there are networks from which they
            get nowhere.
        """
        given: 'an identity and a protocol'
            var identity = Identity.random()
            var protocol = Protocol.bytes('chess/1')

        when: 'an app makes settings from the two'
            var settings = Settings.of(identity, protocol)

        then: 'they are for the internet without obstacles, with the usual patience, and without a program for the slow way'
            settings.identity() == identity
            settings.protocol() == protocol
            settings.network() == Network.internet()
            settings.network().obstacles().empty
            settings.patience() == new Patience(Duration.ofSeconds(3), Duration.ofSeconds(45))
            settings.slowWayProgram().empty
    }

    def 'Each setting can be replaced on its own'() {
        given: 'the settings of an app'
            var settings = Settings.of(Identity.random(), Protocol.bytes('chess/1'))
            var patience = new Patience(Duration.ofSeconds(1), Duration.ofMinutes(2))
            var network = Network.onThisDevice(Path.of('/tmp/board'))
            var program = Path.of('/opt/chess/slow-way/tor')

        when: 'the app replaces all that can be replaced, one after the other'
            var others = settings.withPatience(patience).withNetwork(network).withSlowWayProgram(program)

        then: 'the new settings have all of them, and what was not replaced'
            others == new Settings(settings.identity(), settings.protocol(), network, patience, Optional.of(program))

        and: 'the settings from before are still the same'
            settings == Settings.of(settings.identity(), settings.protocol())
    }

    @Rollup
    def 'An obstacle makes a network worse for one peer, to see how an app copes with that'() {
        reportInfo """
            A developer wants to see what an app shows in a hotel whose network blocks the fast way, without going there. With an
            obstacle in the network of its settings, the app behaves as it would in the hotel. Adding an obstacle makes another
            network, and leaves the one it was added to as it is.
        """
        given: 'a network, which is the #world'

        when: 'an app adds the same obstacle twice, and then another one'
            var once = network.with(Obstacle.FAST_WAY_BLOCKED)
            var twice = once.with(Obstacle.FAST_WAY_BLOCKED)
            var both = twice.with(Obstacle.SLOW_WAY_BLOCKED)

        then: 'each network has the obstacles that were added to it'
            network.obstacles().empty
            once.obstacles().toSet() == [Obstacle.FAST_WAY_BLOCKED] as Set
            twice == once
            both.obstacles().toSet() == Obstacle.values() as Set

        where:
            world                 | network
            'internet'            | Network.internet()
            'world on one device' | Network.onThisDevice(Path.of('/tmp/board'))
    }

    @Rollup
    def 'Patience is more than zero, and at most a day'() {
        reportInfo """
            Less patience for the fast way means that somebody in a difficult network waits less until the slow way starts. More patience means that a
            network that is only sluggish still gets the fast way. The usual 3 seconds are enough for most networks, as the fast way answers
            within one if it works at all.
        """
        when: 'an app has a patience of #time for one of the two ways'
            new Patience(time, Duration.ofSeconds(1))

        then: 'it is refused'
            thrown(IllegalArgumentException)

        when: 'it has the same patience for the other one'
            new Patience(Duration.ofSeconds(1), time)

        then: 'that is refused too'
            thrown(IllegalArgumentException)

        where:
            time << [Duration.ZERO, Duration.ofSeconds(-1), Duration.ofDays(1).plusNanos(1)]
    }

    @Rollup
    def 'The name of a protocol has 1 to 100 visible characters'() {
        reportInfo """
            The name is sent to the other peer when the two meet, together with other things. So it has no spaces and no line breaks
            in it, and only characters that are the same everywhere.
        """
        expect: 'that such names are taken'
            Protocol.http('my-recipes/1').name() == 'my-recipes/1'
            Protocol.bytes('x' * 100).name().length() == 100

        when: 'an app chooses another name'
            Protocol.bytes(name)

        then: 'it is refused'
            thrown(IllegalArgumentException)

        where: 'the name is empty, too long, or has a space, a line break or a letter that is not in ASCII'
            name << ['', 'x' * 101, 'my chess', 'chess/1\n', 'schön/1']
    }
}
