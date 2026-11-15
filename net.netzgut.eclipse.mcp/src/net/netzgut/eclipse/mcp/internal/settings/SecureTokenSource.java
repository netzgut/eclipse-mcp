package net.netzgut.eclipse.mcp.internal.settings;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;

import org.eclipse.equinox.security.storage.ISecurePreferences;
import org.eclipse.equinox.security.storage.StorageException;
import org.jspecify.annotations.NullMarked;

/// Keeps the token in Eclipse secure storage, one node per workspace.
///
/// Secure storage belongs to the user, not to a workspace, so the node name is a hash of the
/// workspace path.
@NullMarked
public final class SecureTokenSource implements TokenSource {

    private static final String ROOT_NODE       = "net.netzgut.eclipse.mcp";
    private static final String KEY             = "token";
    private static final int    NODE_NAME_BYTES = 8;

    private final ISecurePreferences node;
    private final boolean            encrypt;
    private final SecureRandom       random = new SecureRandom();

    /// @param root the secure storage root, normally `SecurePreferencesFactory.getDefault()`
    /// @param workspacePath the absolute path of the workspace
    /// @param encrypt whether the value is encrypted; only tests turn this off
    public SecureTokenSource(ISecurePreferences root, //
                             String workspacePath,
                             boolean encrypt) {
        this.node = root.node(ROOT_NODE).node(nodeName(workspacePath));
        this.encrypt = encrypt;
    }

    @Override
    public synchronized String token() throws TokenException {
        try {
            String stored = this.node.get(KEY, null);
            if (stored != null && stored.isEmpty() == false) {
                return stored;
            }
        }
        catch (StorageException e) {
            throw new TokenException("Cannot read the token from secure storage: " + e.getMessage(), e);
        }

        return regenerate();
    }

    @Override
    public synchronized String regenerate() throws TokenException {
        String token = TokenSource.newToken(this.random);
        try {
            this.node.put(KEY, token, this.encrypt);
            this.node.flush();
        }
        catch (StorageException | IOException e) {
            throw new TokenException("Cannot store the token in secure storage: " + e.getMessage(), e);
        }

        return token;
    }

    /// The first 16 hex digits of the SHA-256 of the workspace path. Node names must not
    /// contain `/`.
    static String nodeName(String workspacePath) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(workspacePath.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, NODE_NAME_BYTES);
        }
        catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java runtime has SHA-256", e);
        }
    }
}
