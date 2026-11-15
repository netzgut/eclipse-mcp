package net.netzgut.eclipse.mcp.internal.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

@NullMarked
class HandoutTest {

    @Nested
    class FileName {

        @ParameterizedTest
        @CsvSource(delimiter = '|', textBlock = """
            # label             | file name
            workspace           | workspace.json
            my workspace        | my_workspace.json
            ../../etc/passwd	| etc_passwd.json
            .hidden             | hidden.json
            ...                 | ''
            ümlaut              | mlaut.json
            """)
        void shouldKeepOnlySafeCharacters(String label, String expected) {
            // ACT
            String fileName = Handout.fileName(label);

            // ASSERT
            assertEquals(expected, fileName);
        }
    }

    @Nested
    class Content {

        @ParameterizedTest
        @CsvSource(delimiter = '|', textBlock = """
            # bind address	| url
            127.0.0.1       | http://127.0.0.1:5189/mcp
            0.0.0.0         | http://127.0.0.1:5189/mcp
            ::1             | http://[0:0:0:0:0:0:0:1]:5189/mcp
            172.17.0.1      | http://172.17.0.1:5189/mcp
            """)
        void shouldBuildAUrlClientsCanUse(String bindAddress, String url) {
            // ACT
            JsonObject content = Handout.content("ws", "/Users/me/ws", bindAddress, 5189, "t");

            // ASSERT
            assertEquals(url, content.get("url").getAsString());
        }
    }

    @Nested
    class Write {

        private final Path home;

        Write(@TempDir Path home) {
            this.home = home;
        }

        @Test
        void shouldWriteOwnerOnlyFiles() throws IOException {
            // ARRANGE
            Path file = Handout.path(this.home, "ws");

            // ACT
            Handout.write(file, Handout.content("ws", "/Users/me/ws", "127.0.0.1", 5189, "secret"));

            // ASSERT
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file.getParent())));
        }

        @Test
        void shouldReplaceAnExistingFileAndLeaveNoTemporaryFile() throws IOException {
            // ARRANGE
            Path file = Handout.path(this.home, "ws");
            Handout.write(file, Handout.content("ws", "/Users/me/ws", "127.0.0.1", 5189, "old"));

            // ACT
            Handout.write(file, Handout.content("ws", "/Users/me/ws", "127.0.0.1", 5189, "new"));

            // ASSERT
            JsonObject written = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            assertEquals("new", written.get("token").getAsString());
            try (var entries = Files.list(file.getParent())) {
                assertEquals(List.of(file), entries.toList());
            }
        }

        @Test
        void shouldDelete() throws IOException {
            // ARRANGE
            Path file = Handout.path(this.home, "ws");
            Handout.write(file, Handout.content("ws", "/Users/me/ws", "127.0.0.1", 5189, "t"));

            // ACT
            Handout.delete(file);

            // ASSERT
            assertFalse(Files.exists(file));
        }

        @Test
        void shouldNameTheWorkspaceThatWroteIt() throws IOException {
            // ARRANGE
            Path file = Handout.path(this.home, "ws");
            Handout.write(file, Handout.content("ws", "/Users/me/ws", "127.0.0.1", 5189, "t"));

            // ACT & ASSERT
            assertEquals("/Users/me/ws", Handout.owner(file));
        }

        @Test
        void shouldHaveNoOwnerWithoutAFile() {
            // ACT & ASSERT
            assertNull(Handout.owner(Handout.path(this.home, "none")));
        }

        @Test
        void shouldHaveNoOwnerForAFileWithoutWorkspace() throws IOException {
            // ARRANGE
            Path file = Handout.path(this.home, "old");
            Files.createDirectories(file.getParent());
            Files.writeString(file, "{\"label\": \"old\", \"token\": \"t\"}");

            // ACT & ASSERT
            assertNull(Handout.owner(file));
        }
    }
}
