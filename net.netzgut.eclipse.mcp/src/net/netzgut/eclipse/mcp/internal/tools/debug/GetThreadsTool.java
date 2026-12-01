package net.netzgut.eclipse.mcp.internal.tools.debug;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.debug.core.DebugException;
import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;
import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Deadlocks;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Debugger;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Stops;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.ThreadDump;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `get_threads`: the threads of a debug launch with their states, and on request a thread dump with deadlocks.
@NullMarked
public final class GetThreadsTool extends BaseTool {

    private static final String NAME  = "get_threads";
    private static final String TITLE = "Get Threads";

    static final String NOT_COVERED =
        "Deadlocks are found among synchronized monitors only. Locks of java.util.concurrent, such as ReentrantLock, "
                                      + "are not covered.";

    static final String NO_MONITORS =
        "The JVM gives no monitor information, so the dump has the stacks only, and no deadlocks.";

    private static final String DESCRIPTION =
        "Lists the threads of a debug launch: name, state, daemon flag, and the stop of a stopped thread. The state "
                                              + "is running, sleeping, waiting, monitor (blocked on entering a monitor), zombie, not started or "
                                              + "unknown. dump: true suspends the JVM for a moment, reads each thread's top "
                                              + StopJson.LISTED_FRAMES
                                              + " frames, the monitors it holds and the one it waits for, and resumes it. The dump lists "
                                              + "deadlocks among synchronized monitors; java.util.concurrent locks are not covered. Threads "
                                              + "stopped before stay stopped, and the dump creates no stops. JVM system threads are left out.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "launch": {"type": "string", "description": "Launch id, such as L4"},
           "dump": {"type": "boolean", "description": "Add stacks, monitors and deadlocks; default false"}},
         "required": ["launch"], "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA = JsonParser.parseString("""
        {"type": "object", "properties": {
           "launch": {"type": "string"},
           "threads": {"type": "array", "items": {"type": "object", "properties": {
              "name": {"type": "string"},
              "state": {"type": "string",
                        "enum": ["running", "sleeping", "waiting", "monitor", "zombie", "not started", "unknown"]},
              "daemon": {"type": "boolean"},
              "jvm": {"type": "integer", "description": "The thread's JVM, 0 for the first; only when the launch has several"},
              "stop": {"type": "string", "description": "The thread's stop, when it is stopped"},
              "frames": {"type": "array", "items": {"type": "object", "properties": {
                 "index": {"type": "integer"}, "method": {"type": "string"}, "line": {"type": "integer"},
                 "path": {"type": "string"}},
                 "required": ["index", "method", "line"]}},
              "moreFrames": {"type": "integer", "description": "Frames below the listed ones"},
              "holds": {"type": "array", "items": {"type": "string"}, "description": "Monitors the thread holds"},
              "waitsFor": {"type": "string",
                           "description": "The monitor the thread waits to enter, or waits on in Object.wait()"},
              "owner": {"type": "string", "description": "The thread that holds waitsFor"}},
              "required": ["name", "state", "daemon"]}},
           "monitors": {"type": "boolean", "description": "Whether the JVM gave monitor information, in a dump"},
           "deadlocks": {"type": "array", "items": {"type": "object", "properties": {
              "jvm": {"type": "integer", "description": "The JVM of the threads; only when the launch has several"},
              "threads": {"type": "array", "items": {"type": "string"},
                          "description": "Each waits for a monitor the next one holds, the last for one the first holds"},
              "monitors": {"type": "array", "items": {"type": "string"},
                           "description": "The monitor each thread waits for"}},
              "required": ["threads", "monitors"]}},
           "notes": {"type": "array", "items": {"type": "string"}}},
         "required": ["launch", "threads"]}
        """).getAsJsonObject();

    /// A thread or monitor id, which JDI makes unique within one JVM only.
    private record Key(int jvm, //
                       long id) {
    }

    private final Environment environment;

    public GetThreadsTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.DEBUG, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, CallContext context) throws ToolFailure {
        Debugger debugger = this.environment.debugger();
        LaunchRegistry.Entry entry = DebugTools.debuggable(arguments.string("launch"), debugger);
        if (entry.launch().getDebugTargets().length == 0) {
            throw new ToolFailure("%s was not started in debug mode, so its threads cannot be read.".formatted(entry.id()));
        }

        debugger.stops().refresh(entry.launch());
        boolean several = entry.launch().getDebugTargets().length > 1;
        try {
            if (arguments.bool("dump", false)) {
                return dump(entry, ThreadDump.dump(entry.launch(), debugger.stops(), StopJson.LISTED_FRAMES), several);
            }

            return listed(entry, ThreadDump.list(entry.launch(), debugger.stops()), several);
        }
        catch (DebugException e) {
            throw new ToolFailure("Eclipse could not read the threads of %s: %s".formatted(entry.id(),
                                                                                         e.getStatus().getMessage()));
        }
    }

    private static ToolResult listed(LaunchRegistry.Entry entry, //
                                     List<ThreadDump.Listed> threads,
                                     boolean several) {
        JsonArray array = new JsonArray();
        StringBuilder text = new StringBuilder(head(entry, threads.size()));
        for (ThreadDump.Listed thread : threads) {
            array.add(json(thread, several));
            text.append('\n').append(text(thread, several));
        }

        JsonObject json = new JsonObject();
        json.addProperty("launch", entry.id());
        json.add("threads", array);
        return ToolResult.of(text.toString(), json);
    }

    private ToolResult dump(LaunchRegistry.Entry entry, //
                            ThreadDump.Dump dump,
                            boolean several) {
        PathContext paths = this.environment.paths();
        Map<Key, String> names = new HashMap<>();
        dump.threads().forEach(thread -> names.put(key(thread.thread(), thread.thread().id()), thread.thread().name()));

        JsonArray array = new JsonArray();
        StringBuilder text = new StringBuilder(head(entry, dump.threads().size()));
        for (ThreadDump.Dumped thread : dump.threads()) {
            JsonObject item = json(thread.thread(), several);
            text.append('\n').append(text(thread.thread(), several));

            JsonArray frames = new JsonArray();
            for (ThreadDump.Frame frame : thread.frames()) {
                JsonObject rendered = new JsonObject();
                rendered.addProperty("index", frame.index());
                rendered.addProperty("method", frame.method());
                rendered.addProperty("line", frame.line());
                IFile file = frame.file();
                String path = file == null ? null : paths.output(file);
                if (path != null) {
                    rendered.addProperty("path", path);
                }
                frames.add(rendered);

                text.append("\n  #%d %s line %d".formatted(frame.index(), frame.method(), frame.line()));
                if (path != null) {
                    text.append(" (").append(path).append(')');
                }
            }
            item.add("frames", frames);
            if (thread.moreFrames() > 0) {
                item.addProperty("moreFrames", thread.moreFrames());
                text.append("\n  ... %d more frames".formatted(thread.moreFrames()));
            }

            if (thread.holds().isEmpty() == false) {
                JsonArray holds = new JsonArray();
                thread.holds().forEach(monitor -> holds.add(monitor.text()));
                item.add("holds", holds);
                text.append("\n  holds ")
                    .append(String.join(", ", thread.holds().stream().map(ThreadDump.Monitor::text).toList()));
            }

            ThreadDump.Monitor waitsFor = thread.waitsFor();
            if (waitsFor != null) {
                item.addProperty("waitsFor", waitsFor.text());
                text.append("\n  waits for ").append(waitsFor.text());
                Long ownerId = thread.owner();
                String owner = ownerId == null ? null : owner(key(thread.thread(), ownerId), names);
                if (owner != null) {
                    item.addProperty("owner", owner);
                    text.append(", held by ").append(owner);
                }
            }

            array.add(item);
        }

        JsonObject json = new JsonObject();
        json.addProperty("launch", entry.id());
        json.add("threads", array);
        json.addProperty("monitors", dump.monitors());

        Map<Key, String> monitors = new HashMap<>();
        dump.threads().forEach(thread -> {
            thread.holds().forEach(monitor -> monitors.put(key(thread.thread(), monitor.id()), monitor.text()));
            ThreadDump.Monitor waitsFor = thread.waitsFor();
            if (waitsFor != null) {
                monitors.put(key(thread.thread(), waitsFor.id()), waitsFor.text());
            }
        });

        JsonArray deadlocks = new JsonArray();
        for (ThreadDump.Deadlock deadlock : dump.deadlocks()) {
            int jvm = deadlock.jvm();
            Deadlocks.Cycle cycle = deadlock.cycle();
            JsonObject item = new JsonObject();
            JsonArray threads = new JsonArray();
            List<String> threadNames = cycle.threads().stream().map(id -> owner(new Key(jvm, id), names)).toList();
            threadNames.forEach(threads::add);
            JsonArray locked = new JsonArray();
            List<String> monitorNames =
                cycle.monitors().stream().map(id -> monitors.getOrDefault(new Key(jvm, id), "id=" + id)).toList();
            monitorNames.forEach(locked::add);
            if (several) {
                item.addProperty("jvm", jvm);
            }
            item.add("threads", threads);
            item.add("monitors", locked);
            deadlocks.add(item);

            text.append(several ? "\nDeadlock in JVM %d: ".formatted(jvm) : "\nDeadlock: ");
            for (int i = 0; i < threadNames.size(); i++) {
                text.append(i == 0 ? "" : ", ")
                    .append("%s waits for %s".formatted(threadNames.get(i), monitorNames.get(i)));
            }
            text.append(", held by ").append(threadNames.getFirst()).append('.');
        }
        json.add("deadlocks", deadlocks);
        if (dump.deadlocks().isEmpty() && dump.monitors()) {
            text.append("\nNo deadlock.");
        }

        JsonArray notes = new JsonArray();
        if (dump.monitors() == false) {
            notes.add(NO_MONITORS);
            text.append('\n').append(NO_MONITORS);
        }
        notes.add(NOT_COVERED);
        text.append('\n').append(NOT_COVERED);
        json.add("notes", notes);

        return ToolResult.of(text.toString(), json);
    }

    private static String head(LaunchRegistry.Entry entry, //
                               int count) {
        return "%s has %d thread%s:".formatted(entry.id(), count, count == 1 ? "" : "s");
    }

    private static JsonObject json(ThreadDump.Listed thread, //
                                   boolean several) {
        JsonObject item = new JsonObject();
        item.addProperty("name", thread.name());
        item.addProperty("state", thread.state().label());
        item.addProperty("daemon", thread.daemon());
        if (several) {
            item.addProperty("jvm", thread.jvm());
        }
        Stops.Stop stop = thread.stop();
        if (stop != null) {
            item.addProperty("stop", stop.id());
        }

        return item;
    }

    private static String text(ThreadDump.Listed thread, //
                               boolean several) {
        Stops.Stop stop = thread.stop();
        return "%s%s: %s%s%s".formatted(thread.name(),
                                       several ? " (JVM %d)".formatted(thread.jvm()) : "",
                                     thread.state().label(),
                                     thread.daemon() ? ", daemon" : "",
                                     stop == null ? "" : ", stopped as " + stop.id());
    }

    private static Key key(ThreadDump.Listed thread, //
                           long id) {
        return new Key(thread.jvm(), id);
    }

    private static String owner(Key key, //
                                Map<Key, String> names) {
        return names.getOrDefault(key, "thread id=" + key.id());
    }
}
