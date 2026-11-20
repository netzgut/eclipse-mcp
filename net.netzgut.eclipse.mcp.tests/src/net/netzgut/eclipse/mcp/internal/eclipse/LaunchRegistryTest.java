package net.netzgut.eclipse.mcp.internal.eclipse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Set;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationType;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.Launch;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import net.netzgut.eclipse.mcp.internal.eclipse.debug.RunOptions;

/// Uses bare launches without a configuration, added to the real launch manager.
@NullMarked
class LaunchRegistryTest {

    private final ILaunchManager manager  = DebugPlugin.getDefault().getLaunchManager();
    private final LaunchRegistry registry = LaunchRegistry.start(this.manager);

    @AfterEach
    void stop() {
        this.registry.stop();
        for (ILaunch launch : this.manager.getLaunches()) {
            this.manager.removeLaunch(launch);
        }
    }

    @Test
    void shouldGiveANewLaunchAnIdAsTheUsers() {
        // ARRANGE
        ILaunch launch = new Launch(null, ILaunchManager.RUN_MODE, null);

        // ACT
        this.manager.addLaunch(launch);

        // ASSERT
        LaunchRegistry.Entry entry = findEntry(launch);
        assertEquals(LaunchRegistry.Origin.USER, entry.origin());
    }

    @Test
    void shouldKeepTheIdWhenMarkedAsTheAgents() {
        // ARRANGE
        ILaunch launch = new Launch(null, ILaunchManager.RUN_MODE, null);
        this.manager.addLaunch(launch);
        String id = findEntry(launch).id();

        // ACT
        this.registry.markAgent(launch);

        // ASSERT
        LaunchRegistry.Entry entry = findEntry(launch);
        assertEquals(id, entry.id());
        assertEquals(LaunchRegistry.Origin.AGENT, entry.origin());
    }

    @Test
    void shouldGiveEveryLaunchItsOwnId() {
        // ARRANGE
        ILaunch first = new Launch(null, ILaunchManager.RUN_MODE, null);
        ILaunch second = new Launch(null, ILaunchManager.DEBUG_MODE, null);

        // ACT
        this.manager.addLaunch(first);
        this.manager.addLaunch(second);

        // ASSERT
        assertNotEquals(findEntry(first).id(), findEntry(second).id());
    }

    @Test
    void shouldForgetARemovedLaunch() {
        // ARRANGE
        ILaunch launch = new Launch(null, ILaunchManager.RUN_MODE, null);
        this.manager.addLaunch(launch);
        String id = findEntry(launch).id();

        // ACT
        this.manager.removeLaunch(launch);

        // ASSERT
        assertNull(this.registry.find(id));
    }

    @Test
    void shouldNotRegisterARemovedLaunchAgainWhenMarked() {
        // ARRANGE
        ILaunch launch = new Launch(null, ILaunchManager.RUN_MODE, null);
        this.manager.addLaunch(launch);
        this.manager.removeLaunch(launch);

        // ACT
        LaunchRegistry.Entry marked = this.registry.markAgent(launch);

        // ASSERT
        assertTrue(marked.removed());
        assertEquals(LaunchRegistry.Origin.AGENT, marked.origin());
        assertEquals(1, this.registry.entries().stream().filter(entry -> entry.launch() == launch).count());
        assertTrue(findEntry(launch).removed());
    }

    @Test
    void shouldKeepAnUnknownRemovedLaunchAsRemovedWhenMarked() {
        // ARRANGE
        ILaunch launch = new Launch(null, ILaunchManager.RUN_MODE, null);

        // ACT
        LaunchRegistry.Entry marked = this.registry.markAgent(launch);

        // ASSERT
        assertTrue(marked.removed());
        assertEquals(marked.id(), findEntry(launch).id());
    }

    private LaunchRegistry.Entry findEntry(ILaunch launch) {
        LaunchRegistry.Entry found = null;
        for (LaunchRegistry.Entry entry : this.registry.entries()) {
            if (entry.launch() == launch) {
                found = entry;
            }
        }
        assertNotNull(found, "The launch is not registered");
        return found;
    }

    @Nested
    class RemovedAgentLaunches {

        private final MovableClock   clock = new MovableClock();
        private final LaunchRegistry kept  = LaunchRegistry.start(LaunchRegistryTest.this.manager, this.clock);

        @AfterEach
        void stopKept() {
            this.kept.stop();
        }

        @Test
        void shouldKeepTheConsoleOfARemovedAgentLaunch() {
            // ARRANGE
            String id = removedAgentLaunch("last words");

            // ACT
            LaunchRegistry.Entry entry = this.kept.find(id);

            // ASSERT
            assertNotNull(entry);
            assertTrue(entry.removed());
            assertEquals("last words", entry.console().read(null, 10).text());
        }

        @Test
        void shouldDropItAfterTheRetentionTime() {
            // ARRANGE
            String id = removedAgentLaunch("old");

            // ACT
            this.clock.advance(LaunchRegistry.KEEP_REMOVED_FOR.plusSeconds(1));

            // ASSERT
            assertNull(this.kept.find(id));
        }

        @Test
        void shouldKeepOnlyTheLatestOnes() {
            // ARRANGE
            String first = removedAgentLaunch("first");
            for (int i = 0; i < LaunchRegistry.KEPT_REMOVED; i++) {
                removedAgentLaunch("later");
            }

            // ACT
            LaunchRegistry.Entry entry = this.kept.find(first);

            // ASSERT
            assertNull(entry);
        }

        private String removedAgentLaunch(String output) {
            ILaunch launch = new Launch(null, ILaunchManager.RUN_MODE, null);
            LaunchRegistryTest.this.manager.addLaunch(launch);
            LaunchRegistry.Entry entry = this.kept.markAgent(launch);
            entry.console().append(output);
            LaunchRegistryTest.this.manager.removeLaunch(launch);
            return entry.id();
        }
    }

    @Nested
    class AnnouncedLaunches {

        private static final String JAVA_APPLICATION = "org.eclipse.jdt.launching.localJavaApplication";

        private final MovableClock   clock    = new MovableClock();
        private final LaunchRegistry announced = LaunchRegistry.start(LaunchRegistryTest.this.manager, this.clock);

        @AfterEach
        void stopAnnounced() {
            this.announced.stop();
        }

        @Test
        void shouldMakeAnAnnouncedLaunchTheAgentsWithItsOptions() throws CoreException {
            // ARRANGE
            RunOptions options = new RunOptions(Set.of("B1"), true);
            this.announced.expectAgent("App", options);

            // ACT
            LaunchRegistry.Entry entry = add("App");

            // ASSERT
            assertEquals(LaunchRegistry.Origin.AGENT, entry.origin());
            assertEquals(options, entry.options());
        }

        @Test
        void shouldLeaveAnotherConfigurationTheUsers() throws CoreException {
            // ARRANGE
            this.announced.expectAgent("App", RunOptions.DEFAULT);

            // ACT
            LaunchRegistry.Entry entry = add("Other");

            // ASSERT
            assertEquals(LaunchRegistry.Origin.USER, entry.origin());
        }

        @Test
        void shouldLeaveALaunchTheUsersAfterTheAnnouncementWasWithdrawn() throws CoreException {
            // ARRANGE
            Runnable withdraw = this.announced.expectAgent("App", RunOptions.DEFAULT);
            withdraw.run();

            // ACT
            LaunchRegistry.Entry entry = add("App");

            // ASSERT
            assertEquals(LaunchRegistry.Origin.USER, entry.origin());
        }

        @Test
        void shouldUseAnAnnouncementOnce() throws CoreException {
            // ARRANGE
            this.announced.expectAgent("App", RunOptions.DEFAULT);
            add("App");

            // ACT
            LaunchRegistry.Entry second = add("App");

            // ASSERT
            assertEquals(LaunchRegistry.Origin.USER, second.origin());
        }

        @Test
        void shouldIgnoreAnExpiredAnnouncement() throws CoreException {
            // ARRANGE
            this.announced.expectAgent("App", RunOptions.DEFAULT);
            this.clock.advance(LaunchRegistry.EXPECT_FOR.plusSeconds(1));

            // ACT
            LaunchRegistry.Entry entry = add("App");

            // ASSERT
            assertEquals(LaunchRegistry.Origin.USER, entry.origin());
        }

        @Test
        void shouldKeepTheOptionsWhenMarkedAfterwards() throws CoreException {
            // ARRANGE
            RunOptions options = new RunOptions(Set.of(), false);
            this.announced.expectAgent("App", options);
            LaunchRegistry.Entry entry = add("App");

            // ACT
            LaunchRegistry.Entry marked = this.announced.markAgent(entry.launch());

            // ASSERT
            assertEquals(options, marked.options());
        }

        /// Adds a launch of an unsaved configuration with that name and returns its entry.
        private LaunchRegistry.Entry add(String configurationName) throws CoreException {
            ILaunchConfigurationType type = LaunchRegistryTest.this.manager.getLaunchConfigurationType(JAVA_APPLICATION);
            ILaunchConfiguration configuration = type.newInstance(null, configurationName);
            ILaunch launch = new Launch(configuration, ILaunchManager.RUN_MODE, null);
            LaunchRegistryTest.this.manager.addLaunch(launch);

            return this.announced.entries() //
                                 .stream() //
                                 .filter(entry -> entry.launch() == launch) //
                                 .findFirst() //
                                 .orElseThrow();
        }
    }

    /// A clock that only moves when told to.
    private static final class MovableClock extends Clock {

        private Instant now = Instant.parse("2026-11-14T10:00:00Z");

        void advance(Duration duration) {
            this.now = this.now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(@Nullable ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return this.now;
        }
    }
}
