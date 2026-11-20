package net.netzgut.eclipse.mcp.internal.tools.execute;

import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.JUnitRuns;
import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `get_test_results`: the results of a test run of `run_tests`, by its launch.
@NullMarked
public final class GetTestResultsTool extends BaseTool {

    private static final String NAME  = "get_test_results";
    private static final String TITLE = "Get Test Results";

    private static final String DESCRIPTION =
        "Returns the results of a test run that run_tests started, by its launch id such as L5, in the form "
                                              + "run_tests returns them. Use it after a debug run stopped or ran out of time. waitSeconds waits for the "
                                              + "run to end. A run that has not ended returns the tests that finished so far, and says so.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "launch": {"type": "string", "description": "Launch id of the test run, such as L5"},
           "waitSeconds": {"type": "integer", "minimum": 0, "maximum": 1800,
                           "description": "Wait this long for the run to end; default 0"}},
         "required": ["launch"], "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA = RunTestsTool.outputSchema();

    private static final long POLL_MILLIS = 100;

    private final Environment environment;

    public GetTestResultsTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.BUILD, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, CallContext context) throws ToolFailure {
        String id = arguments.string("launch");
        LaunchRegistry.Entry entry = this.environment.launches().find(id);
        if (entry == null) {
            throw new ToolFailure("There is no launch %s. list_launches lists them.".formatted(id));
        }

        JUnitRuns.Live live = this.environment.launches().testRun(entry.launch());
        if (live == null) {
            throw new ToolFailure("%s is no test run that run_tests started.".formatted(id));
        }

        long deadline = System.nanoTime() + arguments.integer("waitSeconds", 0) * 1_000_000_000L;
        while (live.isOver() == false && System.nanoTime() < deadline && context.isCancelled() == false) {
            try {
                Thread.sleep(POLL_MILLIS);
            }
            catch (InterruptedException _) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        if (live.isOver()) {
            live.close();
        }

        return RunTestsTool.result(live.label(),
                                   live.project(),
                                   live.snapshot(),
                                   entry,
                                   false,
                                   true,
                                   null,
                                   this.environment);
    }
}
