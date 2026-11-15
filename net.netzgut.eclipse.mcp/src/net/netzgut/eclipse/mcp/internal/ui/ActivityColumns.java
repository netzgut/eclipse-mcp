package net.netzgut.eclipse.mcp.internal.ui;

import java.time.ZoneId;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.jspecify.annotations.NullMarked;

import net.netzgut.eclipse.mcp.internal.activity.ActivityLog;

/// The columns of the activity view, and the text that copying rows puts on the clipboard.
@NullMarked
final class ActivityColumns {

    /// One column: its title, its initial width in pixels, and the text of a call in it.
    record Column(String title, int width, Function<ActivityLog.Call, String> text) {
    }

    private ActivityColumns() {
        // Static functions only
    }

    /// The columns in display order, with times shown in `zone`.
    static List<Column> of(ZoneId zone) {
        return List.of(new Column("Time", 80, call -> StatusText.time(call.time(), zone)),
                       new Column("Client", 140, ActivityLog.Call::client),
                       new Column("Tool", 150, ActivityLog.Call::tool),
                       new Column("Arguments", 320, ActivityLog.Call::arguments),
                       new Column("Duration", 80, call -> StatusText.duration(call.duration())),
                       new Column("Outcome", 80, call -> StatusText.outcome(call.outcome())),
                       new Column("Result", 400, ActivityLog.Call::summary));
    }

    /// The calls as tab-separated lines under a line of column titles, as a spreadsheet pastes
    /// them. Tabs and line breaks inside a value become spaces.
    static String rows(List<ActivityLog.Call> calls, ZoneId zone) {
        List<Column> columns = of(zone);

        Stream<String> header = Stream.of(line(columns.stream().map(Column::title)));
        Stream<String> lines = calls.stream() //
                                    .map(call -> line(columns.stream().map(column -> column.text().apply(call))));

        return Stream.concat(header, lines) //
                     .collect(Collectors.joining("\n", "", "\n"));
    }

    /// One value per call, one call per line, such as the arguments of each.
    static String values(List<ActivityLog.Call> calls, Function<ActivityLog.Call, String> value) {
        return calls.stream() //
                    .map(value) //
                    .collect(Collectors.joining("\n"));
    }

    private static String line(Stream<String> values) {
        return values.map(value -> value.replaceAll("[\\t\\r\\n]+", " ")) //
                     .collect(Collectors.joining("\t"));
    }
}
