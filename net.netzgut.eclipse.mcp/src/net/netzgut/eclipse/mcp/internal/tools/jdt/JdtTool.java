package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.time.Duration;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.OperationCanceledException;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.Jobs;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// A tool on the Java model. It runs on the calling thread with a monitor that stops when the
/// client goes away or the call's time runs out: [Jobs#READ_TIMEOUT] for a read tool, unless it
/// takes `timeoutSeconds`.
///
/// A [CoreException] becomes a [ToolFailure] with its status message.
@NullMarked
abstract class JdtTool extends BaseTool {

    private final Environment environment;

    /// A read tool.
    JdtTool(Environment environment,
            String name,
            String title,
            String description,
            String inputSchema,
            @Nullable JsonObject outputSchema) {
        this(environment, Tier.READ, name, title, description, inputSchema, outputSchema);
    }

    JdtTool(Environment environment,
            Tier tier,
            String name,
            String title,
            String description,
            String inputSchema,
            @Nullable JsonObject outputSchema) {
        super(name, title, description, tier, inputSchema, outputSchema);
        this.environment = environment;
    }

    @Override
    protected final ToolResult run(Arguments arguments, CallContext context) throws ToolFailure {
        Duration defaultTimeout = Jobs.DEFAULT_TIMEOUT;
        if (tier() == Tier.READ) {
            defaultTimeout = Jobs.READ_TIMEOUT;
        }

        Jobs.Deadline deadline = Jobs.deadline(arguments.optionalInteger("timeoutSeconds"), defaultTimeout);
        JdtCall call = new JdtCall(arguments, this.environment.paths(), this.environment.build(), context, deadline);
        try {
            return query(call);
        }
        catch (OperationCanceledException _) {
            if (deadline.passed()) {
                return ToolResult.error("Stopped: the time ran out. Narrow the request, or pass a larger "
                                        + "timeoutSeconds where the tool takes one.");
            }

            return ToolResult.error("Cancelled.");
        }
        catch (CoreException e) {
            throw new ToolFailure("Eclipse could not read the Java model: " + e.getStatus().getMessage());
        }
    }

    /// Answers the call.
    protected abstract ToolResult query(JdtCall call) throws ToolFailure, CoreException;
}
