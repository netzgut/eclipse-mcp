package net.netzgut.eclipse.mcp.internal.tools.debug;

import java.time.Duration;
import java.util.List;

import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.model.IStackFrame;
import org.eclipse.jdt.debug.core.IJavaStackFrame;
import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.debug.ElementReader;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Evaluations;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Stops;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Values;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `evaluate`: a Java expression in a frame of a stop, run in the debugged JVM.
///
/// A stop from a suspend is refused: the JVM allows method calls only in a thread stopped by a breakpoint or a step.
@NullMarked
public final class EvaluateTool extends BaseTool {

    private static final String NAME  = "evaluate";
    private static final String TITLE = "Evaluate";

    private static final String DESCRIPTION =
        "Evaluates a Java expression in a stack frame of a stop, such as S7; frame 0 is the top. The expression "
                                              + "sees the frame's locals, this, fields and classpath. It runs in the debugged JVM, so side effects such as "
                                              + "an assignment or a call are real. Breakpoints do not stop it. The result is rendered like a variable and "
                                              + "named, such as $1; get_variables expands it with path $1 until the stop ends. A stop from suspend is "
                                              + "refused, because the JVM cannot call methods in such a thread. timeoutSeconds ends an evaluation that "
                                              + "runs too long.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "stop": {"type": "string", "description": "A stop, such as S7"},
           "frame": {"type": "integer", "minimum": 0, "description": "Stack frame index, 0 for the top; default 0"},
           "expression": {"type": "string", "description": "A Java expression, such as items.size() * 2"},
           "timeoutSeconds": {"type": "integer", "minimum": 1, "maximum": 1800,
                              "description": "End the evaluation after this long; default %d"}},
         "required": ["stop", "expression"], "additionalProperties": false}
        """.formatted(Evaluations.DEFAULT_TIMEOUT.toSeconds());

    private static final JsonObject OUTPUT_SCHEMA = JsonParser.parseString("""
                                                                           {"type": "object", "properties": {
                                                                              """
                                                                           + DebugTools.HOT_CODE_REPLACE_PROPERTY
                                                                           + """
                                                                                "stop": {"type": "string"}, "frame": {"type": "integer"}, "expression": {"type": "string"},
                                                                                "name": {"type": "string", "description": "The result's name for get_variables, such as $1"},
                                                                                "value": %s,
                                                                                "noValue": {"type": "boolean", "description": "The expression has no value, such as a void call"},
                                                                                "exception": {"type": "string", "description": "The type of the exception the expression threw"},
                                                                                "message": {"type": "string", "description": "The message of that exception"},
                                                                                "timedOut": {"type": "boolean"}},
                                                                              "required": ["stop", "frame", "expression"]}
                                                                             """
           .formatted(VariableJson.VARIABLE_SCHEMA)).getAsJsonObject();

    private final Environment environment;

    public EvaluateTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.DEBUG, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, CallContext context) throws ToolFailure {
        Stops.Stop stop = DebugTools.stop(arguments.string("stop"), this.environment.debugger());
        int index = arguments.integer("frame", 0);
        String expression = arguments.string("expression");
        Integer seconds = arguments.optionalInteger("timeoutSeconds");
        Duration timeout = seconds == null ? Evaluations.DEFAULT_TIMEOUT : Duration.ofSeconds(seconds);

        if (stop.reason().kind() == Stops.Kind.SUSPEND) {
            throw new ToolFailure(("%s comes from a suspend. The JVM calls methods only in a thread stopped by a "
                                   + "breakpoint or a step, so evaluate cannot run there. get_variables still reads "
                                   + "it.").formatted(stop.id()));
        }

        IJavaStackFrame frame;
        try {
            IStackFrame[] frames = stop.thread().getStackFrames();
            if (index >= frames.length || frames[index] instanceof IJavaStackFrame == false) {
                throw new ToolFailure("%s has %d frames; frame %d does not exist.".formatted(stop.id(),
                                                                                             frames.length,
                                                                                             index));
            }

            frame = (IJavaStackFrame) frames[index];
        }
        catch (DebugException e) {
            throw new ToolFailure("Eclipse could not read the frames of %s: %s".formatted(stop.id(),
                                                                                          e.getStatus().getMessage()));
        }

        JsonObject json = new JsonObject();
        json.addProperty("stop", stop.id());
        json.addProperty("frame", index);
        json.addProperty("expression", expression);

        ToolResult result;
        try (ElementReader elements =
            this.environment.debugger().evaluations().elements(stop, frame, context::isCancelled)) {
            Evaluations.Outcome outcome;
            try {
                outcome = this.environment.debugger().evaluations()
                                          .evaluate(stop, frame, expression, timeout, context::isCancelled, elements);
            }
            catch (DebugException e) {
                throw new ToolFailure("Eclipse could not evaluate in %s: %s".formatted(stop.id(),
                                                                                       e.getStatus().getMessage()));
            }

            result = switch (outcome) {
                case Evaluations.Outcome.Value(String name, Values.Slot slot) -> value(name, slot, json);
                case Evaluations.Outcome.NoValue() -> {
                    json.addProperty("noValue", true);
                    yield ToolResult.of("%s has no value.".formatted(expression), json);
                }
                case Evaluations.Outcome.Invalid(List<String> errors) -> throw new ToolFailure("The expression does not compile in this frame:\n"
                                                                                               + String.join("\n",
                                                                                                             errors));
                case Evaluations.Outcome.Threw threw -> threw(threw, json);
                case Evaluations.Outcome.TimedOut(boolean ended) -> {
                    json.addProperty("timedOut", true);
                    String text = "The evaluation ran longer than %d seconds".formatted(timeout.toSeconds());
                    text += ended ? ". It was asked to end; a method call in progress runs until it returns."
                                  : ". Eclipse could not end it; the thread may still run it.";
                    yield new ToolResult(text, json, true);
                }
            };
        }

        return DebugTools.withHotCodeReplace(result, stop.launch(), this.environment.debugger());
    }

    private static ToolResult value(String name, //
                                    Values.Slot slot,
                                    JsonObject json) throws ToolFailure {
        try {
            Values.Node node = Values.render(List.of(slot), 1).getFirst();
            json.addProperty("name", name);
            json.add("value", VariableJson.json(node));

            StringBuilder text = new StringBuilder("%s in %s frame %d:".formatted(json.get("expression").getAsString(),
                                                                                  json.get("stop").getAsString(),
                                                                                  json.get("frame").getAsInt()));
            VariableJson.text(List.of(node), "", text);
            Integer size = node.size();
            if (size != null && size > 0) {
                text.append("\nget_variables with path ").append(name).append(" expands it.");
            }

            return ToolResult.of(text.toString(), json);
        }
        catch (DebugException e) {
            throw new ToolFailure("Eclipse could not read the result: " + e.getStatus().getMessage());
        }
    }

    private static ToolResult threw(Evaluations.Outcome.Threw threw, //
                                    JsonObject json) {
        String exception = threw.exception();
        String message = threw.message();
        if (exception == null) {
            return new ToolResult("The evaluation failed: " + threw.detail(), json, true);
        }

        json.addProperty("exception", exception);
        if (message != null) {
            json.addProperty("message", message);
        }

        String text = "The expression threw %s%s".formatted(exception, message == null ? "." : ": " + message);
        return new ToolResult(text, json, true);
    }
}
