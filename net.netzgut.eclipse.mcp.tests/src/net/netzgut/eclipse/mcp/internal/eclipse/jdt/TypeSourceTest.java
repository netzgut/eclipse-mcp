package net.netzgut.eclipse.mcp.internal.eclipse.jdt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@NullMarked
class TypeSourceTest {

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({ "CLASS, abstract final, abstract and final exclude each other",
                 "CLASS, final sealed, final and sealed exclude each other",
                 "CLASS, sealed non-sealed, sealed and non-sealed exclude each other",
                 "CLASS, public public, public is written twice",
                 "INTERFACE, final, An interface cannot be final",
                 "ANNOTATION, sealed, An annotation cannot be sealed",
                 "ENUM, abstract, An enum cannot be abstract",
                 "ENUM, final, An enum cannot be final",
                 "RECORD, abstract, A record cannot be abstract",
                 "RECORD, non-sealed, A record cannot be non-sealed" })
    void shouldRefuseModifiersThatDoNotFit(TypeSource.Kind kind, String modifiers, String problem) {
        // ARRANGE
        TypeSource.Request request =
            new TypeSource.Request(kind, "com.x", "Foo", List.of(modifiers.split(" ")), null, List.of());

        // ACT
        List<String> problems = TypeSource.problems(request);

        // ASSERT
        assertTrue(problems.stream().anyMatch(text -> text.contains(problem)), problems.toString());
    }

    @Test
    void shouldAcceptAFinalRecord() {
        // ARRANGE
        TypeSource.Request request =
            new TypeSource.Request(TypeSource.Kind.RECORD, "com.x", "Foo", List.of("public", "final"), null, List.of());

        // ACT
        List<String> problems = TypeSource.problems(request);

        // ASSERT
        assertEquals(List.of(), problems);
    }

    @Test
    void shouldDeclareAClassWithImportedSupertypes() {
        // ARRANGE
        TypeSource.Request request = new TypeSource.Request(TypeSource.Kind.CLASS,
                                                            "com.x",
                                                            "Foo",
                                                            List.of(),
                                                            "com.y.Base<String>",
                                                            List.of("java.io.Serializable", "java.lang.Runnable"));

        // ACT
        TypeSource.Declaration declaration = TypeSource.declare(request, "\n");

        // ASSERT
        assertEquals("public class Foo extends Base<String> implements Serializable, Runnable {\n}\n",
                     declaration.declaration());
        assertEquals(List.of("com.y.Base", "java.io.Serializable"), declaration.imports());
    }

    @Test
    void shouldLetAnInterfaceExtendItsInterfaces() {
        // ARRANGE
        TypeSource.Request request =
            new TypeSource.Request(TypeSource.Kind.INTERFACE, "com.x", "Named", List.of(), null, List.of("com.x.Base"));

        // ACT
        TypeSource.Declaration declaration = TypeSource.declare(request, "\n");

        // ASSERT
        assertEquals("public interface Named extends Base {\n}\n", declaration.declaration());
        assertEquals(List.of(), declaration.imports());
    }

    @Test
    void shouldDeclareARecordWithModifiers() {
        // ARRANGE
        TypeSource.Request request =
            new TypeSource.Request(TypeSource.Kind.RECORD, "", "Point", List.of("public", "final"), null, List.of());

        // ACT
        TypeSource.Declaration declaration = TypeSource.declare(request, "\n");

        // ASSERT
        assertEquals("public final record Point() {\n}\n", declaration.declaration());
    }

    @Test
    void shouldKeepTheQualifiedNameOnAClash() {
        // ARRANGE
        TypeSource.Request request = new TypeSource.Request(TypeSource.Kind.CLASS,
                                                            "com.x",
                                                            "List",
                                                            List.of(),
                                                            null,
                                                            List.of("java.util.List<String>"));

        // ACT
        TypeSource.Declaration declaration = TypeSource.declare(request, "\n");

        // ASSERT
        assertEquals("public class List implements java.util.List<String> {\n}\n", declaration.declaration());
        assertEquals(List.of(), declaration.imports());
    }

    @Test
    void shouldDeclareAnAnnotation() {
        // ARRANGE
        TypeSource.Request request =
            new TypeSource.Request(TypeSource.Kind.ANNOTATION, "com.x", "Marker", List.of(), null, List.of());

        // ACT
        TypeSource.Declaration declaration = TypeSource.declare(request, "\n");

        // ASSERT
        assertEquals("public @interface Marker {\n}\n", declaration.declaration());
    }

    @Test
    void shouldRefuseASuperclassOfAnInterfaceAndAnUnknownModifier() {
        // ARRANGE
        TypeSource.Request request = new TypeSource.Request(TypeSource.Kind.INTERFACE,
                                                            "com.x",
                                                            "Named",
                                                            List.of("static"),
                                                            "com.x.Base",
                                                            List.of());

        // ACT
        List<String> problems = TypeSource.problems(request);

        // ASSERT
        assertEquals(2, problems.size(), problems.toString());
        assertTrue(problems.get(0).startsWith("Modifier static is not allowed"), problems.toString());
    }
}
