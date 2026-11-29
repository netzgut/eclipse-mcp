package net.netzgut.eclipse.mcp.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.ServerController.Status;
import net.netzgut.eclipse.mcp.internal.protocol.Implementation;
import net.netzgut.eclipse.mcp.internal.protocol.McpServer;
import net.netzgut.eclipse.mcp.internal.protocol.ResourceCatalog;
import net.netzgut.eclipse.mcp.internal.settings.Handout;
import net.netzgut.eclipse.mcp.internal.settings.Settings;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.settings.TokenSource;

@NullMarked
class ServerControllerTest {

    private static final String WORKSPACE       = "/Users/me/ws";
    private static final String OTHER_WORKSPACE = "/Users/me/other/ws";

    private final Path             home;
    private final MemoryTokens     tokens = new MemoryTokens();
    private final List<Throwable>  errors = new ArrayList<>();
    private final AtomicInteger    starts = new AtomicInteger();
    private final AtomicInteger    resets = new AtomicInteger();
    private final ServerController controller;

    ServerControllerTest(@TempDir Path home) {
        this.home = home;
        this.controller = new ServerController(this.tokens, home, WORKSPACE, settings -> {
            this.starts.incrementAndGet();
            return new McpServer(new Implementation("test", "1"), null, List::of, ResourceCatalog.NONE);
        }, this.errors::add, this.resets::incrementAndGet);
    }

    @AfterEach
    void stop() {
        this.controller.stop();
        List<Throwable> unexpected = this.errors.stream() //
                                                .filter(e -> e instanceof ServerController.StartFailure == false) //
                                                .toList();
        assertEquals(List.of(), unexpected);
    }

    @Test
    void shouldLogAFailedStart() {
        // ACT
        this.controller.apply(settings(true, "ws", 0));

        // ASSERT
        assertEquals(1, this.errors.size());
        assertInstanceOf(ServerController.StartFailure.class, this.errors.getFirst());
    }

    @Test
    void shouldReportABindAddressThatIsNotOnThisMachine() {
        // ARRANGE
        String before = this.tokens.current;
        Settings settings = new Settings(true,
                                         "ws",
                                         "192.0.2.1",
                                         freePort(),
                                         EnumSet.allOf(Tier.class),
                                         List.of("*"),
                                         List.of(),
                                         List.of(),
                                         false,
                                         false);

        // ACT
        Status status = this.controller.apply(settings);

        // ASSERT
        Status.Failed failed = assertInstanceOf(Status.Failed.class, status);
        assertTrue(failed.message().contains("not an address of this machine"), failed.message());
        assertEquals(before, this.tokens.current);
    }

    @Test
    void shouldKeepRunningWhenOnlyTheOriginsChange() {
        // ARRANGE
        int port = freePort();
        this.controller.apply(settings(true, "ws", port));

        // ACT
        Status status = this.controller.apply(new Settings(true,
                                                           "ws",
                                                           "127.0.0.1",
                                                           port,
                                                           EnumSet.allOf(Tier.class),
                                                           List.of("App*"),
                                                           List.of("http://localhost:6274"),
                                                           List.of(),
                                                           true,
                                                           false));

        // ASSERT
        assertInstanceOf(Status.Running.class, status);
        assertEquals(1, this.starts.get());
    }

    @Test
    void shouldRestartWhenThePortChanges() {
        // ARRANGE
        this.controller.apply(settings(true, "ws", freePort()));

        // ACT
        this.controller.apply(settings(true, "ws", freePort()));

        // ASSERT
        assertEquals(2, this.starts.get());
    }

    @Test
    void shouldSwapTheTokenWithoutARestart() throws TokenSource.TokenException {
        // ARRANGE
        Settings settings = settings(true, "ws", freePort());
        this.controller.apply(settings);

        // ACT
        this.controller.regenerateToken(settings);

        // ASSERT
        assertEquals(1, this.starts.get());
    }

    @Test
    void shouldStayStoppedWhenDisabled() {
        // ACT
        Status status = this.controller.apply(settings(false, "ws", freePort()));

        // ASSERT
        assertInstanceOf(Status.Stopped.class, status);
        assertFalse(Files.exists(Handout.path(this.home, "ws")));
    }

    @Test
    void shouldStartAndWriteTheHandout() throws IOException {
        // ARRANGE
        int port = freePort();

        // ACT
        Status status = this.controller.apply(settings(true, "ws", port));

        // ASSERT
        Status.Running running = assertInstanceOf(Status.Running.class, status);
        assertEquals("http://127.0.0.1:%d/mcp".formatted(port), running.url());
        JsonObject handout = readHandout("ws");
        assertEquals(running.url(), handout.get("url").getAsString());
        assertEquals(this.tokens.current, handout.get("token").getAsString());
        assertEquals(WORKSPACE, handout.get("workspace").getAsString());
    }

    @Test
    void shouldDeleteAnEarlierHandoutWhenThePortIsTaken() throws IOException {
        // ARRANGE
        Path earlier = Handout.path(this.home, "ws");
        Handout.write(earlier, Handout.content("ws", WORKSPACE, "127.0.0.1", 5189, "token-1"));
        try (ServerSocket taken = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {

            // ACT
            this.controller.apply(settings(true, "ws", taken.getLocalPort()));
        }

        // ASSERT
        assertFalse(Files.exists(earlier));
    }

    @Test
    void shouldRegenerateTheTokenWhenThePortIsTaken() throws IOException {
        // ARRANGE
        String before = this.tokens.current;
        try (ServerSocket taken = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {

            // ACT
            this.controller.apply(settings(true, "ws", taken.getLocalPort()));
        }

        // ASSERT
        assertNotEquals(before, this.tokens.current);
    }

    @Test
    void shouldDeleteAnEarlierHandoutOnInvalidSettings() throws IOException {
        // ARRANGE
        Path earlier = Handout.path(this.home, "ws");
        Handout.write(earlier, Handout.content("ws", WORKSPACE, "127.0.0.1", 5189, "token-1"));

        // ACT
        this.controller.apply(settings(true, "ws", 0));

        // ASSERT
        assertFalse(Files.exists(earlier));
    }

    @Test
    void shouldDeleteTheHandoutWhenTheUserStopsTheServer() {
        // ARRANGE
        this.controller.apply(settings(true, "ws", freePort()));

        // ACT
        Status status = this.controller.stopServing();

        // ASSERT
        assertInstanceOf(Status.Stopped.class, status);
        assertFalse(Files.exists(Handout.path(this.home, "ws")));
    }

    @Test
    void shouldKeepTheHandoutWhenEclipseShutsDown() {
        // ARRANGE
        this.controller.apply(settings(true, "ws", freePort()));

        // ACT
        this.controller.stop();

        // ASSERT
        assertTrue(Files.exists(Handout.path(this.home, "ws")));
    }

    @Nested
    class Resets {

        @Test
        void shouldResetWhenTheUserStopsTheServer() {
            // ARRANGE
            controller.apply(settings(true, "ws", freePort()));

            // ACT
            controller.stopServing();

            // ASSERT
            assertEquals(1, resets.get());
        }

        @Test
        void shouldResetWhenTheTokenIsRegenerated() throws TokenSource.TokenException {
            // ARRANGE
            Settings settings = settings(true, "ws", freePort());
            controller.apply(settings);

            // ACT
            controller.regenerateToken(settings);

            // ASSERT
            assertEquals(1, resets.get());
        }

        @Test
        void shouldResetWhenThePortIsTaken() throws IOException {
            // ARRANGE
            try (ServerSocket taken = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {

                // ACT
                controller.apply(settings(true, "ws", taken.getLocalPort()));
            }

            // ASSERT
            assertEquals(1, resets.get());
        }

        @Test
        void shouldNotResetWhenEclipseShutsDown() {
            // ARRANGE
            controller.apply(settings(true, "ws", freePort()));

            // ACT
            controller.stop();

            // ASSERT
            assertEquals(0, resets.get());
        }
    }

    @Test
    void shouldRefuseToStartWhenAnotherWorkspaceOwnsTheLabel() throws IOException {
        // ARRANGE
        Path foreign = Handout.path(this.home, "ws");
        Handout.write(foreign, Handout.content("ws", OTHER_WORKSPACE, "127.0.0.1", 5190, "theirs"));

        // ACT
        Status status = this.controller.apply(settings(true, "ws", freePort()));

        // ASSERT
        Status.Failed failed = assertInstanceOf(Status.Failed.class, status);
        assertTrue(failed.message().contains(OTHER_WORKSPACE), failed.message());
        assertEquals("theirs", readHandout("ws").get("token").getAsString());
    }

    @Test
    void shouldKeepTheHandoutOfAnotherWorkspaceWhenDisabled() throws IOException {
        // ARRANGE
        Path foreign = Handout.path(this.home, "ws");
        Handout.write(foreign, Handout.content("ws", OTHER_WORKSPACE, "127.0.0.1", 5190, "theirs"));

        // ACT
        this.controller.apply(settings(false, "ws", freePort()));

        // ASSERT
        assertTrue(Files.exists(foreign));
    }

    @Test
    void shouldFailWithAMessageWhenThePortIsTaken() throws IOException {
        // ARRANGE
        try (ServerSocket taken = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {

            // ACT
            Status status = this.controller.apply(settings(true, "ws", taken.getLocalPort()));

            // ASSERT
            Status.Failed failed = assertInstanceOf(Status.Failed.class, status);
            assertTrue(failed.message().contains(Integer.toString(taken.getLocalPort())), failed.message());
            assertFalse(Files.exists(Handout.path(this.home, "ws")));
        }
    }

    @Test
    void shouldFailOnInvalidSettings() {
        // ACT
        Status status = this.controller.apply(settings(true, "ws", 0));

        // ASSERT
        assertInstanceOf(Status.Failed.class, status);
    }

    @Test
    void shouldFailWhenTheTokenIsUnavailable() {
        // ARRANGE
        this.tokens.broken = true;

        // ACT
        Status status = this.controller.apply(settings(true, "ws", freePort()));

        // ASSERT
        Status.Failed failed = assertInstanceOf(Status.Failed.class, status);
        assertEquals("storage locked", failed.message());
    }

    @Test
    void shouldDeleteTheHandoutWhenDisabled() {
        // ARRANGE
        int port = freePort();
        this.controller.apply(settings(true, "ws", port));

        // ACT
        Status status = this.controller.apply(settings(false, "ws", port));

        // ASSERT
        assertInstanceOf(Status.Stopped.class, status);
        assertFalse(Files.exists(Handout.path(this.home, "ws")));
    }

    @Test
    void shouldDeleteAHandoutLeftFromAnEarlierSessionWhenDisabled() throws IOException {
        // ARRANGE
        Path stale = Handout.path(this.home, "ws");
        Handout.write(stale, Handout.content("ws", WORKSPACE, "127.0.0.1", 5189, "old"));

        // ACT
        this.controller.apply(settings(false, "ws", freePort()));

        // ASSERT
        assertFalse(Files.exists(stale));
    }

    @Test
    void shouldMoveTheHandoutWhenTheLabelChanges() {
        // ARRANGE
        int port = freePort();
        this.controller.apply(settings(true, "old", port));

        // ACT
        this.controller.apply(settings(true, "new", port));

        // ASSERT
        assertFalse(Files.exists(Handout.path(this.home, "old")));
        assertTrue(Files.exists(Handout.path(this.home, "new")));
    }

    @Test
    void shouldWriteTheNewTokenAfterRegenerate() throws IOException, TokenSource.TokenException {
        // ARRANGE
        Settings settings = settings(true, "ws", freePort());
        this.controller.apply(settings);
        String before = this.tokens.current;

        // ACT
        this.controller.regenerateToken(settings);

        // ASSERT
        String written = readHandout("ws").get("token").getAsString();
        assertFalse(before.equals(written));
        assertEquals(this.tokens.current, written);
    }

    @Test
    void shouldTellListenersAboutEveryStatus() {
        // ARRANGE
        List<Status> seen = new ArrayList<>();
        this.controller.addListener(seen::add);
        int port = freePort();

        // ACT
        this.controller.apply(settings(true, "ws", port));
        this.controller.apply(settings(false, "ws", port));

        // ASSERT
        assertEquals(2, seen.size());
        assertInstanceOf(Status.Running.class, seen.get(0));
        assertInstanceOf(Status.Stopped.class, seen.get(1));
    }

    @ParameterizedTest
    @CsvSource(textBlock = """
        Mac OS X,   true
        Linux,      true
        Windows 11, false
        """)
    void shouldSupportMacOsAndLinuxOnly(String osName, boolean expected) {
        // ACT & ASSERT
        assertEquals(expected, ServerController.isSupported(osName));
    }

    private JsonObject readHandout(String label) throws IOException {
        String json = Files.readString(Handout.path(this.home, label));
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private static Settings settings(boolean enabled, String label, int port) {
        return new Settings(enabled,
                            label,
                            "127.0.0.1",
                            port,
                            EnumSet.allOf(Tier.class),
                            List.of("*"),
                            List.of(),
                            List.of(),
                            false,
                            false);
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
        catch (IOException e) {
            throw new IllegalStateException("No free port", e);
        }
    }

    /// Tokens in memory, numbered so each regenerate gives a new one.
    private static final class MemoryTokens implements TokenSource {

        private int     counter = 1;
        private String  current = "token-1";
        private boolean broken;

        @Override
        public String token() throws TokenException {
            if (this.broken) {
                throw new TokenException("storage locked", new IOException("locked"));
            }
            return this.current;
        }

        @Override
        public String regenerate() {
            this.counter++;
            this.current = "token-" + this.counter;
            return this.current;
        }
    }
}
