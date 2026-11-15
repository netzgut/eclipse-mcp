package net.netzgut.eclipse.mcp.internal.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;

@NullMarked
class SymbolAddressTest {

    @Nested
    class Parse {

        @Test
        void shouldParseAType() throws ToolFailure {
            assertEquals(new SymbolAddress.Qualified("com.x.Foo", null, null), SymbolAddress.parse("com.x.Foo"));
        }

        @Test
        void shouldParseAMemberWithoutParameters() throws ToolFailure {
            assertEquals(new SymbolAddress.Qualified("com.x.Foo", "bar", null), SymbolAddress.parse("com.x.Foo#bar"));
        }

        @Test
        void shouldParseParametersWithTypeArguments() throws ToolFailure {
            // ACT
            SymbolAddress.Qualified parsed = SymbolAddress.parse("com.x.Foo#bar(Map<String, Integer>, int)");

            // ASSERT
            assertEquals(List.of("Map<String, Integer>", "int"), parsed.parameters());
        }

        @Test
        void shouldParseEmptyParameters() throws ToolFailure {
            assertEquals(List.of(), SymbolAddress.parse("Foo#bar()").parameters());
        }

        @Test
        void shouldTurnBinaryNestedNamesIntoDots() throws ToolFailure {
            assertEquals("com.x.Outer.Inner", SymbolAddress.parse("com.x.Outer$Inner").type());
        }

        @ParameterizedTest
        @ValueSource(strings = { "", "com.x.", "Foo#", "Foo#bar(", "Foo#1bar", "Foo bar", "#bar" })
        void shouldRejectMalformedNames(String text) {
            assertThrows(ToolFailure.class, () -> SymbolAddress.parse(text));
        }
    }

    @Nested
    class Occurrences {

        @Test
        void shouldFindWholeIdentifiersOnly() {
            assertEquals(List.of(18, 26),
                         SymbolAddress.occurrences("String twice = g.greet(g.greet(\"greeting\"));", "greet"));
        }

        @Test
        void shouldFindNothingInsideLongerNames() {
            assertTrue(SymbolAddress.occurrences("int greeter = 1;", "greet").isEmpty());
        }
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = { "String|String",
                  "java.lang.String|String",
                  "List<String>|List",
                  "java.util.Map<K, List<V>>|Map",
                  "String...|String[]",
                  "int [] []|int[][]",
                  "Outer$Inner|Inner" })
    void shouldReduceParameterTypes(String type, String expected) {
        assertEquals(expected, SymbolAddress.simpleType(type));
    }

    @Nested
    class FromArguments {

        private final InputSchema schema = InputSchema.parse("""
            {"type": "object", "properties": {%s}, "additionalProperties": false}
            """.formatted(SymbolAddress.SCHEMA_PROPERTIES));

        @Test
        void shouldReadALineAddress() throws ToolFailure {
            // ACT
            SymbolAddress address = SymbolAddress.from(arguments("{\"path\":\"/p/A.java\",\"line\":3,\"name\":\"a\"}"));

            // ASSERT
            assertEquals(new SymbolAddress.AtLine("/p/A.java", 3, "a", null), address);
        }

        @Test
        void shouldRejectBothForms() {
            assertThrows(ToolFailure.class,
                         () -> SymbolAddress.from(arguments("{\"symbol\":\"A\",\"path\":\"/p/A.java\"}")));
        }

        @Test
        void shouldRejectAnIncompleteLineAddress() {
            assertThrows(ToolFailure.class, () -> SymbolAddress.from(arguments("{\"path\":\"/p/A.java\",\"line\":3}")));
        }

        private Arguments arguments(String json) throws ToolFailure {
            return this.schema.validate(JsonParser.parseString(json).getAsJsonObject());
        }
    }
}
