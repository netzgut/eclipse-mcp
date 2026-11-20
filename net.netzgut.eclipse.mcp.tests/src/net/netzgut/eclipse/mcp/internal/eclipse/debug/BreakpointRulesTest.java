package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;

@NullMarked
class BreakpointRulesTest {

    @Nested
    class Allows {

        @ParameterizedTest(name = "{0}")
        @CsvSource(delimiter = '|', nullValues = "-", textBlock = """
            # case                                         | agent id | scope | launch | origin | listed | user bps | user launches | allowed
            user breakpoint in a user launch               | -        | -     | L1     | USER   | -      | false    | false         | true
            user breakpoint in an unknown launch           | -        | -     | -      | -      | -      | false    | false         | true
            user breakpoint in an agent launch             | -        | -     | L1     | AGENT  | -      | false    | false         | false
            user breakpoint in an agent launch with them   | -        | -     | L1     | AGENT  | -      | true     | false         | true
            agent breakpoint in an agent launch            | B1       | -     | L1     | AGENT  | -      | false    | false         | true
            agent breakpoint on the launch's list          | B1       | -     | L1     | AGENT  | B1     | false    | false         | true
            agent breakpoint off the launch's list         | B2       | -     | L1     | AGENT  | B1     | false    | false         | false
            agent breakpoint with an empty list            | B1       | -     | L1     | AGENT  | ''     | false    | false         | false
            agent breakpoint in a user launch              | B1       | -     | L1     | USER   | -      | false    | false         | false
            agent breakpoint in a user launch, allowed     | B1       | -     | L1     | USER   | -      | false    | true          | true
            agent breakpoint in an unknown launch          | B1       | -     | -      | -      | -      | false    | true          | false
            scoped breakpoint in its launch                | B1       | L1    | L1     | AGENT  | -      | false    | false         | true
            scoped breakpoint in a launch without a list   | B1       | L1    | L2     | AGENT  | -      | false    | false         | false
            scoped breakpoint in its launch, off its list  | B1       | L1    | L1     | AGENT  | B2     | false    | false         | true
            scoped breakpoint in a user launch             | B1       | L1    | L1     | USER   | -      | false    | false         | false
            """)
        void shouldDecide(String name,
                          @Nullable String agentId,
                          @Nullable String scope,
                          @Nullable String launchId,
                          LaunchRegistry.@Nullable Origin origin,
                          @Nullable String listed,
                          boolean userBreakpoints,
                          boolean userLaunchesAllowed,
                          boolean allowed) {
            // ARRANGE
            Set<String> list = null;
            if (listed != null) {
                list = listed.isEmpty() ? Set.of() : Set.of(listed);
            }
            RunOptions options = new RunOptions(list, userBreakpoints);
            Set<String> launches = scope == null ? null : Set.of(scope);

            // ACT
            boolean result = BreakpointRules.allows(agentId, launches, launchId, origin, options, userLaunchesAllowed);

            // ASSERT
            assertEquals(allowed, result);
        }
    }

    @Nested
    class MayDebug {

        @ParameterizedTest(name = "{0} launch, user launches allowed: {1}")
        @CsvSource(textBlock = """
            AGENT, false, true
            AGENT, true,  true
            USER,  false, false
            USER,  true,  true
            """)
        void shouldDecide(LaunchRegistry.Origin origin, boolean userLaunchesAllowed, boolean allowed) {
            // ACT
            boolean result = BreakpointRules.mayDebug(origin, userLaunchesAllowed);

            // ASSERT
            assertEquals(allowed, result);
        }
    }
}
