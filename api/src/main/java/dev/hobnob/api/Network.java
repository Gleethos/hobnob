package dev.hobnob.api;

import sprouts.ValueSet;

import java.nio.file.Path;

/// The world in which peers look for each other. Both have to be in the same one.
///
/// It is a value so that an app can be tried out in a world that is smaller, or worse, than the real
/// one: without the internet, or with a way that does not work.
public sealed interface Network {

    /// Something that gets in the way in a [Network], for trying out how an app copes with it.
    enum Obstacle {
        /// The [fast way][Way#FAST] does not work for this peer: nothing it sends there arrives, and nobody finds it there.
        FAST_WAY_BLOCKED,
        /// The [slow way][Way#SLOW] does not work for this peer: nothing it sends there arrives, and nobody finds it there.
        SLOW_WAY_BLOCKED
    }

    /// The real world: peers find each other wherever they are.
    record Internet(ValueSet<Obstacle> obstacles) implements Network {
        @Override public Network with(Obstacle obstacle) { return new Internet(obstacles.add(obstacle)); }
    }

    /// A world on this device alone, for tests and for trying things out. Nothing leaves the device.
    ///
    /// The connections in it are real, and encrypted like all others. But the slow way is only played by a
    /// stand-in here, which is as fast as the fast one, and needs no [program][Settings#slowWayProgram()].
    ///
    /// A host leaves a note about how to find it on the notice board, one for each way: a text file whose name
    /// begins with the host's [PeerId], with a local address such as `127.0.0.1:40123` in each line, at which it takes packets of UDP. So a test
    /// can also put something in between, and see that it learns nothing.
    ///
    /// @param noticeBoard a directory, which is made when it is not there. Peers with the same one are in the
    ///                    same world, also when they are different programs
    record ThisDevice(Path noticeBoard, ValueSet<Obstacle> obstacles) implements Network {
        @Override public Network with(Obstacle obstacle) { return new ThisDevice(noticeBoard, obstacles.add(obstacle)); }
    }

    /// [Internet], with no obstacles but the real ones.
    static Network internet() { return new Internet(ValueSet.of(Obstacle.class)); }

    /// [ThisDevice], with no obstacles.
    static Network onThisDevice(Path noticeBoard) { return new ThisDevice(noticeBoard, ValueSet.of(Obstacle.class)); }

    /// What gets in the way.
    ValueSet<Obstacle> obstacles();

    /// The same world, with one more obstacle for the peer that uses it.
    Network with(Obstacle obstacle);
}
