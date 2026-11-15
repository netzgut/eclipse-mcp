package net.netzgut.eclipse.mcp.internal.paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import net.netzgut.eclipse.mcp.internal.paths.PathMapper.Output;
import net.netzgut.eclipse.mcp.internal.paths.PathMapper.Project;
import net.netzgut.eclipse.mcp.internal.paths.PathMapper.Resolution;
import net.netzgut.eclipse.mcp.internal.paths.PathMapper.View;
import net.netzgut.eclipse.mcp.internal.settings.PathMapping;

/// A host workspace under `/Users/me/ws` with a worktree, seen by a container as `/workspace`.
@NullMarked
class PathMapperTest {

    private static final List<Project> PROJECTS =
        List.of(new Project("mycreon", "/Users/me/ws/mycreon"),
                new Project("mycreon-x", "/Users/me/ws/.worktrees/x/mycreon"),
                new Project("fitnessraum", "/Users/me/ws/fitnessraum"),
                new Project("fitnessraum-web", "/Users/me/ws/fitnessraum/fitnessraum-web"));

    private static final Set<String> FILES = Set.of("/Users/me/ws/mycreon/src/A.java",
                                                    "/Users/me/ws/mycreon",
                                                    "/Users/me/ws/.worktrees/x/mycreon/src/A.java",
                                                    "/Users/me/ws/fitnessraum/fitnessraum-web/src/W.java",
                                                    "/Users/me/ws/fitnessraum/build.gradle",
                                                    "/Users/me/other/mycreon/src/A.java");

    private final PathMapper mapper = new PathMapper(PROJECTS, List.of(), FILES::contains);

    /// Projects `mycreon` and `api` side by side, with the given files.
    private static PathMapper sideBySide(Set<String> files) {
        return new PathMapper(List.of(new Project("mycreon", "/Users/me/ws/mycreon"),
                                      new Project("api", "/Users/me/ws/api")),
                              List.of(),
                              files::contains);
    }

    @Nested
    class Resolve {

        @ParameterizedTest(name = "{0}")
        @CsvSource(
            delimiter = '|',
            textBlock = """
                # client path                                   	| host path                                           | project
                /workspace/mycreon/src/A.java                   	| /Users/me/ws/mycreon/src/A.java                     | mycreon
                /Users/me/ws/mycreon/src/A.java                 	| /Users/me/ws/mycreon/src/A.java                     | mycreon
                /workspace/.worktrees/x/mycreon/src/A.java      	| /Users/me/ws/.worktrees/x/mycreon/src/A.java        | mycreon-x
                /workspace/fitnessraum/fitnessraum-web/src/W.java 	| /Users/me/ws/fitnessraum/fitnessraum-web/src/W.java | fitnessraum-web
                /workspace/fitnessraum/build.gradle             	| /Users/me/ws/fitnessraum/build.gradle               | fitnessraum
                /workspace/mycreon                              	| /Users/me/ws/mycreon                                | mycreon
                /mycreon/src/A.java                             	| /Users/me/ws/mycreon/src/A.java                     | mycreon
                C:\\\\workspace\\\\mycreon\\\\src\\\\A.java     	| /Users/me/ws/mycreon/src/A.java                     | mycreon
                """)
        void shouldFindTheHostFile(String clientPath, String hostPath, String project) {
            // ACT
            Resolution resolution = PathMapperTest.this.mapper.resolve(clientPath);

            // ASSERT
            Resolution.Resolved resolved =
                assertInstanceOf(Resolution.Resolved.class, resolution, resolution.toString());
            assertEquals(hostPath, resolved.hostPath());
            assertEquals(project, resolved.project());
        }

        @Test
        void shouldDeriveTheViewOfTheClient() {
            // ACT
            Resolution resolution = PathMapperTest.this.mapper.resolve("/workspace/mycreon/src/A.java");

            // ASSERT
            Resolution.Resolved resolved = assertInstanceOf(Resolution.Resolved.class, resolution);
            assertEquals(new View("/workspace", "/Users/me/ws"), resolved.view());
        }

        @Test
        void shouldSeeTheIdentityForAHostClient() {
            // ACT
            Resolution resolution = PathMapperTest.this.mapper.resolve("/Users/me/ws/mycreon/src/A.java");

            // ASSERT
            Resolution.Resolved resolved = assertInstanceOf(Resolution.Resolved.class, resolution);
            assertEquals(new View("/", "/"), resolved.view());
        }

        @Test
        void shouldPreferTheRepositoryOverItsWorktreeForAPlainPath() {
            // ACT
            Resolution resolution = PathMapperTest.this.mapper.resolve("/workspace/mycreon/src/A.java");

            // ASSERT
            Resolution.Resolved resolved = assertInstanceOf(Resolution.Resolved.class, resolution);
            assertEquals("mycreon", resolved.project());
        }

        @Test
        void shouldReportATieBetweenDifferentFiles() {
            // ARRANGE
            List<Project> projects =
                List.of(new Project("a", "/Users/me/ws/mycreon"), new Project("b", "/Users/me/other/mycreon"));
            PathMapper tied = new PathMapper(projects, List.of(), FILES::contains);

            // ACT
            Resolution resolution = tied.resolve("/workspace/mycreon/src/A.java");

            // ASSERT
            Resolution.Failed failed = assertInstanceOf(Resolution.Failed.class, resolution);
            assertTrue(failed.message().contains("ambiguous"), failed.message());
            assertTrue(failed.message().contains("/Users/me/other/mycreon/src/A.java"), failed.message());
        }

        @Test
        void shouldMatchAFolderNameInAnotherUnicodeForm() {
            // ARRANGE
            String decomposed = "/Users/me/ws/Mu\u0308ller";
            PathMapper mapper = new PathMapper(List.of(new Project("mueller", decomposed)),
                                               List.of(),
                                               Set.of(decomposed + "/A.java")::contains);

            // ACT
            Resolution resolution = mapper.resolve("/workspace/M\u00fcller/A.java");

            // ASSERT
            Resolution.Resolved resolved =
                assertInstanceOf(Resolution.Resolved.class, resolution, resolution.toString());
            assertEquals(decomposed + "/A.java", resolved.hostPath());
        }

        @Test
        void shouldMatchTheOutermostProjectFolder() {
            // ARRANGE
            PathMapper sideBySide =
                sideBySide(Set.of("/Users/me/ws/mycreon/api/build.gradle", "/Users/me/ws/api/build.gradle"));

            // ACT
            Resolution resolution = sideBySide.resolve("/workspace/mycreon/api/build.gradle");

            // ASSERT
            Resolution.Resolved resolved =
                assertInstanceOf(Resolution.Resolved.class, resolution, resolution.toString());
            assertEquals("/Users/me/ws/mycreon/api/build.gradle", resolved.hostPath());
            assertEquals(new View("/workspace", "/Users/me/ws"), resolved.view());
        }

        @Test
        void shouldNotFallBackToADeeperMatchWhenTheFileIsMissing() {
            // ARRANGE
            PathMapper sideBySide = sideBySide(Set.of("/Users/me/ws/api/build.gradle"));

            // ACT
            Resolution resolution = sideBySide.resolve("/workspace/mycreon/api/build.gradle");

            // ASSERT
            Resolution.Failed failed = assertInstanceOf(Resolution.Failed.class, resolution);
            assertTrue(failed.message().contains("does not exist"), failed.message());
            assertTrue(failed.message().contains("/Users/me/ws/api/build.gradle"), failed.message());
        }

        @ParameterizedTest(name = "{0}")
        @CsvSource(delimiter = '|', textBlock = """
            # case         	| client path                          		| message part
            missing file    | /workspace/mycreon/src/Missing.java  		| does not exist
            unknown project | /workspace/other/src/A.java          		| No open project
            relative path   | mycreon/src/A.java                   		| absolute path
            parent segment  | /workspace/mycreon/../mycreon/src/A.java 	| . or ..
            """)
        void shouldFailWithAnActionableMessage(String name, String clientPath, String messagePart) {
            // ACT
            Resolution resolution = PathMapperTest.this.mapper.resolve(clientPath);

            // ASSERT
            Resolution.Failed failed = assertInstanceOf(Resolution.Failed.class, resolution);
            assertTrue(failed.message().contains(messagePart), failed.message());
        }

        @Test
        void shouldPreferAConfiguredMapping() {
            // ARRANGE
            PathMapper configured =
                new PathMapper(PROJECTS, List.of(new PathMapping("/workspace", "/Users/me/other")), FILES::contains);

            // ACT
            Resolution resolution = configured.resolve("/workspace/mycreon/src/A.java");

            // ASSERT
            Resolution.Resolved resolved = assertInstanceOf(Resolution.Resolved.class, resolution);
            assertEquals("/Users/me/other/mycreon/src/A.java", resolved.hostPath());
        }

        @Test
        void shouldNotFallBackToInferenceWhenAConfiguredMappingMisses() {
            // ARRANGE
            PathMapper configured =
                new PathMapper(PROJECTS, List.of(new PathMapping("/workspace", "/nowhere")), FILES::contains);

            // ACT
            Resolution resolution = configured.resolve("/workspace/mycreon/src/A.java");

            // ASSERT
            Resolution.Failed failed = assertInstanceOf(Resolution.Failed.class, resolution);
            assertTrue(failed.message().contains("/nowhere/mycreon/src/A.java"), failed.message());
        }
    }

    @Nested
    class ToOutput {

        @Test
        void shouldUseTheViewOfTheRequest() {
            // ARRANGE
            List<View> views = List.of(new View("/workspace", "/Users/me/ws"));

            // ACT
            Output output = PathMapperTest.this.mapper.toOutput("/Users/me/ws/fitnessraum/build.gradle", views);

            // ASSERT
            assertEquals(new Output("/workspace/fitnessraum/build.gradle", true), output);
        }

        @Test
        void shouldUseAConfiguredMappingWithoutAView() {
            // ARRANGE
            PathMapper configured =
                new PathMapper(PROJECTS, List.of(new PathMapping("/workspace", "/Users/me/ws")), FILES::contains);

            // ACT
            Output output = configured.toOutput("/Users/me/ws/mycreon/src/A.java", List.of());

            // ASSERT
            assertEquals(new Output("/workspace/mycreon/src/A.java", true), output);
        }

        @Test
        void shouldFallBackToAWorkspacePathInTheInnermostProject() {
            // ACT
            Output output =
                PathMapperTest.this.mapper.toOutput("/Users/me/ws/fitnessraum/fitnessraum-web/src/W.java", List.of());

            // ASSERT
            assertEquals(new Output("/fitnessraum-web/src/W.java", false), output);
        }

        @Test
        void shouldKeepAPathOutsideEveryProject() {
            // ACT
            Output output = PathMapperTest.this.mapper.toOutput("/opt/jdk/src.zip", List.of());

            // ASSERT
            assertEquals(new Output("/opt/jdk/src.zip", false), output);
        }

        @Test
        void shouldMapTheIdentityView() {
            // ACT
            Output output =
                PathMapperTest.this.mapper.toOutput("/Users/me/ws/mycreon/src/A.java", List.of(new View("/", "/")));

            // ASSERT
            assertEquals(new Output("/Users/me/ws/mycreon/src/A.java", true), output);
        }
    }
}
