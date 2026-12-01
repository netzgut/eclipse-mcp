package net.netzgut.eclipse.mcp.internal.tools.debug;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.model.IThread;
import org.eclipse.jdt.debug.core.IJavaDebugTarget;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Debugger;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Stepping;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Stops;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `resume`: resumes or steps the thread of a stop and waits for the next stop.
@NullMarked
public final class ResumeTool extends BaseTool {

    private static final String NAME  = "resume";
    private static final String TITLE = "Resume";

    private static final String DESCRIPTION =
        "Resumes the thread of a stop, such as S7, and waits for the next stop. action is resume, the default, "
                                              + "step_over (the next line in this method), step_into (into the call on this line) or step_return (back "
                                              + "to the caller) or drop_to_frame (pop the frames down to frame and run its method again from the start). "
                                              + "Side effects of a dropped frame stay, such as changed fields or written files. A step waits for its own thread; resume waits for the next new stop in any thread of "
                                              + "the launch. The result is the new stop as get_stack shows it, or that the launch still runs or has "
                                              + "ended, and lists the launch's other open stops. Steps skip what Eclipse's step filters name; drop_to_frame does not. "
                                              + "Cancelling ends the wait, not the launch.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "stop": {"type": "string", "description": "A stop, such as S7"},
           "action": {"type": "string", "enum": ["resume", "step_over", "step_into", "step_return", "drop_to_frame"],
                      "description": "Default resume"},
           "frame": {"type": "integer", "minimum": 0,
                     "description": "drop_to_frame only: the frame whose method runs again; 0 is the top"},
           "waitSeconds": {"type": "integer", "minimum": 0, "maximum": 1800,
                           "description": "Wait this long for the next stop; default 30"}},
         "required": ["stop"], "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA = JsonParser
                                                              .parseString("""
                                                                           {"type": "object", "properties": {
                                                                              """
                                                                           + DebugTools.HOT_CODE_REPLACE_PROPERTY
                                                                           + """
                                                                                "launch": {"type": "string"},
                                                                                "state": {"type": "string", "enum": ["stopped", "running", "ended"]},
                                                                                "stop": %s,
                                                                                "exitCode": {"type": "integer"},
                                                                                "testRun": {"type": "boolean", "description": "The launch is a test run; get_test_results reads its results"},
                                                                                "note": {"type": "string", "description": "What drop_to_frame did not undo"},
                                                                                "otherStops": {"type": "array", "items": {"type": "string"},
                                                                                               "description": "Other open stops of the launch"}},
                                                                              "required": ["launch", "state", "otherStops"]}
                                                                             """.formatted(StopJson.STOP_SCHEMA))
                                                              .getAsJsonObject();

    private static final int DEFAULT_WAIT_SECONDS = 30;

    static final String DROPPED =
        "Dropping to a frame undoes no side effect: changed fields, written files and other effects of the dropped "
                                  + "frames stay.";

    /// How often a step that ended in a filtered class is stepped out of again.
    private static final int FILTER_RETRIES = 10;

    private final Environment environment;

    public ResumeTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.DEBUG, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, CallContext context) throws ToolFailure {
        Debugger debugger = this.environment.debugger();
        Stops.Stop stop = DebugTools.stop(arguments.string("stop"), debugger);
        Stepping.Action action = action(arguments.optionalString("action"));
        Duration wait = Duration.ofSeconds(arguments.integer("waitSeconds", DEFAULT_WAIT_SECONDS));

        Integer frame = arguments.optionalInteger("frame");
        if (action == Stepping.Action.DROP_TO_FRAME) {
            if (frame == null) {
                throw new ToolFailure("drop_to_frame needs frame, the index of the frame whose method runs again.");
            }

            String refusal;
            try {
                refusal = Stepping.dropRefusal(stop, frame);
            }
            catch (DebugException e) {
                throw new ToolFailure("Eclipse could not read the frames of %s: %s".formatted(stop.id(),
                                                                                              e.getStatus().getMessage()));
            }
            if (refusal != null) {
                throw new ToolFailure(refusal);
            }
        }
        else if (frame != null) {
            throw new ToolFailure("frame applies to drop_to_frame only.");
        }

        if (Stepping.can(stop, action) == false) {
            throw new ToolFailure("The thread of %s cannot %s here, such as in a native method or an obsolete frame.".formatted(stop.id(),
                                                                                                                                action.name()
                                                                                                                                      .toLowerCase(Locale.ROOT)
                                                                                                                                      .replace('_',
                                                                                                                                               ' ')));
        }

        LaunchRegistry.Entry entry = debugger.launches().entry(stop.launch());
        if (entry == null) {
            throw new ToolFailure("The launch of %s is no longer known.".formatted(stop.id()));
        }

        Set<String> known = new HashSet<>();
        debugger.stops().of(stop.launch()).forEach(open -> known.add(open.id()));
        IThread only = action.isStep() ? stop.thread() : null;

        IJavaDebugTarget target = (IJavaDebugTarget) stop.thread().getDebugTarget();
        boolean filtersWereOn = target.isStepFiltersEnabled();
        Stops.Stop next;
        try {
            if (action.isStep()) {
                target.setStepFiltersEnabled(action.usesStepFilters());
            }

            Stepping.start(stop, action, frame == null ? 0 : frame);
            next = debugger.stops().awaitNew(stop.launch(), known, only, wait, context::isCancelled);

            int retries = 0;
            while (next != null
                   && action.usesStepFilters()
                   && retries < FILTER_RETRIES
                   && Stepping.isFiltered(next, target.getStepFilters())) {
                known.add(next.id());
                next.thread().stepReturn();
                next = debugger.stops().awaitNew(stop.launch(), known, only, wait, context::isCancelled);
                retries++;
            }

            if (next != null && next.reason().kind() == Stops.Kind.STEP) {
                debugger.hold(List.of(next));
            }
        }
        catch (DebugException e) {
            throw new ToolFailure("Eclipse could not %s %s: %s".formatted(action.name().toLowerCase(Locale.ROOT),
                                                                          stop.id(),
                                                                          e.getStatus().getMessage()));
        }
        catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            return ToolResult.error("Interrupted.");
        }
        finally {
            if (action.isStep()) {
                target.setStepFiltersEnabled(filtersWereOn);
            }
        }

        ToolResult result = result(entry, next, debugger, wait);
        if (action == Stepping.Action.DROP_TO_FRAME) {
            result = dropped(result);
        }

        return DebugTools.withHotCodeReplace(result, entry.launch(), debugger);
    }

    private ToolResult result(LaunchRegistry.Entry entry, Stops.@Nullable Stop next, Debugger debugger, Duration wait) {
        JsonObject json = new JsonObject();
        json.addProperty("launch", entry.id());
        StringBuilder text = new StringBuilder();

        if (next != null) {
            json.addProperty("state", "stopped");
            JsonArray rendered = DebugTools.stops(List.of(next), this.environment.paths(), debugger, text);
            if (rendered.isEmpty() == false) {
                json.add("stop", rendered.get(0));
            }
            text.insert(0, "Stopped again:");
        }
        else if (entry.launch().isTerminated()) {
            json.addProperty("state", "ended");
            Integer exitCode = entry.exitCode();
            text.append("%s has ended".formatted(entry.id()));
            if (exitCode != null) {
                json.addProperty("exitCode", exitCode);
                text.append(" with exit code ").append(exitCode);
            }
            text.append('.');
            if (debugger.launches().testRun(entry.launch()) != null) {
                json.addProperty("testRun", true);
                text.append(" get_test_results with launch %s reads its results.".formatted(entry.id()));
            }
        }
        else {
            json.addProperty("state", "running");
            text.append(("%s still runs after %d seconds. get_stack with waitSeconds waits for its next stop.").formatted(entry.id(),
                                                                                                                          wait.toSeconds()));
        }

        List<String> others = new ArrayList<>();
        for (Stops.Stop open : debugger.stops().of(entry.launch())) {
            if (next == null || open.id().equals(next.id()) == false) {
                others.add(open.id());
            }
        }

        JsonArray otherStops = new JsonArray();
        others.forEach(otherStops::add);
        json.add("otherStops", otherStops);
        if (others.isEmpty() == false) {
            text.append("\nOther open stops: ").append(String.join(", ", others)).append('.');
        }

        return ToolResult.of(text.toString(), json);
    }

    /// The result with the note that dropping to a frame undoes no side effect.
    private static ToolResult dropped(ToolResult result) {
        JsonObject json = result.structuredContent() instanceof JsonObject object ? object.deepCopy() : new JsonObject();
        json.addProperty("note", DROPPED);
        return new ToolResult(result.text() + "\n" + DROPPED, json, result.isError());
    }

    private static Stepping.Action action(@Nullable String name) {
        if (name == null) {
            return Stepping.Action.RESUME;
        }

        return Stepping.Action.valueOf(name.toUpperCase(Locale.ROOT));
    }
}
