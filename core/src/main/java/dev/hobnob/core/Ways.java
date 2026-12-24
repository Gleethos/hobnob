package dev.hobnob.core;

import dev.hobnob.api.Network;
import dev.hobnob.api.Network.Obstacle;
import dev.hobnob.api.Settings;

import java.time.Duration;

/// The two ways of one Hobnob. Which technology is behind each is decided here, and nowhere else.
record Ways(Way fast, Way slow) implements AutoCloseable {

    static Ways of(Settings settings, Background background) {
        boolean isFastWayBlocked = settings.network().obstacles().contains(Obstacle.FAST_WAY_BLOCKED);
        boolean isSlowWayBlocked = settings.network().obstacles().contains(Obstacle.SLOW_WAY_BLOCKED);
        Duration patienceForFastWay = settings.patience().fastWay();
        Duration patienceForSlowWay = settings.patience().slowWay();
        return switch (settings.network()) {
            case Network.Internet _ -> new Ways(
                    irohWay(settings, isFastWayBlocked ? new IrohWorld.Blocked() : new IrohWorld.Internet(),
                            patienceForFastWay, GuestAddresses.oneEach(), background),
                    new TorWay(settings.identity(), settings.protocol(),
                            new TorProgram(settings.slowWayProgram(), !isSlowWayBlocked), patienceForSlowWay, background));
            // Tor cannot do without the internet, so Iroh plays the slow way too.
            case Network.ThisDevice(var directory, _) -> new Ways(
                    irohWay(settings, isFastWayBlocked ? new IrohWorld.Blocked() : new IrohWorld.ThisDevice(new NoticeBoard(directory, "fast")),
                            patienceForFastWay, GuestAddresses.oneEach(), background),
                    irohWay(settings, isSlowWayBlocked ? new IrohWorld.Blocked() : new IrohWorld.ThisDevice(new NoticeBoard(directory, "slow")),
                            patienceForSlowWay, GuestAddresses.allTheSame(), background));
        };
    }

    private static Way irohWay(Settings settings, IrohWorld world, Duration patience, GuestAddresses guestAddresses, Background background) {
        return new IrohWay(settings.identity(), new IrohEndpoints(world, settings.protocol()), patience, guestAddresses, background);
    }

    @Override public void close() {
        fast.close();
        slow.close();
    }
}
