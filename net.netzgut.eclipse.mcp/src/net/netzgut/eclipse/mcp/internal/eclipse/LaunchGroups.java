package net.netzgut.eclipse.mcp.internal.eclipse;

import java.util.ArrayList;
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
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Eclipse's launch groups: a configuration that starts other configurations.
///
/// Eclipse keeps the children in attributes such as `org.eclipse.debug.core.launchGroup.0.name`. The
/// class that reads them is internal, so this class reads the attributes itself.
@NullMarked
public final class LaunchGroups {

    /// The type id of a launch group.
    public static final String TYPE = "org.eclipse.debug.core.groups.GroupLaunchConfigurationType";

    private static final Pattern CHILD_ATTRIBUTE =
        Pattern.compile("org\\.eclipse\\.debug\\.core\\.launchGroup\\.(\\d+)\\.(name|enabled)");

    /// The names of the enabled children, in the group's order.
    static List<String> children(Map<String, ?> attributes) {
        Map<Integer, String> names = new TreeMap<>();
        Set<Integer> disabled = new LinkedHashSet<>();
        for (var attribute : attributes.entrySet()) {
            Matcher matcher = CHILD_ATTRIBUTE.matcher(attribute.getKey());
            if (matcher.matches() == false) {
                continue;
            }

            int index = Integer.parseInt(matcher.group(1));
            String value = String.valueOf(attribute.getValue());
            if (matcher.group(2).equals("name")) {
                names.put(index, value);
            }
            else if (Boolean.parseBoolean(value) == false) {
                disabled.add(index);
            }
        }

        disabled.forEach(names::remove);

        return List.copyOf(names.values());
    }

    /// The names of every configuration a launch of `configuration` starts, itself included,
    /// through nested groups. A name without a configuration is included, so the caller can
    /// refuse it.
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
