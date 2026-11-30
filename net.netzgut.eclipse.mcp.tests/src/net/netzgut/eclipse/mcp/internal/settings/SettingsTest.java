package net.netzgut.eclipse.mcp.internal.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@NullMarked
class SettingsTest {

    @Nested
    class Defaults {

        @Test
        void shouldBeOffOnLoopbackWithAllTiersAndEveryLaunch() {
            // ACT
            Settings settings = Settings.defaults("ws");

            // ASSERT
            assertEquals(new Settings(false,
                                      "ws",
                                      "127.0.0.1",
                                      5189,
                                      EnumSet.allOf(Tier.class),
                                      List.of("*"),
                                      List.of(),
                                      List.of(),
                                      false,
                                      false),
                         settings);
        }

        @Test
        void shouldKeepTheErrorLogFromTheAgent() {
            // ACT
            Settings settings = Settings.defaults("ws");

            // ASSERT
            assertFalse(settings.agentMayReadErrorLog());
        }

        @Test
        void shouldApplyToEmptyPreferences() {
            // ACT
            Settings settings = Settings.read(key -> null, "ws");

            // ASSERT
            assertEquals(Settings.defaults("ws"), settings);
        }
    }

    @Nested
    class Preferences {

        @Test
        void shouldSurviveARoundTrip() {
            // ARRANGE
            Settings settings = new Settings(true,
                                             "my label",
                                             "172.17.0.1",
                                             6000,
                                             EnumSet.of(Tier.READ, Tier.EDIT),
                                             List.of("App*", "Tests"),
                                             List.of("http://localhost:6274"),
                                             List.of(new PathMapping("/workspace", "/Users/me/ws")),
                                             true,
                                             true,
                                             true,
                                             true);
            Map<String, String> stored = settings.toPreferences();

            // ACT
            Settings read = Settings.read(stored::get, "ignored");

            // ASSERT
            assertEquals(settings, read);
        }

        @ParameterizedTest
        @CsvSource(textBlock = """
            abc
            0
            70000
            ''
            """)
        void shouldFallBackToTheDefaultPort(String port) {
            // ARRANGE
            Map<String, String> stored = Map.of(Settings.KEY_PORT, port);

            // ACT
            Settings settings = Settings.read(stored::get, "ws");

            // ASSERT
            assertEquals(Settings.DEFAULT_PORT, settings.port());
        }

        @Test
        void shouldReadTheErrorLogPermission() {
            // ARRANGE
            Map<String, String> stored = Map.of(Settings.KEY_AGENT_MAY_READ_ERROR_LOG, "true");

            // ACT
            Settings settings = Settings.read(stored::get, "ws");

            // ASSERT
            assertTrue(settings.agentMayReadErrorLog());
        }

        @Test
        void shouldIgnoreUnknownTiers() {
            // ARRANGE
            Map<String, String> stored = Map.of(Settings.KEY_TIERS, "read, bogus");

            // ACT
            Settings settings = Settings.read(stored::get, "ws");

            // ASSERT
            assertEquals(Set.of(Tier.READ), settings.tiers());
        }

        @Test
        void shouldReadTheFormerExecuteTierAsBuildAndLaunch() {
            // ARRANGE
            Map<String, String> stored = Map.of(Settings.KEY_TIERS, "READ,EXECUTE");

            // ACT
            Settings settings = Settings.read(stored::get, "ws");

            // ASSERT
            assertEquals(Set.of(Tier.READ, Tier.BUILD, Tier.LAUNCH), settings.tiers());
        }

        @Test
        void shouldLeaveTheDebugTierOffInAListStoredBeforeIt() {
            // ARRANGE
            Map<String, String> stored = Map.of(Settings.KEY_TIERS, "BUILD,EDIT,LAUNCH,READ");

            // ACT
            Settings settings = Settings.read(stored::get, "ws");

            // ASSERT
            assertEquals(Set.of(Tier.READ, Tier.EDIT, Tier.BUILD, Tier.LAUNCH), settings.tiers());
        }

        @Test
        void shouldReadAnEmptyTierListAsAllTiersOff() {
            // ARRANGE
            Map<String, String> stored = Map.of(Settings.KEY_TIERS, "");

            // ACT
            Settings settings = Settings.read(stored::get, "ws");

            // ASSERT
            assertEquals(Set.of(), settings.tiers());
        }

        @Test
        void shouldDropBlankLinesAndMalformedMappings() {
            // ARRANGE
            Map<String, String> stored = new HashMap<>();
            stored.put(Settings.KEY_LAUNCH_ALLOWLIST, " App \n\n  ");
            stored.put(Settings.KEY_PATH_MAPPINGS, "/a=/b\nno separator\n=/c\n/d=");

            // ACT
            Settings settings = Settings.read(stored::get, "ws");

            // ASSERT
            assertEquals(List.of("App"), settings.launchAllowlist());
            assertEquals(List.of(new PathMapping("/a", "/b")), settings.pathMappings());
        }

        @Test
        void shouldUseTheWorkspaceNameForABlankLabel() {
            // ARRANGE
            Map<String, String> stored = Map.of(Settings.KEY_LABEL, "  ");

            // ACT
            Settings settings = Settings.read(stored::get, "ws");

            // ASSERT
            assertEquals("ws", settings.label());
        }
    }

    @Nested
    class NewTiers {

        @Test
        void shouldBeNoneWithoutAStoredTierList() {
            // ACT
            Set<Tier> added = Settings.newTiers(key -> null);

            // ASSERT
            assertEquals(Set.of(), added);
        }

        @Test
        void shouldBeTheDebugTierForAListStoredBeforeIt() {
            // ARRANGE
            Map<String, String> stored = Map.of(Settings.KEY_TIERS, "READ,EDIT");

            // ACT
            Set<Tier> added = Settings.newTiers(stored::get);

            // ASSERT
            assertEquals(Set.of(Tier.DEBUG), added);
        }

        @Test
        void shouldBeNoneAfterTheSettingsWereSaved() {
            // ARRANGE
            Settings settings = Settings.defaults("ws").withEnabled(true);
            Map<String, String> stored = new HashMap<>(settings.toPreferences());
            stored.put(Settings.KEY_TIERS, "READ");

            // ACT
            Set<Tier> added = Settings.newTiers(stored::get);

            // ASSERT
            assertEquals(Set.of(), added);
        }
    }

    @Nested
    class WithTiers {

        @Test
        void shouldAddToTheEnabledTiers() {
            // ARRANGE
            Settings settings = Settings.read(Map.of(Settings.KEY_TIERS, "READ")::get, "ws");

            // ACT
            Settings changed = settings.withTiers(Set.of(Tier.DEBUG));

            // ASSERT
            assertEquals(Set.of(Tier.READ, Tier.DEBUG), changed.tiers());
        }
    }

    @Nested
    class Problems {

        @Test
        void shouldFindNoneInTheDefaults() {
            // ACT
            List<String> problems = Settings.defaults("ws").problems();

            // ASSERT
            assertTrue(problems.isEmpty(), problems.toString());
        }

        @ParameterizedTest(name = "{0}")
        @CsvSource(delimiter = '|', textBlock = """
            # case            		| bind address	| port	| label
            port zero            	| 127.0.0.1     | 0     | ws
            port too high        	| 127.0.0.1     | 65536 | ws
            host name as bind    	| localhost     | 5189  | ws
            label without letter	| 127.0.0.1     | 5189  | ...
            """)
        void shouldReport(String name, String bindAddress, int port, String label) {
            // ARRANGE
            Settings settings =
                new Settings(true, label, bindAddress, port, Set.of(), List.of(), List.of(), List.of(), false, false);

            // ACT
            List<String> problems = settings.problems();

            // ASSERT
            assertFalse(problems.isEmpty());
        }

        @ParameterizedTest(name = "{0}")
        @CsvSource(delimiter = '|', textBlock = """
            # origin                 	| valid
            http://localhost:6274      	| true
            https://example.com        	| true
            http://[::1]:8080          	| true
            HTTP://LOCALHOST           	| true
            localhost:6274             	| false
            http://localhost:6274/     	| false
            http://localhost:6274/app	| false
            http://localhost:99999     	| false
            http://                    	| false
            """)
        void shouldCheckAnOrigin(String origin, boolean valid) {
            // ARRANGE
            Settings settings =
                new Settings(true, "ws", "127.0.0.1", 5189, Set.of(), List.of(), List.of(origin), List.of(), false, false);

            // ACT
            List<String> problems = settings.problems();

            // ASSERT
            assertEquals(valid, problems.isEmpty(), problems.toString());
        }

        @ParameterizedTest(name = "{0}")
        @CsvSource(delimiter = '|', textBlock = """
            # line                                  | valid
            /workspace=/Users/me/dev/workspace      | true
            ' /workspace = /home/me/workspace '		| true
            /workspace                              | false
            /workspace=                             | false
            workspace=/home/me/workspace            | false
            /workspace=home/me/workspace            | false
            """)
        void shouldCheckAMappingLine(String line, boolean valid) {
            // ACT
            List<String> problems = Settings.mappingProblems(List.of(line));

            // ASSERT
            assertEquals(valid, problems.isEmpty(), problems.toString());
        }
    }
}
