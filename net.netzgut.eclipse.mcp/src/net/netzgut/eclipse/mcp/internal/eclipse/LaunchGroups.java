package net.netzgut.eclipse.mcp.internal.eclipse;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Eclipse's launch groups: a configuration that starts other configurations.
///
/// Eclipse keeps the children in attributes such as `org.eclipse.debug.core.launchGroup.0.name`. The class that reads
/// them is internal, so this class reads the attributes itself.
@NullMarked
public final class LaunchGroups {

    /// The type id of a launch group.
    public static final String TYPE = "org.eclipse.debug.core.groups.GroupLaunchConfigurationType";

    private static final Pattern CHILD_ATTRIBUTE =
        Pattern.compile("org\\.eclipse\\.debug\\.core\\.launchGroup\\.(\\d+)\\.(name|enabled|mode)");

    /// The mode of a child that starts in the mode the group was started in.
    static final String INHERIT = "inherit";

    /// The names of the enabled children, in the group's order.
    static List<String> children(Map<String, ?> attributes) {
        return List.copyOf(childModes(attributes).keySet());
    }

    /// The enabled children, in the group's order, with the mode each starts in: `run`, `debug` or [#INHERIT].
    static Map<String, String> childModes(Map<String, ?> attributes) {
        Map<Integer, String> names = new TreeMap<>();
        Map<Integer, String> modes = new TreeMap<>();
        Set<Integer> disabled = new LinkedHashSet<>();
        for (var attribute : attributes.entrySet()) {
            Matcher matcher = CHILD_ATTRIBUTE.matcher(attribute.getKey());
            if (matcher.matches() == false) {
                continue;
            }

            int index = Integer.parseInt(matcher.group(1));
            String value = String.valueOf(attribute.getValue());

            switch (matcher.group(2)) {
                case "name" -> names.put(index, value);
                case "mode" -> modes.put(index, value);
                default -> {
                    if (Boolean.parseBoolean(value) == false) {
                        disabled.add(index);
                    }
                }
            }
        }

        disabled.forEach(names::remove);

        Map<String, String> children = new LinkedHashMap<>();
        names.forEach((index, name) -> children.putIfAbsent(name, modes.getOrDefault(index, INHERIT)));
        return children;
    }

    /// The configurations a launch of `configuration` in `mode` starts in debug mode, through nested groups. A child
    /// set to inherit starts in its group's mode, so a group started in run mode can still start a child in debug mode.
    public static Set<String> debugMembers(ILaunchConfiguration configuration, //
                                           String mode) throws CoreException {
        Set<String> debug = new LinkedHashSet<>();
        collectDebug(configuration, mode, new LinkedHashSet<>(), debug);
        return debug;
    }

    private static void collectDebug(ILaunchConfiguration configuration, //
                                     String mode,
                                     Set<String> seen,
                                     Set<String> debug) throws CoreException {
        if (seen.add(configuration.getName() + " " + mode) == false) {
            return;
        }

        if (isGroup(configuration) == false) {
            if (ILaunchManager.DEBUG_MODE.equals(mode)) {
                debug.add(configuration.getName());
            }
            return;
        }

        for (var child : childModes(configuration.getAttributes()).entrySet()) {
            String childMode = INHERIT.equals(child.getValue()) ? mode : child.getValue();
            ILaunchConfiguration found = find(child.getKey());
            if (found != null) {
                collectDebug(found, childMode, seen, debug);
            }
        }
    }

    /// The names of every configuration a launch of `configuration` starts, itself included, through nested groups. A
    /// name without a configuration is included, so the caller can refuse it.
    public static Set<String> members(ILaunchConfiguration configuration) throws CoreException {
        Set<String> members = new LinkedHashSet<>();
        collect(configuration, members);
        return members;
    }

    private static void collect(ILaunchConfiguration configuration, //
                                Set<String> members) throws CoreException {
        if (members.add(configuration.getName()) == false || isGroup(configuration) == false) {
            return;
        }

        List<String> children = new ArrayList<>(children(configuration.getAttributes()));
        for (String child : children) {
            ILaunchConfiguration found = find(child);
            if (found == null) {
                members.add(child);
            }
            else {
                collect(found, members);
            }
        }
    }

    private static boolean isGroup(ILaunchConfiguration configuration) throws CoreException {
        return configuration.getType().getIdentifier().equals(TYPE);
    }

    private static @Nullable ILaunchConfiguration find(String name) throws CoreException {
        for (ILaunchConfiguration candidate : DebugPlugin.getDefault().getLaunchManager().getLaunchConfigurations()) {
            if (candidate.getName().equals(name)) {
                return candidate;
            }
        }
        return null;
    }

    private LaunchGroups() {
        // Static functions only
    }
}
