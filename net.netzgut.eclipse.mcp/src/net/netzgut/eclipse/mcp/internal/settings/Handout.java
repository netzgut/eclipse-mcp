package net.netzgut.eclipse.mcp.internal.settings;

import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

/// The handout file: URL and token of a running server, for tools such as a provisioning playbook.
///
/// It lives in `~/.eclipse-mcp/<label>.json`. On a POSIX file system the folder has mode 0700 and
/// the file 0600.
@NullMarked
public final class Handout {

    /// The folder below the user's home that holds the handout files.
    public static final String FOLDER = ".eclipse-mcp";

    private static final String WORKSPACE = "workspace";

    private static final Set<PosixFilePermission> OWNER_ONLY_FOLDER = PosixFilePermissions.fromString("rwx------");
    private static final Set<PosixFilePermission> OWNER_ONLY_FILE   = PosixFilePermissions.fromString("rw-------");

    private Handout() {
        // Static functions only
    }

    /// The file name for a label: letters, digits, `.`, `_` and `-` kept, anything else replaced by
    /// `_`, leading dots and underscores dropped. Empty when nothing usable is left.
    public static String fileName(String label) {
        String safe = label.trim().replaceAll("[^A-Za-z0-9._-]", "_");
        String stripped = safe.replaceFirst("^[._]+", "");
        if (stripped.matches(".*[A-Za-z0-9].*") == false) {
            return "";
        }

        return stripped + ".json";
    }

    /// The handout path for a label below a home folder.
    public static Path path(Path home, String label) {
        return home.resolve(FOLDER) //
                   .resolve(fileName(label));
    }

    /// The handout content: label, workspace, URL, port and token.
    ///
    /// A wildcard bind address becomes `127.0.0.1` in the URL, an IPv6 address gets brackets.
    ///
    /// @param workspace the folder of the Eclipse workspace that writes the file; see [#owner]
    public static JsonObject content(String label, String workspace, String bindAddress, int port, String token) {
        JsonObject content = new JsonObject();
        content.addProperty("label", label);
        content.addProperty(WORKSPACE, workspace);
        content.addProperty("url", "http://%s:%d/mcp".formatted(urlHost(bindAddress), port));
        content.addProperty("port", port);
        content.addProperty("token", token);
        return content;
    }

    /// Writes the file atomically: a temporary file with owner-only permissions, then a rename.
    public static void write(Path file, JsonObject content) throws IOException {
        Path folder = file.toAbsolutePath().getParent();
        boolean posix = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");

        if (posix) {
            Files.createDirectories(folder, PosixFilePermissions.asFileAttribute(OWNER_ONLY_FOLDER));
            Files.setPosixFilePermissions(folder, OWNER_ONLY_FOLDER);
        }
        else {
            Files.createDirectories(folder);
        }

        FileAttribute<?>[] attributes = new FileAttribute<?>[0];
        if (posix) {
            attributes = new FileAttribute<?>[] { PosixFilePermissions.asFileAttribute(OWNER_ONLY_FILE) };
        }

        Path temporary = Files.createTempFile(folder, ".handout-", ".tmp", attributes);
        try {
            String json = new GsonBuilder().setPrettyPrinting().create().toJson(content);
            Files.writeString(temporary, json + "\n", StandardCharsets.UTF_8);
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
        finally {
            Files.deleteIfExists(temporary);
        }
    }

    /// The workspace that wrote the file. Absent when there is no file, it cannot be read, or it
    /// names none.
    public static @Nullable String owner(Path file) {
        try {
            JsonElement json = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
            if (json instanceof JsonObject object
                && object.get(WORKSPACE) instanceof JsonPrimitive workspace
                && workspace.isString()) {
                return workspace.getAsString();
            }

            return null;
        }
        catch (IOException | JsonParseException _) {
            return null;
        }
    }

    /// Deletes the file if it exists.
    public static void delete(Path file) throws IOException {
        Files.deleteIfExists(file);
    }

    private static String urlHost(String bindAddress) {
        InetAddress address = InetAddress.ofLiteral(bindAddress);
        if (address.isAnyLocalAddress()) {
            return "127.0.0.1";
        }

        if (address instanceof Inet6Address) {
            return "[" + address.getHostAddress() + "]";
        }

        return address.getHostAddress();
    }
}
