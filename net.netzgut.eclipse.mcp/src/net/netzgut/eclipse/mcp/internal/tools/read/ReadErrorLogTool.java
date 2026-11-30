package net.netzgut.eclipse.mcp.internal.tools.read;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import net.netzgut.eclipse.mcp.internal.eclipse.log.LogEntry;
import net.netzgut.eclipse.mcp.internal.eclipse.log.LogFile;
import net.netzgut.eclipse.mcp.internal.eclipse.log.LogMark;
import net.netzgut.eclipse.mcp.internal.eclipse.log.LogParser;
import net.netzgut.eclipse.mcp.internal.eclipse.log.SecretMask;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.ListResult;
import net.netzgut.eclipse.mcp.internal.tools.Page;

/// `read_error_log`: entries of the Eclipse error log, newest first, with secrets masked. Refuses while the preference
/// "The agent may read the error log" is off.
@NullMarked
public final class ReadErrorLogTool extends BaseTool {

    static final int DEFAULT_LIMIT        = 20;
    static final int DEFAULT_STACK_FRAMES = 20;

    private static final String NAME  = "read_error_log";
    private static final String TITLE = "Read Error Log";

    private static final String DESCRIPTION =
        "Reads entries of the Eclipse error log, newest first, with their stack traces and child entries. "
                                              + "Secrets such as passwords and tokens are masked. Every result has a mark for the end "
                                              + "of the log: pass it as mark later to read only newer entries, and call with limit: 0 to "
                                              + "get only the mark, such as before a step that may fail. Works only when the user "
                                              + "turned on \"The agent may read the error log\" in Preferences > MCP Server.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "severity": {"type": "string", "enum": ["error", "warning", "info"],
                        "description": "Lowest severity to include; default warning"},
           "plugin": {"type": "string", "description": "Only entries of this plug-in id, such as org.eclipse.m2e.core"},
           "since": {"type": "string",
                     "description": "Only entries after this ISO-8601 time; without a zone it is local time, as in the log"},
           "mark": {"type": "string", "description": "A mark from an earlier call: only entries written after it"},
           "limit": {"type": "integer", "minimum": 0, "maximum": 100,
                     "description": "At most this many entries; default 20. 0 returns only the mark"},
           "stackFrames": {"type": "integer", "minimum": 0, "maximum": 200,
                           "description": "Frames kept per throwable of a stack trace; default 20"},
           "cursor": {"type": "string", "description": "From a previous call, to get the next page"}},
         "additionalProperties": false}
        """;

    private static final String ENTRY_SCHEMA =
        """
        {"type": "object", "properties": {
           "time": {"type": "string", "description": "Local time, ISO-8601"},
           "severity": {"type": "string", "enum": ["error", "warning", "info"]},
           "plugin": {"type": "string"},
           "code": {"type": "integer"},
           "message": {"type": "string"},
           "stack": {"type": "array", "items": {"type": "string"}},
           "children": {"type": "array", "items": {"type": "object"}, "description": "Child entries, of the same shape"}},
         "required": ["severity", "plugin", "message"]}
        """;

    private static final JsonObject OUTPUT_SCHEMA = outputSchema();

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    private final Environment               environment;
    private final Supplier<@Nullable Path>   logFile;
    private final Supplier<@Nullable String> token;

    /// @param logFile the location of the log file, absent when Eclipse has none
    /// @param token the server's bearer token, which is masked wherever it appears; absent when there is none
    public ReadErrorLogTool(Environment environment, //
                            Supplier<@Nullable Path> logFile,
                            Supplier<@Nullable String> token) {
        super(NAME, TITLE, DESCRIPTION, Tier.READ, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
        this.logFile = logFile;
        this.token = token;
    }

    @Override
    protected ToolResult run(Arguments arguments, //
                             CallContext context) throws ToolFailure {
        if (this.environment.settings().get().agentMayReadErrorLog() == false) {
            throw new ToolFailure("Reading the error log needs \"The agent may read the error log\" in Preferences > MCP Server.");
        }

        LogEntry.Severity minimum = severity(arguments.optionalString("severity"));
        String plugin = arguments.optionalString("plugin");
        LocalDateTime since = since(arguments.optionalString("since"));
        LogMark mark = mark(arguments.optionalString("mark"));
        int limit = arguments.integer("limit", DEFAULT_LIMIT);
        int stackFrames = arguments.integer("stackFrames", DEFAULT_STACK_FRAMES);

        LogFile.Read read = read(mark);
        String endToken = read.end().token();
        if (limit == 0) {
            ListResult<LogEntry> result = ListResult.of(Page.all(List.<LogEntry> of()), "entries") //
                                                    .summary("Log mark %s.".formatted(endToken)) //
                                                    .extra("mark", new JsonPrimitive(endToken));
            String note = read.note();
            if (note != null) {
                result.note(note);
            }

            return result.build();
        }

        List<LogEntry> entries = new ArrayList<>(LogParser.parse(read.text()));
        List<LogEntry> matching = entries.reversed() //
                                         .stream() //
                                         .filter(entry -> entry.severity().compareTo(minimum) >= 0) //
                                         .filter(entry -> plugin == null || entry.plugin().equals(plugin)) //
                                         .filter(entry -> isAfter(entry, since)) //
                                         .toList();

        Page<LogEntry> page = Page.of(matching, arguments, limit);
        SecretMask mask = new SecretMask(this.token.get());
        List<LogEntry> shown = page.items() //
                                   .stream() //
                                   .map(entry -> entry.cutStacks(stackFrames).mapText(mask::mask)) //
                                   .toList();
        Page<LogEntry> masked = new Page<>(shown, page.offset(), page.total(), page.nextCursor(), page.shrunk());

        String summary = "%d %s of severity %s and up%s.".formatted(matching.size(),
                                                                    matching.size() == 1 ? "entry" : "entries",
                                                                    minimum.label(),
                                                                    mark == null ? "" : " since the mark");
        ListResult<LogEntry> result = ListResult.of(masked, "entries") //
                                                .summary(summary) //
                                                .line(ReadErrorLogTool::line) //
                                                .json(ReadErrorLogTool::json) //
                                                .extra("mark", new JsonPrimitive(endToken))
                                                .extra("masked", new JsonPrimitive(mask.count()));
        String note = read.note();
        if (note != null) {
            result.note(note);
        }
        if (mask.count() > 0) {
            result.note("Masked %d secret%s.".formatted(mask.count(), mask.count() == 1 ? "" : "s"));
        }

        result.note("Pass mark: \"%s\" to read only entries written after this call.".formatted(endToken));
        return result.build();
    }

    /// Whether `entry` was written after `since`. An entry without a time is kept, and so is every entry without
    /// `since`.
    private static boolean isAfter(LogEntry entry, //
                                   @Nullable LocalDateTime since) {
        LocalDateTime time = entry.time();
        return since == null || time == null || time.isAfter(since);
    }

    private LogFile.Read read(@Nullable LogMark mark) throws ToolFailure {
        Path file = this.logFile.get();
        if (file == null) {
            return new LogFile.Read("", LogMark.START, null);
        }

        try {
            return LogFile.read(file, mark);
        }
        catch (IOException e) {
            throw new ToolFailure("Cannot read the error log: " + e.getMessage());
        }
    }

    private static LogEntry.Severity severity(@Nullable String name) {
        if (name == null) {
            return LogEntry.Severity.WARNING;
        }

        return LogEntry.Severity.valueOf(name.toUpperCase(Locale.ROOT));
    }

    private static @Nullable LogMark mark(@Nullable String token) throws ToolFailure {
        if (token == null) {
            return null;
        }

        LogMark mark = LogMark.decode(token);
        if (mark == null) {
            throw new ToolFailure("Unknown mark. Pass a mark from an earlier read_error_log call, or none.");
        }

        return mark;
    }

    /// The time `since` names, as local time. A time with an offset is converted to the local zone.
    static @Nullable LocalDateTime since(@Nullable String text) throws ToolFailure {
        if (text == null) {
            return null;
        }

        try {
            return OffsetDateTime.parse(text).atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
        }
        catch (DateTimeParseException _) {
            // Try without an offset
        }

        try {
            return LocalDateTime.parse(text);
        }
        catch (DateTimeParseException _) {
            // Try a date
        }

        try {
            return LocalDate.parse(text).atStartOfDay();
        }
        catch (DateTimeParseException _) {
            throw new ToolFailure("since must be an ISO-8601 time such as 2026-11-30T10:15:00 or 2026-11-30T09:15:00Z.");
        }
    }

    private static String line(LogEntry entry) {
        List<String> lines = new ArrayList<>();
        lines(entry, "", lines);
        return String.join("\n", lines);
    }

    private static void lines(LogEntry entry, //
                              String indent,
                              List<String> lines) {
        LocalDateTime time = entry.time();
        String when = time == null ? "" : TIME.format(time) + " ";
        List<String> message = entry.message().lines().toList();
        String first = message.isEmpty() ? "" : message.getFirst();
        lines.add("%s%s%s %s: %s".formatted(indent, when, entry.severity().label(), entry.plugin(), first));
        message.stream().skip(1).map(text -> indent + "  " + text).forEach(lines::add);
        entry.stack().stream().map(text -> indent + "  " + text).forEach(lines::add);
        for (LogEntry child : entry.children()) {
            lines(child, indent + "  ", lines);
        }
    }

    private static JsonElement json(LogEntry entry) {
        JsonObject json = new JsonObject();
        LocalDateTime time = entry.time();
        if (time != null) {
            json.addProperty("time", time.toString());
        }
        json.addProperty("severity", entry.severity().label());
        json.addProperty("plugin", entry.plugin());
        json.addProperty("code", entry.code());
        json.addProperty("message", entry.message());
        if (entry.stack().isEmpty() == false) {
            JsonArray stack = new JsonArray();
            entry.stack().forEach(stack::add);
            json.add("stack", stack);
        }
        if (entry.children().isEmpty() == false) {
            JsonArray children = new JsonArray();
            entry.children().stream().map(ReadErrorLogTool::json).forEach(children::add);
            json.add("children", children);
        }
        return json;
    }

    private static JsonObject outputSchema() {
        JsonObject schema = ListResult.outputSchema("entries", ENTRY_SCHEMA);
        JsonObject properties = schema.getAsJsonObject("properties");
        properties.add("mark",
                       JsonParser.parseString("{\"type\": \"string\", \"description\": \"Pass as mark to read only newer entries\"}"));
        properties.add("masked",
                       JsonParser.parseString("{\"type\": \"integer\", \"description\": \"Secrets masked in the listed entries\"}"));
        JsonArray required = schema.getAsJsonArray("required");
        required.add("mark");
        return schema;
    }
}
