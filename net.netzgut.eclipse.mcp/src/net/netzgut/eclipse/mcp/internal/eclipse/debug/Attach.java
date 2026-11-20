package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.time.Duration;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.model.IDisconnect;
import org.eclipse.jdt.launching.IJavaLaunchConfigurationConstants;
import org.eclipse.jdt.launching.IVMConnector;
import org.eclipse.jdt.launching.JavaRuntime;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Attaching to a running JVM through a _Remote Java Application_ configuration.
///
/// The agent may attach to a JVM on this machine only. A launch that attached has no process of its own, so ending it
/// means disconnecting, and the JVM keeps running.
@NullMarked
public final class Attach {

    /// How long [#disconnect] waits for the launch to end.
    public static final Duration DISCONNECT_WAIT = Duration.ofSeconds(10);

    /// The hosts the agent may attach to.
    public static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1");

    private static final String HOST_KEY    = "hostname";
    private static final long   POLL_MILLIS = 50;

    /// Why the agent may not launch the configuration, or null when it may. Any configuration other than a _Remote Java
    /// Application_ is allowed here.
    public static @Nullable String refusal(ILaunchConfiguration configuration) throws CoreException {
        String type = configuration.getType().getIdentifier();
        if (IJavaLaunchConfigurationConstants.ID_REMOTE_JAVA_APPLICATION.equals(type) == false) {
            return null;
        }

        IVMConnector fallback = JavaRuntime.getDefaultVMConnector();
        String connector = configuration.getAttribute(IJavaLaunchConfigurationConstants.ATTR_VM_CONNECTOR,
                                                      fallback == null ? "" : fallback.getIdentifier());
        Map<String, String> arguments =
            configuration.getAttribute(IJavaLaunchConfigurationConstants.ATTR_CONNECT_MAP, Map.<String, String> of());

        return refusal(configuration.getName(), connector, arguments.get(HOST_KEY));
    }

    /// Why the agent may not attach with the connector to the host, or null when it may.
    static @Nullable String refusal(String name, //
                                    String connector,
                                    @Nullable String host) {
        if (IJavaLaunchConfigurationConstants.ID_SOCKET_ATTACH_VM_CONNECTOR.equals(connector) == false) {
            return "%s does not attach through a socket. The agent may only attach to a JVM on localhost.".formatted(name);
        }

        if (host == null || LOCAL_HOSTS.contains(host.trim()) == false) {
            return "%s attaches to the host %s. The agent may only attach to localhost or 127.0.0.1.".formatted(name,
                                                                                                                host == null ? "(none)"
                                                                                                                             : host);
        }

        return null;
    }

    /// Whether the launch attached to a JVM it did not start: it has no process and can disconnect.
    public static boolean isAttached(ILaunch launch) {
        return launch.getProcesses().length == 0
               && launch instanceof IDisconnect disconnect
               && disconnect.canDisconnect();
    }

    /// Disconnects the launch from its JVM and waits up to [#DISCONNECT_WAIT] for it to end. The JVM resumes and keeps
    /// running.
    ///
    /// @return whether the launch ended in time
    public static boolean disconnect(ILaunch launch) throws DebugException {
        if (launch.isTerminated()) {
            return true;
        }

        if (launch instanceof IDisconnect disconnect && disconnect.canDisconnect()) {
            disconnect.disconnect();
        }

        long deadline = System.nanoTime() + DISCONNECT_WAIT.toNanos();
        while (launch.isTerminated() == false && System.nanoTime() < deadline) {
            try {
                Thread.sleep(POLL_MILLIS);
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return launch.isTerminated();
            }
        }

        return launch.isTerminated();
    }

    private Attach() {
        // Static functions only
    }
}
