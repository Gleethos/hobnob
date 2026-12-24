package dev.hobnob.api;

import java.util.regex.Pattern;

/// The language that the apps on both sides speak, by a name that the app's makers choose, such as
/// `my-chess/1`.
///
/// Host and guest need the same protocol to understand each other. A guest with another one is
/// turned away, and to it the host is [HobnobConnection.Unreachable], with [HobnobTrouble.Kind#OTHER_PROTOCOL] as the reason. So an app counts up the number in the name when it changes what it says in a way that
/// older versions of it do not understand. The one exception is [Traffic#HTTP] on the slow way, where
/// nothing tells the host which protocol a guest speaks.
///
/// Hobnob compares the names, and not the kinds of [Traffic]. So two protocols of different kinds need different names.
///
/// @param name    1 to 100 visible ASCII characters without a space
/// @param traffic what kind of language it is
/// @throws IllegalArgumentException when `name` is not such a name
public record HobnobProtocol(String name, Traffic traffic) {

    private static final Pattern NAME = Pattern.compile("[!-~]{1,100}");

    public HobnobProtocol {
        if (!NAME.matcher(name).matches()) throw new IllegalArgumentException("not a protocol's name: " + name);
    }

    /// A protocol in which the guest sends HTTP/1.1 requests, and the host is a web server.
    public static HobnobProtocol http(String name) { return new HobnobProtocol(name, Traffic.HTTP); }

    /// A protocol in which both sides send whatever they like, and either may begin.
    public static HobnobProtocol bytes(String name) { return new HobnobProtocol(name, Traffic.BYTES); }

    /// What kind of language a [HobnobProtocol] is. It decides which [HobnobDoor] a guest gets.
    public enum Traffic { HTTP, BYTES }
}
