package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.debug.core.DebugException;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@NullMarked
class ValuesTest {

    /// A value with fixed children, standing in for one read from a JVM.
    private record Fake(Values.Kind kind, String type, String text, List<Values.Slot> slots) implements Values.Value {

        @Override
        public int size() {
            return this.slots.size();
        }

        @Override
        public List<Values.Slot> children(int offset, int length) {
            int from = Math.min(offset, this.slots.size());
            return this.slots.subList(from, Math.min(this.slots.size(), from + length));
        }
    }

    private static Values.Slot primitive(String name, int value) {
        return new Values.Slot(name, "int", new Fake(Values.Kind.PRIMITIVE, "int", Integer.toString(value), List.of()));
    }

    private static Values.Slot string(String name, String value) {
        return new Values.Slot(name, "String", new Fake(Values.Kind.STRING, "java.lang.String", value, List.of()));
    }

    private static Values.Slot object(String name, String type, Values.Slot... fields) {
        return new Values.Slot(name, type, new Fake(Values.Kind.OBJECT, type, type + " (id=1)", List.of(fields)));
    }

    private static Values.Slot array(String name, int length) {
        List<Values.Slot> elements = new ArrayList<>();
        for (int i = 0; i < length; i++) {
            elements.add(primitive("[" + i + "]", i));
        }

        return new Values.Slot(name, "int[]", new Fake(Values.Kind.ARRAY, "int[]", "int[" + length + "]", elements));
    }

    /// `this` with a field `items`, an array whose element 3 is an object with a `name`.
    private static List<Values.Slot> frame() {
        List<Values.Slot> items = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            items.add(object("[" + i + "]", "app.Item", string("name", "item " + i)));
        }

        Values.Slot list =
            new Values.Slot("items", "List", new Fake(Values.Kind.COLLECTION, "java.util.ArrayList", "size=5", items));
        return List.of(object("this", "app.Shop", list), primitive("count", 5));
    }

    @Nested
    class Render {

        @Test
        void shouldListWithoutChildrenAtDepthOne() throws DebugException {
            // ACT
            List<Values.Node> nodes = Values.render(frame(), 1);

            // ASSERT
            Values.Node self = nodes.getFirst();
            assertEquals(1, self.size());
            assertEquals(List.of(), self.children());
        }

        @Test
        void shouldExpandOneLevelPerDepth() throws DebugException {
            // ACT
            List<Values.Node> nodes = Values.render(frame(), 3);

            // ASSERT
            Values.Node items = nodes.getFirst().children().getFirst();
            assertEquals(5, items.children().size());
            assertEquals(List.of(), items.children().getFirst().children());
        }

        @Test
        void shouldListAtMostAHundredChildrenAndCountTheRest() throws DebugException {
            // ACT
            Values.Node node = Values.render(List.of(array("big", 150)), 2).getFirst();

            // ASSERT
            assertEquals(Values.LISTED_CHILDREN, node.children().size());
            assertEquals(50, node.moreChildren());
        }

        @Test
        void shouldCutALongString() throws DebugException {
            // ACT
            Values.Node node = Values.render(List.of(string("text", "x".repeat(1500))), 1).getFirst();

            // ASSERT
            assertEquals(Values.STRING_LIMIT, node.value().length());
            assertEquals(1500, node.truncated());
        }

        @Test
        void shouldLeaveAShortStringWhole() throws DebugException {
            // ACT
            Values.Node node = Values.render(List.of(string("text", "short")), 1).getFirst();

            // ASSERT
            assertEquals("short", node.value());
            assertNull(node.truncated());
        }
    }

    @Nested
    class Describe {

        @Test
        void shouldDescribeObjectsAndCollectionsOnly() throws DebugException {
            // ARRANGE
            List<String> described = new ArrayList<>();
            Values.Describer describer = value -> {
                described.add(value.type());
                return new Values.Description.Text("described", null);
            };

            // ACT
            Values.render(frame(), 3, describer);

            // ASSERT
            assertEquals(List.of("app.Item", "app.Item", "app.Item", "app.Item", "app.Item", "app.Shop", "java.util.ArrayList"),
                         described.stream().sorted().toList());
        }

        @Test
        void shouldCutALongDescription() throws DebugException {
            // ACT
            Values.Node node = Values.render(List.of(object("box", "app.Box")),
                                             1,
                                             _ -> new Values.Description.Text("y".repeat(1200), null))
                                     .getFirst();

            // ASSERT
            Values.Description.Text text = assertInstanceOf(Values.Description.Text.class, node.description());
            assertEquals(Values.STRING_LIMIT, text.text().length());
            assertEquals(1200, text.truncated());
        }

        @Test
        void shouldKeepAFailure() throws DebugException {
            // ACT
            Values.Node node = Values.render(List.of(object("box", "app.Box")),
                                             1,
                                             _ -> new Values.Description.Failed("toString() threw X"))
                                     .getFirst();

            // ASSERT
            assertEquals(new Values.Description.Failed("toString() threw X"), node.description());
        }

        @Test
        void shouldDescribeNothingByDefault() throws DebugException {
            // ACT
            Values.Node node = Values.render(List.of(object("box", "app.Box")), 1).getFirst();

            // ASSERT
            assertNull(node.description());
        }
    }

    @Nested
    class Resolve {

        @Test
        void shouldFollowFieldsAndIndexes() throws DebugException {
            // ACT
            Values.Slot slot = Values.resolve(frame(), "this.items[3].name");

            // ASSERT
            assertEquals("item 3", slot.value().text());
        }

        @Test
        void shouldResolveALocal() throws DebugException {
            // ACT
            Values.Slot slot = Values.resolve(frame(), "count");

            // ASSERT
            assertEquals("5", slot.value().text());
        }

        @Test
        void shouldNameAnIndexOutOfRange() {
            // ACT
            IllegalArgumentException failure =
                assertThrows(IllegalArgumentException.class, () -> Values.resolve(frame(), "this.items[9]"));

            // ASSERT
            assertTrue(failure.getMessage().contains("this.items has 5 elements"), failure.getMessage());
        }

        @Test
        void shouldNameAMissingField() {
            // ACT
            IllegalArgumentException failure =
                assertThrows(IllegalArgumentException.class, () -> Values.resolve(frame(), "this.price"));

            // ASSERT
            assertTrue(failure.getMessage().contains("no field 'price'"), failure.getMessage());
        }

        @Test
        void shouldNameAMissingVariable() {
            // ACT
            IllegalArgumentException failure =
                assertThrows(IllegalArgumentException.class, () -> Values.resolve(frame(), "other"));

            // ASSERT
            assertTrue(failure.getMessage().contains("no variable 'other'"), failure.getMessage());
        }

        @ParameterizedTest
        @ValueSource(strings = { "", ".this", "this..items", "this.items[", "this.items[x]", "[0]", "this items" })
        void shouldRefuseAMalformedPath(String path) {
            // ACT
            List<?> steps = Values.parse(path);

            // ASSERT
            assertNull(steps);
        }
    }
}
