package net.netzgut.eclipse.mcp.internal;

import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Function;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.http.McpHttpTransport;
import net.netzgut.eclipse.mcp.internal.http.TransportConfig;
import net.netzgut.eclipse.mcp.internal.protocol.McpServer;
import net.netzgut.eclipse.mcp.internal.settings.Handout;
import net.netzgut.eclipse.mcp.internal.settings.Settings;
import net.netzgut.eclipse.mcp.internal.settings.TokenSource;

/// Starts, stops and restarts the server of one workspace, and keeps its handout file in step.
///
/// [#apply] is the only way in: it stops a running server and starts a new one when the settings say so. A started
/// server writes the handout file. A failed start, disabling and the user's Stop delete it. Stopping on shutdown keeps
/// it, because the token survives a restart. A handout file another workspace wrote under the same label is never
/// written or deleted.
@NullMarked
public final class ServerController {

    /// The state of the server.
    public sealed interface Status {

        record Stopped() implements Status {
        }

        /// Serving at `url`.
        record Running(String url, int port) implements Status {
        }

        /// Not serving, because of `message`. Settings that are valid again restart it.
        record Failed(String message) implements Status {
        }
    }

    /// Why the server did not start, for the error log. It carries no stack trace: the message says it all.
    public static final class StartFailure extends Exception {

        private static final long serialVersionUID = 1L;

        StartFailure(String message) {
            super("The MCP server did not start: " + message, null, false, false);
        }
    }

    private final TokenSource                   tokens;
    private final Path                          home;
    private final String                        workspace;
    private final Function<Settings, McpServer> servers;
    private final Consumer<Throwable>           errorLog;
    private final Runnable                      onReset;
    private final List<Consumer<Status>>        listeners = new CopyOnWriteArrayList<>();

    private @Nullable McpHttpTransport transport;
    private @Nullable Settings         applied;
    private @Nullable Path             handoutFile;
    private Status                     status = new Status.Stopped();

    /// @param tokens holds the workspace's token
    /// @param home the user's home folder; the handout file goes below it
    /// @param workspace the folder of this Eclipse workspace, written into the handout file
    /// @param servers builds the MCP server for given settings
    /// @param errorLog receives unexpected exceptions
    public ServerController(TokenSource tokens,
                            Path home,
                            String workspace,
                            Function<Settings, McpServer> servers,
                            Consumer<Throwable> errorLog) {
        this(tokens, home, workspace, servers, errorLog, () -> {
        });
    }

    /// @param onReset runs when the user stops the server or the token is replaced, such as to forget approved
    ///            clients
    public ServerController(TokenSource tokens,
                            Path home,
                            String workspace,
                            Function<Settings, McpServer> servers,
                            Consumer<Throwable> errorLog,
                            Runnable onReset) {
        this.tokens = tokens;
        this.home = home;
        this.workspace = workspace;
        this.servers = servers;
        this.errorLog = errorLog;
        this.onReset = onReset;
    }

    /// Makes the server match the settings and returns the new status.
    ///
    /// A running server restarts only when enabled, bind address, port or label change. Token and origins change in
    /// place, so calls in flight go on. Everything else is read on every request anyway.
    ///
    /// The handout file exists only while the server runs: every failed start deletes it. A failed bind also replaces
    /// the token, because a client may have sent it to whatever holds the port.
    public synchronized Status apply(Settings settings) {
        McpHttpTransport running = this.transport;
        Settings previous = this.applied;
        if (running != null
            && previous != null
            && sameAddress(previous, settings)
            && settings.enabled()
            && settings.problems().isEmpty()) {
            try {
                return reconfigure(running, settings, this.tokens.token());
            }
            catch (TokenSource.TokenException _) {
                // Restart below, which reports the failure
            }
        }

        stopTransport();

        if (settings.enabled() == false) {
            deleteHandouts(settings.label());
            return publish(new Status.Stopped());
        }

        if (isSupported(System.getProperty("os.name", "")) == false) {
            deleteHandouts(settings.label());
            return publish(new Status.Failed("The MCP server supports Eclipse on macOS and Linux only."));
        }

        List<String> problems = settings.problems();
        if (problems.isEmpty() == false) {
            deleteHandouts(settings.label());
            return publish(new Status.Failed(String.join(". ", problems)));
        }

        Path file = Handout.path(this.home, settings.label());
        String owner = Handout.owner(file);
        if (owner != null && owner.equals(this.workspace) == false) {
            deleteHandouts(null);
            return publish(new Status.Failed(("The label %s is used by the workspace %s. Choose another label in "
                                              + "Preferences > MCP Server.").formatted(settings.label(), owner)));
        }

        String token;
        try {
            token = this.tokens.token();
        }
        catch (TokenSource.TokenException e) {
            deleteHandouts(settings.label());
            return publish(new Status.Failed(Objects.requireNonNullElse(e.getMessage(), e.toString())));
        }

        InetAddress bindAddress = InetAddress.ofLiteral(settings.bindAddress());
        if (isOnThisMachine(bindAddress) == false) {
            deleteHandouts(settings.label());
            return publish(new Status.Failed(("%s is not an address of this machine. Bring its network interface "
                                              + "up, such as docker0, or choose another bind address in "
                                              + "Preferences > MCP Server.").formatted(settings.bindAddress())));
        }

        TransportConfig config =
            TransportConfig.of(bindAddress, settings.port(), token, Set.copyOf(settings.allowedOrigins()));

        McpHttpTransport started;
        try {
            started = McpHttpTransport.start(config, this.servers.apply(settings), this.errorLog);
        }
        catch (BindException _) {
            deleteHandouts(settings.label());
            replaceToken();
            String message =
                "Port %d on %s is in use. Choose another port in Preferences > MCP Server.".formatted(settings.port(),
                                                                                                      settings.bindAddress());
            return publish(new Status.Failed(message));
        }
        catch (IOException e) {
            deleteHandouts(settings.label());
            return publish(new Status.Failed("The server cannot start: " + e.getMessage()));
        }

        this.transport = started;
        this.applied = settings;

        JsonObject handout =
            Handout.content(settings.label(), this.workspace, settings.bindAddress(), started.port(), token);
        writeHandout(file, handout);

        return publish(new Status.Running(handout.get("url").getAsString(), started.port()));
    }

    /// Replaces the token, then applies the settings, so a running server and the handout file use the new one.
    public synchronized Status regenerateToken(Settings settings) throws TokenSource.TokenException {
        this.tokens.regenerate();
        reset();
        return apply(settings);
    }

    /// The current token. Creates one on first use.
    public String token() throws TokenSource.TokenException {
        return this.tokens.token();
    }

    /// Stops the server and keeps the handout file. Used when Eclipse shuts down.
    ///
    /// The token survives the shutdown, so the file stays valid for the next start.
    public synchronized void stop() {
        stopTransport();
        publish(new Status.Stopped());
    }

    /// Stops the server at the user's request and deletes the handout file. The workspace stays enabled.
    public synchronized Status stopServing() {
        stopTransport();
        deleteHandouts(null);
        reset();
        return publish(new Status.Stopped());
    }

    public synchronized Status status() {
        return this.status;
    }

    /// Registers a listener that receives every new status, on the thread that changed it.
    public void addListener(Consumer<Status> listener) {
        this.listeners.add(listener);
    }

    public void removeListener(Consumer<Status> listener) {
        this.listeners.remove(listener);
    }

    private void stopTransport() {
        McpHttpTransport running = this.transport;
        if (running != null) {
            running.close();
            this.transport = null;
        }

        this.applied = null;
    }

    /// Changes token and origins of the running server, and rewrites the handout file with the token.
    private Status reconfigure(McpHttpTransport running, //
                               Settings settings,
                               String token) {
        running.reconfigure(token, Set.copyOf(settings.allowedOrigins()));

        this.applied = settings;

        JsonObject handout =
            Handout.content(settings.label(), this.workspace, settings.bindAddress(), running.port(), token);
        writeHandout(Handout.path(this.home, settings.label()), handout);

        return publish(new Status.Running(handout.get("url").getAsString(), running.port()));
    }

    /// Whether the server can keep listening where it does: same bind address, port and label.
    private static boolean sameAddress(Settings previous, //
                                       Settings next) {
        return previous.bindAddress().equals(next.bindAddress())
               && previous.port() == next.port()
               && previous.label().equals(next.label());
    }

    /// Whether an address belongs to a network interface of this machine. Wildcard and loopback always do. When the
    /// interfaces cannot be read, the bind attempt decides.
    private static boolean isOnThisMachine(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()) {
            return true;
        }

        try {
            return NetworkInterface.getByInetAddress(address) != null;
        }
        catch (SocketException e) {
            return true;
        }
    }

    /// Writes the new file and deletes the previous one when the label changed its name.
    private void writeHandout(Path file, JsonObject content) {
        Path previous = this.handoutFile;
        try {
            Handout.write(file, content);
            this.handoutFile = file;

            if (previous != null && previous.equals(file) == false) {
                Handout.delete(previous);
            }
        }
        catch (IOException e) {
            this.errorLog.accept(e);
        }
    }

    /// Deletes the file written last and the file of `label`, which may stem from an earlier session. A file another
    /// workspace wrote is left alone.
    private void deleteHandouts(@Nullable String label) {
        Path previous = this.handoutFile;
        this.handoutFile = null;
        if (previous != null) {
            deleteOwnHandout(previous);
        }

        if (label != null && Handout.fileName(label).isEmpty() == false) {
            deleteOwnHandout(Handout.path(this.home, label));
        }
    }

    private void deleteOwnHandout(Path file) {
        String owner = Handout.owner(file);
        if (owner != null && owner.equals(this.workspace) == false) {
            return;
        }

        try {
            Handout.delete(file);
        }
        catch (IOException e) {
            this.errorLog.accept(e);
        }
    }

    /// Runs [#onReset]. A failure is logged and changes nothing else.
    private void reset() {
        try {
            this.onReset.run();
        }
        catch (RuntimeException e) {
            this.errorLog.accept(e);
        }
    }

    /// Whether the server runs on an operating system: macOS and Linux. Path mapping assumes `/` paths.
    static boolean isSupported(String osName) {
        return osName.toLowerCase(Locale.ROOT).startsWith("windows") == false;
    }

    /// Replaces the token after a failed bind. A failure is logged; the start failed anyway.
    private void replaceToken() {
        try {
            this.tokens.regenerate();
            reset();
        }

        catch (TokenSource.TokenException e) {
            this.errorLog.accept(e);
        }
    }

    private Status publish(Status newStatus) {
        this.status = newStatus;
        if (newStatus instanceof Status.Failed(String message)) {
            this.errorLog.accept(new StartFailure(message));
        }

        this.listeners.forEach(listener -> listener.accept(newStatus));

        return newStatus;
    }
}
