package net.netzgut.eclipse.mcp.internal.tools.jdt;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring.NewParameter;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.refactoring.SignatureChange.OldParameter;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;

/// The `parameters` of `change_signature`, read against the old parameters.
@NullMarked
final class ParameterList {

    static final String FROM    = "from";
    static final String NAME    = "name";
    static final String TYPE    = "type";
    static final String DEFAULT = "default";

    private ParameterList() {
        // Static functions only
    }

    /// The new parameter list. A name or type equal to the old one counts as unchanged.
    ///
    /// @param method the method's name, for the messages
    /// @param entries the entries of `parameters`, in the new order
    /// @throws ToolFailure for an unknown or repeated `from`, a `default` on a kept parameter, or an added parameter
    ///             without `name`, `type` or `default`
    static List<NewParameter> resolve(String method, //
                                      List<OldParameter> old,
                                      List<Map<String, String>> entries) throws ToolFailure {
        List<String> oldNames = old.stream().map(OldParameter::name).toList();
        Set<String> kept = new HashSet<>();
        List<NewParameter> resolved = new ArrayList<>();
        for (int position = 0; position < entries.size(); position++) {
            Map<String, String> entry = entries.get(position);
            String where = "parameters[%d]".formatted(position);
            String from = entry.get(FROM);
            if (from == null) {
                resolved.add(added(where, entry));
                continue;
            }

            int index = oldNames.indexOf(from);
            if (index < 0) {
                throw new ToolFailure("%s has no parameter %s. %s".formatted(method, from, describe(oldNames)));
            }

            if (kept.add(from) == false) {
                throw new ToolFailure("%s keeps %s a second time. Each old parameter can be kept once.".formatted(where,
                                                                                                                  from));
            }

            if (entry.containsKey(DEFAULT)) {
                throw new ToolFailure(("%s keeps %s, so default does not apply. default is the value callers pass for "
                                       + "an added parameter.").formatted(where, from));
            }

            OldParameter parameter = old.get(index);
            resolved.add(new NewParameter.Kept(index,
                                               changed(entry.get(NAME), parameter.name()),
                                               changed(entry.get(TYPE), parameter.type())));
        }

        return List.copyOf(resolved);
    }

    /// Whether the new list is the old one: same order, names and types, none added or removed.
    static boolean unchanged(List<OldParameter> old, //
                             List<NewParameter> resolved) {
        return old.size() == resolved.size()
               && IntStream.range(0, resolved.size())
                           .allMatch(index -> resolved.get(index) instanceof NewParameter.Kept kept
                                              && kept.index() == index
                                              && kept.name() == null
                                              && kept.type() == null);
    }

    private static NewParameter added(String where, //
                                      Map<String, String> entry) throws ToolFailure {
        String name = entry.get(NAME);
        String type = entry.get(TYPE);
        String value = entry.get(DEFAULT);
        if (name == null || type == null || value == null) {
            List<String> missing = new ArrayList<>();
            if (name == null) {
                missing.add(NAME);
            }
            if (type == null) {
                missing.add(TYPE);
            }
            if (value == null) {
                missing.add(DEFAULT);
            }

            throw new ToolFailure(("%s has no from, so it adds a parameter and needs name, type and default. It lacks "
                                   + "%s. To keep an old parameter, name it in from.").formatted(where,
                                                                                                 String.join(" and ",
                                                                                                             missing)));
        }

        return new NewParameter.Added(type, name, value);
    }

    private static @Nullable String changed(@Nullable String requested, //
                                            String old) {
        if (requested == null || requested.equals(old)) {
            return null;
        }

        return requested;
    }

    private static String describe(List<String> names) {
        if (names.isEmpty()) {
            return "It has no parameters.";
        }

        return "Its parameters are " + String.join(", ", names) + ".";
    }
}
