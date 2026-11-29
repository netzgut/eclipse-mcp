package net.netzgut.eclipse.mcp.internal.tools.jdt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring.NewParameter;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring.SignatureChange.OldParameter;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;

/// The new parameter list of `change_signature`, read against the old one.
@NullMarked
class ParameterListTest {

    private static final List<OldParameter> OLD = List.of(new OldParameter("price", "int"),
                                                          new OldParameter("count", "int"));

    @Nested
    class Resolve {

        @Test
        void shouldKeepReorderRenameAndRetype() throws ToolFailure {
            // ACT
            List<NewParameter> resolved =
                ParameterList.resolve("total",
                                      OLD,
                                      List.of(Map.of("from", "count", "name", "quantity"),
                                              Map.of("from", "price", "type", "long")));

            // ASSERT
            assertEquals(List.of(new NewParameter.Kept(1, "quantity", null), new NewParameter.Kept(0, null, "long")),
                         resolved);
        }

        @Test
        void shouldTreatAnUnchangedNameOrTypeAsKept() throws ToolFailure {
            // ACT
            List<NewParameter> resolved =
                ParameterList.resolve("total", OLD, List.of(Map.of("from", "price", "name", "price", "type", "int")));

            // ASSERT
            assertEquals(List.of(new NewParameter.Kept(0, null, null)), resolved);
        }

        @Test
        void shouldAddAParameter() throws ToolFailure {
            // ACT
            List<NewParameter> resolved =
                ParameterList.resolve("total",
                                      OLD,
                                      List.of(Map.of("name", "locale", "type", "Locale", "default", "Locale.ROOT")));

            // ASSERT
            assertEquals(List.of(new NewParameter.Added("Locale", "locale", "Locale.ROOT")), resolved);
        }

        @Test
        void shouldRefuseAnUnknownParameter() {
            // ACT
            ToolFailure failure = assertThrows(ToolFailure.class,
                                               () -> ParameterList.resolve("total",
                                                                           OLD,
                                                                           List.of(Map.of("from", "amount"))));

            // ASSERT
            assertEquals("total has no parameter amount. Its parameters are price, count.", failure.getMessage());
        }

        @Test
        void shouldRefuseAParameterKeptTwice() {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> ParameterList.resolve("total",
                                                         OLD,
                                                         List.of(Map.of("from", "price"),
                                                                 Map.of("from", "price", "name", "cost"))));

            // ASSERT
            assertTrue(failure.getMessage().startsWith("parameters[1] keeps price a second time."),
                       failure.getMessage());
        }

        @Test
        void shouldRefuseAnAddedParameterWithoutDefault() {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> ParameterList.resolve("total",
                                                         OLD,
                                                         List.of(Map.of("name", "locale", "type", "Locale"))));

            // ASSERT
            assertTrue(failure.getMessage().contains("It lacks default."), failure.getMessage());
        }

        @Test
        void shouldRefuseADefaultOnAKeptParameter() {
            // ACT
            ToolFailure failure =
                assertThrows(ToolFailure.class,
                             () -> ParameterList.resolve("total",
                                                         OLD,
                                                         List.of(Map.of("from", "price", "default", "0"))));

            // ASSERT
            assertTrue(failure.getMessage().contains("default does not apply"), failure.getMessage());
        }
    }

    @Nested
    class Unchanged {

        @Test
        void shouldFindTheSameList() {
            // ACT & ASSERT
            assertTrue(ParameterList.unchanged(OLD,
                                               List.of(new NewParameter.Kept(0, null, null),
                                                       new NewParameter.Kept(1, null, null))));
        }

        @Test
        void shouldFindAChangedOrder() {
            // ACT & ASSERT
            assertFalse(ParameterList.unchanged(OLD,
                                                List.of(new NewParameter.Kept(1, null, null),
                                                        new NewParameter.Kept(0, null, null))));
        }

        @Test
        void shouldFindARemovedParameter() {
            // ACT & ASSERT
            assertFalse(ParameterList.unchanged(OLD, List.of(new NewParameter.Kept(0, null, null))));
        }
    }
}
