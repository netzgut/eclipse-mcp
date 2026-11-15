package net.netzgut.eclipse.mcp.internal.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolDefinition;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;

@NullMarked
class ToolRegistryTest {

    @Nested
    class Tiers {

        @Test
        void shouldListOnlyToolsOfEnabledTiersInRegistrationOrder() {
            // ARRANGE
            AtomicReference<Set<Tier>> enabled = new AtomicReference<>(EnumSet.allOf(Tier.class));
            ToolRegistry registry = new ToolRegistry(List.of(tool("build", Tier.BUILD),
                                                             tool("get_problems", Tier.READ),
                                                             tool("rename_symbol", Tier.EDIT)),
                                                     enabled::get);
            enabled.set(EnumSet.of(Tier.READ, Tier.BUILD));

            // ACT
            List<String> names = registry.tools().stream().map(t -> t.definition().name()).toList();

            // ASSERT
            assertEquals(List.of("build", "get_problems"), names);
        }
    }

    @Nested
    class Names {

        @Test
        void shouldRejectADuplicate() {
            // ACT & ASSERT
            assertThrows(IllegalArgumentException.class,
                         () -> new ToolRegistry(List.of(tool("build", Tier.BUILD), tool("build", Tier.READ)), Set::of));
        }

        @ParameterizedTest
        @CsvSource(textBlock = """
            Build
            get-problems
            1build
            ''
            """)
        void shouldRejectANameOutsideSnakeCase(String name) {
            // ACT & ASSERT
            assertThrows(IllegalArgumentException.class,
                         () -> new ToolRegistry(List.of(tool(name, Tier.READ)), Set::of));
        }
    }

    @Nested
    class GlobMatching {

        @ParameterizedTest
        @CsvSource(delimiter = '|', textBlock = """
            # pattern	| name          | matches
            *           | App           | true
            App*        | App Server    | true
            App*        | MyApp         | false
            *Tests      | Unit Tests    | true
            Te?t        | Test          | true
            Te?t        | Teest         | false
            app         | App           | false
            ''          | ''            | true
            a*b*c       | a-x-b-y-c     | true
            a*b*c       | a-x-c-y-b		| false
            """)
        void shouldMatchTheWholeName(String pattern, String name, boolean expected) {
            // ACT
            boolean matches = Globs.matches(pattern, name);

            // ASSERT
            assertEquals(expected, matches);
        }
    }

    private static TierTool tool(String name, Tier tier) {
        return new TierTool() {

            @Override
            public Tier tier() {
                return tier;
            }

            @Override
            public ToolDefinition definition() {
                return new ToolDefinition(name, //
                                          null,
                                          "test",
                                          new JsonObject(),
                                          null,
                                          null);
            }

            @Override
            public ToolResult call(JsonObject arguments, CallContext context) {
                return ToolResult.of("", null);
            }
        };
    }
}
