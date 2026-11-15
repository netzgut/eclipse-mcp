package net.netzgut.eclipse.mcp.internal.settings;

import java.security.SecureRandom;
import java.util.Base64;

import org.jspecify.annotations.NullMarked;

/// Holds the bearer token of a workspace.
@NullMarked
public interface TokenSource {

    /// Raised when the token cannot be read or stored, for example because secure storage
    /// is locked.
    final class TokenException extends Exception {

        private static final long serialVersionUID = 1L;

        public TokenException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /// The token, created on first use.
    String token() throws TokenException;

    /// Replaces the token with a new one and returns it. The old token stops working.
    String regenerate() throws TokenException;

    /// A new random token: 32 bytes from [SecureRandom], Base64url without padding, 43 characters.
    static String newToken(SecureRandom random) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
