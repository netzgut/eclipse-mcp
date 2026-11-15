package net.netzgut.eclipse.mcp.internal.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

import org.eclipse.equinox.security.storage.ISecurePreferences;
import org.eclipse.equinox.security.storage.SecurePreferencesFactory;
import org.eclipse.equinox.security.storage.provider.IProviderHints;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Runs against a secure storage file in a temporary folder, unencrypted, so no password provider is needed.
@NullMarked
class SecureTokenSourceTest {

    private final ISecurePreferences root;

    SecureTokenSourceTest(@TempDir Path folder) throws IOException {
        Map<String, Object> options = Map.of(IProviderHints.PROMPT_USER, Boolean.FALSE);
        this.root = SecurePreferencesFactory.open(folder.resolve("secure_storage").toUri().toURL(), options);
    }

    @Test
    void shouldCreateATokenOnceAndKeepIt() throws TokenSource.TokenException {
        // ARRANGE
        SecureTokenSource source = source("/ws/a");
        String first = source.token();

        // ACT
        String second = source("/ws/a").token();

        // ASSERT
        assertEquals(first, second);
    }

    @Test
    void shouldReplaceTheTokenOnRegenerate() throws TokenSource.TokenException {
        // ARRANGE
        SecureTokenSource source = source("/ws/a");
        String before = source.token();

        // ACT
        String after = source.regenerate();

        // ASSERT
        assertNotEquals(before, after);
        assertEquals(after, source.token());
    }

    @Test
    void shouldKeepWorkspacesApart() throws TokenSource.TokenException {
        // ACT
        String a = source("/ws/a").token();
        String b = source("/ws/b").token();

        // ASSERT
        assertNotEquals(a, b);
    }

    @Test
    void shouldCreate43CharacterBase64UrlTokens() throws TokenSource.TokenException {
        // ACT
        String token = source("/ws/a").token();

        // ASSERT
        assertTrue(token.matches("[A-Za-z0-9_-]{43}"), token);
    }

    @Test
    void shouldNameTheNodeWith16HexDigits() {
        // ACT
        String name = SecureTokenSource.nodeName("/Users/me/workspace");

        // ASSERT
        assertTrue(name.matches("[0-9a-f]{16}"), name);
    }

    private SecureTokenSource source(String workspacePath) {
        return new SecureTokenSource(this.root, workspacePath, false);
    }
}
