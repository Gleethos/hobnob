package dev.hobnob.core;

import dev.hobnob.api.HobnobNetwork;
import dev.hobnob.api.HobnobNetwork.Obstacle;
import dev.hobnob.api.HobnobSettings;

import java.time.Duration;

/// The two ways of one Hobnob. Which technology is behind each is decided here, and nowhere else.
record Transports(Transport fast, Transport slow) implements AutoCloseable {

    static Transports of(HobnobSettings settings, Background background) {
        boolean isFastWayBlocked = settings.network().obstacles().contains(Obstacle.FAST_WAY_BLOCKED);
        boolean isSlowWayBlocked = settings.network().obstacles().contains(Obstacle.SLOW_WAY_BLOCKED);
        Duration patienceForFastWay = settings.patience().fastWay();
        Duration patienceForSlowWay = settings.patience().slowWay();
        return switch (settings.network()) {
            case HobnobNetwork.Internet _ -> new Transports(
                    irohTransport(settings, isFastWayBlocked ? new IrohWorld.Blocked() : new IrohWorld.Internet(),
                            patienceForFastWay, GuestAddresses.oneEach(), background),
                    new TorTransport(settings.secret(), settings.protocol(),
                            new TorProgram(settings.slowWayProgram(), !isSlowWayBlocked), patienceForSlowWay, background));
            // Tor cannot do without the internet, so Iroh plays the slow way too.
            case HobnobNetwork.ThisDevice(var directory, _) -> new Transports(
                    irohTransport(settings, isFastWayBlocked ? new IrohWorld.Blocked() : new IrohWorld.ThisDevice(new NoticeBoard(directory, "fast")),
                            patienceForFastWay, GuestAddresses.oneEach(), background),
                    irohTransport(settings, isSlowWayBlocked ? new IrohWorld.Blocked() : new IrohWorld.ThisDevice(new NoticeBoard(directory, "slow")),
                            patienceForSlowWay, GuestAddresses.allTheSame(), background));
        };
    }

    private static Transport irohTransport(HobnobSettings settings, IrohWorld world, Duration patience, GuestAddresses guestAddresses, Background background) {
        return new IrohTransport(settings.secret(), new IrohEndpoints(world, settings.protocol()), patience, guestAddresses, background);
    }

    @Override public void close() {
        fast.close();
        slow.close();
    }
}
