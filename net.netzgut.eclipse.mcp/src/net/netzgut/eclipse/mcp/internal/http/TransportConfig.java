package net.netzgut.eclipse.mcp.internal.http;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.time.Duration;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import org.jspecify.annotations.NullMarked;

/// Settings of the HTTP transport.
///
/// @param bindAddress the address the server listens on
/// @param port the TCP port, or 0 for any free port
/// @param token the bearer token every request must carry
/// @param allowedHosts host names accepted in the `Host` header, without port; IP literals in the
///            form of [#canonicalHost], so `::1` and `0:0:0:0:0:0:0:1` are the same host
/// @param allowedOrigins `Origin` values accepted, such as `http://localhost:6274`; a request
///            without `Origin` is always accepted
/// @param keepAliveInterval how often an open event stream gets a comment line; a failed write
///            cancels the request
@NullMarked
public record TransportConfig(InetAddress bindAddress,
                              int port,
                              String token,
                              Set<String> allowedHosts,
                              Set<String> allowedOrigins,
                              Duration keepAliveInterval) {

    /// Host names a local client uses, including the name a devcontainer uses to reach the host.
    public static final Set<String> LOCAL_HOSTS = Set.of("localhost", //
                                                         "127.0.0.1",
                                                         "::1",
                                                         "host.docker.internal");

    public static final Duration DEFAULT_KEEP_ALIVE = Duration.ofSeconds(1);

    public TransportConfig {
        allowedHosts = allowedHosts.stream() //
                                   .map(TransportConfig::canonicalHost) //
                                   .collect(Collectors.toUnmodifiableSet());
        allowedOrigins = Set.copyOf(allowedOrigins);
    }

    /// The standard configuration: the local host names plus the bind address, and the given
    /// origins.
    ///
    /// A wildcard bind address such as `0.0.0.0` allows every address of the machine's network
    /// interfaces as they are at start: a client may reach the server through any of them.
    public static TransportConfig of(InetAddress bindAddress, int port, String token, Set<String> allowedOrigins) {
        Set<String> hosts = new HashSet<>(LOCAL_HOSTS);
        hosts.add(bindAddress.getHostAddress());
        if (bindAddress.isAnyLocalAddress()) {
            hosts.addAll(interfaceAddresses());
        }

        Set<String> origins = allowedOrigins.stream() //
                                            .map(origin -> origin.toLowerCase(Locale.ROOT)) //
                                            .collect(Collectors.toSet());

        return new TransportConfig(bindAddress, //
                                   port,
                                   token,
                                   hosts,
                                   origins,
                                   DEFAULT_KEEP_ALIVE);
    }

    /// A copy with another token and other origins, for a running server whose address stays.
    public TransportConfig with(String newToken, Set<String> newOrigins) {
        Set<String> origins = newOrigins.stream() //
                                        .map(origin -> origin.toLowerCase(Locale.ROOT)) //
                                        .collect(Collectors.toSet());

        return new TransportConfig(this.bindAddress,
                                   this.port,
                                   newToken,
                                   this.allowedHosts,
                                   origins,
                                   this.keepAliveInterval);
    }

    /// A host in comparable form: lower case, an IP literal in Java's full notation without a
    /// scope. `::1` and `0:0:0:0:0:0:0:1` give the same value. A name stays a name.
    static String canonicalHost(String host) {
        String lower = host.toLowerCase(Locale.ROOT);
        if (lower.indexOf(':') < 0 && lower.matches("[0-9.]+") == false) {
            return lower;
        }

        try {
            String address = InetAddress.ofLiteral(lower).getHostAddress();
            int scope = address.indexOf('%');
            if (scope >= 0) {
                address = address.substring(0, scope);
            }

            return address.toLowerCase(Locale.ROOT);
        }
        catch (IllegalArgumentException _) {
            return lower;
        }
    }

    private static Set<String> interfaceAddresses() {
        Set<String> addresses = new HashSet<>();
        try {
            for (NetworkInterface networkInterface : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                for (InetAddress address : Collections.list(networkInterface.getInetAddresses())) {
                    addresses.add(address.getHostAddress());
                }
            }
        }
        catch (SocketException _) {
            // Without the interface list, only the local names and the bind address are allowed
        }

        return addresses;
    }
}
