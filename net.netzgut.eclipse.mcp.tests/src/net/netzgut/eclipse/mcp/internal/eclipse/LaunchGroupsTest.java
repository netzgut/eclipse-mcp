package net.netzgut.eclipse.mcp.internal.eclipse;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

@NullMarked
class LaunchGroupsTest {

    private static final String PREFIX = "org.eclipse.debug.core.launchGroup.";

    @Test
    void shouldListTheEnabledChildrenInIndexOrder() {
        // ARRANGE
        Map<String, Object> attributes = Map.of(PREFIX + "1.name",
                                                "Second",
                                                PREFIX + "1.enabled",
                                                Boolean.TRUE,
                                                PREFIX + "0.name",
                                                "First",
                                                PREFIX + "0.enabled",
                                                Boolean.TRUE,
                                                PREFIX + "0.mode",
                                                "inherit");

        // ACT
        List<String> children = LaunchGroups.children(attributes);

        // ASSERT
        assertEquals(List.of("First", "Second"), children);
    }

    @Test
    void shouldReadEachChildsModeAndInheritByDefault() {
        // ARRANGE
        Map<String, Object> attributes = Map.of(PREFIX + "0.name",
                                                "Server",
                                                PREFIX + "0.enabled",
                                                Boolean.TRUE,
                                                PREFIX + "0.mode",
                                                "debug",
                                                PREFIX + "1.name",
                                                "Client",
                                                PREFIX + "1.enabled",
                                                Boolean.TRUE);

        // ACT
        Map<String, String> modes = LaunchGroups.childModes(attributes);

        // ASSERT
        assertEquals(Map.of("Server", "debug", "Client", LaunchGroups.INHERIT), modes);
    }

    @Test
    void shouldLeaveOutADisabledChild() {
        // ARRANGE
        Map<String, Object> attributes = Map.of(PREFIX + "0.name",
                                                "Off",
                                                PREFIX + "0.enabled",
                                                Boolean.FALSE,
                                                PREFIX + "1.name",
                                                "On",
                                                PREFIX + "1.enabled",
                                                Boolean.TRUE);

        // ACT
        List<String> children = LaunchGroups.children(attributes);

        // ASSERT
        assertEquals(List.of("On"), children);
    }

    @Test
    void shouldIgnoreOtherAttributes() {
        // ARRANGE
        Map<String, Object> attributes =
            Map.of("org.eclipse.jdt.launching.MAIN_TYPE", "x.Y", PREFIX + "x.name", "Malformed");

        // ACT
        List<String> children = LaunchGroups.children(attributes);

        // ASSERT
        assertEquals(List.of(), children);
    }
}
