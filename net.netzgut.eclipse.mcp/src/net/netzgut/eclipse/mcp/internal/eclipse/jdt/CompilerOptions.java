package net.netzgut.eclipse.mcp.internal.eclipse.jdt;

import java.util.List;
import java.util.Map;

import org.jspecify.annotations.NullMarked;

/// Pure reading of JDT compiler options.
@NullMarked
public final class CompilerOptions {

    /// The prefix of every option that sets the severity of a compiler problem.
    public static final String PROBLEM_PREFIX = "org.eclipse.jdt.core.compiler.problem.";

    private static final String ERROR = "error";

    private CompilerOptions() {
    }

    /// The problem options set to `error` in `options` whose default is not `error`, sorted by key.
    ///
    /// @param options the effective options of a project
    /// @param defaults the options JDT ships with
    public static List<String> raisedToError(Map<String, String> options, //
                                             Map<String, String> defaults) {
        return options.entrySet() //
                      .stream() //
                      .filter(option -> option.getKey().startsWith(PROBLEM_PREFIX)) //
                      .filter(option -> ERROR.equals(option.getValue())) //
                      .filter(option -> ERROR.equals(defaults.get(option.getKey())) == false) //
                      .map(Map.Entry::getKey) //
                      .sorted() //
                      .toList();
    }

    /// The key without [#PROBLEM_PREFIX], such as `unusedImport`.
    public static String shortName(String key) {
        return key.startsWith(PROBLEM_PREFIX) ? key.substring(PROBLEM_PREFIX.length()) : key;
    }
}
