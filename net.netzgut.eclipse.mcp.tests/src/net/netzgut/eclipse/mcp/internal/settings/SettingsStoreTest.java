package net.netzgut.eclipse.mcp.internal.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.runtime.preferences.IEclipsePreferences;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.osgi.service.prefs.BackingStoreException;

@NullMarked
class SettingsStoreTest {

    private final IEclipsePreferences node =
        InstanceScope.INSTANCE.getNode("net.netzgut.eclipse.mcp.tests.store" + System.nanoTime());
    private final SettingsStore store = new SettingsStore(this.node, "ws");

    @AfterEach
    void removeNode() throws BackingStoreException {
        this.node.removeNode();
    }

    @Nested
    class ErrorLog {

        @Test
        void shouldBeOffWhenNothingIsStored() {
            // ACT
            Settings loaded = SettingsStoreTest.this.store.load();

            // ASSERT
            assertFalse(loaded.agentMayReadErrorLog());
        }

        @Test
        void shouldStoreThePermission() throws BackingStoreException {
            // ARRANGE
            Settings settings = settings(false);
            Settings allowed = new Settings(settings.enabled(),
                                            settings.label(),
                                            settings.bindAddress(),
                                            settings.port(),
                                            settings.tiers(),
                                            settings.launchAllowlist(),
                                            settings.allowedOrigins(),
                                            settings.pathMappings(),
                                            settings.agentMayStopUserLaunches(),
                                            settings.agentMayDebugUserLaunches(),
                                            settings.askBeforeNewClients(),
                                            true);

            // ACT
            SettingsStoreTest.this.store.save(allowed);

            // ASSERT
            assertTrue(SettingsStoreTest.this.store.load().agentMayReadErrorLog());
        }
    }

    @Nested
    class UserLaunchDebugging {

        @Test
        void shouldTellTheListenerWhenTheSettingChanges() throws BackingStoreException {
            // ARRANGE
            AtomicInteger told = new AtomicInteger();
            SettingsStoreTest.this.store.save(settings(false));
            SettingsStoreTest.this.store.onUserLaunchDebuggingChanged(told::incrementAndGet);

            // ACT
            SettingsStoreTest.this.store.save(settings(true));

            // ASSERT
            assertEquals(1, told.get());
        }

        @Test
        void shouldNotTellTheListenerWhenOtherSettingsChange() throws BackingStoreException {
            // ARRANGE
            AtomicInteger told = new AtomicInteger();
            SettingsStoreTest.this.store.save(settings(true));
            SettingsStoreTest.this.store.onUserLaunchDebuggingChanged(told::incrementAndGet);

            // ACT
            SettingsStoreTest.this.store.save(settings(true).withEnabled(false));

            // ASSERT
            assertEquals(0, told.get());
        }
    }

    private static Settings settings(boolean userLaunchesAllowed) {
        return new Settings(true,
                            "ws",
                            "127.0.0.1",
                            5189,
                            EnumSet.allOf(Tier.class),
                            List.of("*"),
                            List.of(),
                            List.of(),
                            false,
                            userLaunchesAllowed);
    }
}
