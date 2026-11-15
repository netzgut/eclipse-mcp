package net.netzgut.eclipse.mcp.internal.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@NullMarked
class TransportConfigTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        # host                     | canonical
        LOCALHOST                  | localhost
        host.docker.internal       | host.docker.internal
        127.0.0.1                  | 127.0.0.1
        ::1                        | 0:0:0:0:0:0:0:1
        0:0:0:0:0:0:0:1            | 0:0:0:0:0:0:0:1
        2001:DB8::1                | 2001:db8:0:0:0:0:0:1
        """)
    void shouldWriteAHostInComparableForm(String host, String expected) {
        // ACT & ASSERT
        assertEquals(expected, TransportConfig.canonicalHost(host));
    }

    @Test
    void shouldAllowTheBindAddressInEveryNotation() {
        // ACT
        TransportConfig config = TransportConfig.of(InetAddress.ofLiteral("2001:db8::1"), 5189, "t", Set.of());

        // ASSERT
        assertTrue(config.allowedHosts().contains(TransportConfig.canonicalHost("2001:db8::1")));
    }

    @Test
    void shouldAllowEveryInterfaceAddressForAWildcardBind() throws SocketException {
        // ARRANGE
        Set<String> expected = new HashSet<>();
        for (NetworkInterface networkInterface : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            for (InetAddress address : Collections.list(networkInterface.getInetAddresses())) {
                expected.add(TransportConfig.canonicalHost(address.getHostAddress()));
            }
        }

        // ACT
        TransportConfig config = TransportConfig.of(InetAddress.ofLiteral("0.0.0.0"), 5189, "t", Set.of());

        // ASSERT
        assertTrue(config.allowedHosts().containsAll(expected), config.allowedHosts().toString());
    }

    @Test
    void shouldReplaceTokenAndOriginsButKeepTheHosts() {
        // ARRANGE
        TransportConfig config = TransportConfig.of(InetAddress.getLoopbackAddress(), 5189, "old", Set.of());

        // ACT
        TransportConfig changed = config.with("new", Set.of("HTTP://localhost:6274"));

        // ASSERT
        assertEquals("new", changed.token());
        assertEquals(Set.of("http://localhost:6274"), changed.allowedOrigins());
        assertEquals(config.allowedHosts(), changed.allowedHosts());
    }
}
