package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@NullMarked
class AttachTest {

    private static final String ATTACH = "org.eclipse.jdt.launching.socketAttachConnector";
    private static final String LISTEN = "org.eclipse.jdt.launching.socketListenConnector";

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', nullValues = "-", textBlock = """
        # case                          | connector | host           | allowed
        localhost                       | ATTACH    | localhost      | true
        the IPv4 loopback address       | ATTACH    | 127.0.0.1      | true
        a host with spaces around it    | ATTACH    | ' localhost '  | true
        another host                    | ATTACH    | example.org    | false
        another address                 | ATTACH    | 192.168.1.20   | false
        no host                         | ATTACH    | -              | false
        a listening connector           | LISTEN    | localhost      | false
        """)
    void shouldAllowOnlyAnAttachToThisMachine(String name, //
                                              String connector,
                                              @Nullable String host,
                                              boolean allowed) {
        // ARRANGE
        String id = connector.equals("ATTACH") ? ATTACH : LISTEN;

        // ACT
        String refusal = Attach.refusal("Remote", id, host);

        // ASSERT
        assertEquals(allowed, refusal == null, String.valueOf(refusal));
    }
}
