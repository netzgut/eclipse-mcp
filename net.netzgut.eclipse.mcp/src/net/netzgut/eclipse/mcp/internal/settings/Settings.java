package net.netzgut.eclipse.mcp.internal.settings;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// The server settings of one Eclipse workspace.
///
/// @param enabled whether the server runs in this workspace
/// @param label names the handout file; defaults to the workspace folder name
/// @param bindAddress the IP literal the server listens on
/// @param port the TCP port
/// @param tiers the enabled permission tiers
/// @param launchAllowlist glob patterns of launch configuration names the agent may start
/// @param allowedOrigins `Origin` values accepted besides requests without one
/// @param pathMappings client to host prefixes that win over inferred ones
/// @param agentMayStopUserLaunches whether the agent may terminate launches the user started
/// @param agentMayDebugUserLaunches whether the agent may debug launches the user started
/// @param askBeforeNewClients whether a client's first tool call needs the user's approval in Eclipse
/// @param agentMayReadErrorLog whether the agent may read the Eclipse error log
@NullMarked
public record Settings(boolean enabled,
                       String label,
                       String bindAddress,
                       int port,
                       Set<Tier> tiers,
                       List<String> launchAllowlist,
                       List<String> allowedOrigins,
                       List<PathMapping> pathMappings,
                       boolean agentMayStopUserLaunches,
                       boolean agentMayDebugUserLaunches,
                       boolean askBeforeNewClients,
                       boolean agentMayReadErrorLog) {

    public static final String DEFAULT_BIND_ADDRESS = "127.0.0.1";
    public static final int DEFAULT_PORT = 5189;
    public static final List<String> DEFAULT_LAUNCH_ALLOWLIST = List.of("*");

    static final String KEY_ENABLED = "enabled";
    static final String KEY_LABEL = "label";
    static final String KEY_BIND_ADDRESS = "bindAddress";
    static final String KEY_PORT = "port";
    static final String KEY_TIERS = "tiers";
    static final String KEY_LAUNCH_ALLOWLIST = "launchAllowlist";
    static final String KEY_ALLOWED_ORIGINS = "allowedOrigins";
    static final String KEY_PATH_MAPPINGS = "pathMappings";
    static final String KEY_AGENT_MAY_STOP_USER_LAUNCHES = "agentMayStopUserLaunches";
    static final String KEY_AGENT_MAY_DEBUG_USER_LAUNCHES = "agentMayDebugUserLaunches";
    static final String KEY_ASK_BEFORE_NEW_CLIENTS = "askBeforeNewClients";
    static final String KEY_AGENT_MAY_READ_ERROR_LOG = "agentMayReadErrorLog";

    /// The tiers that existed when the tier list was stored. A tier added later stays off in a workspace with a stored
    /// list, until the user switches it on.
    static final String KEY_KNOWN_TIERS = "knownTiers";

    private static final int MAX_PORT = 65535;
    private static final String LINE_SEPARATOR = "\n";
    private static final String TIER_SEPARATOR = ",";

    /// The tier that [Tier#BUILD] and [Tier#LAUNCH] replaced. A stored value keeps both on.
    private static final String FORMER_EXECUTE_TIER = "EXECUTE";

    /// The tiers known to a stored list without [#KEY_KNOWN_TIERS].
    private static final Set<Tier> TIERS_BEFORE_DEBUG = EnumSet.of(Tier.READ, Tier.EDIT, Tier.BUILD, Tier.LAUNCH);

    /// `scheme://host[:port]`, as a browser sends it: an IPv6 host in brackets, no path, no user.
    private static final Pattern ORIGIN =
        Pattern.compile("(?i)[a-z][a-z0-9+.-]*://(?:\\[[0-9a-f:.]+\\]|[a-z0-9.-]+)(?::(\\d{1,5}))?");

    public Settings {
        tiers = Set.copyOf(tiers);
        launchAllowlist = List.copyOf(launchAllowlist);
        allowedOrigins = List.copyOf(allowedOrigins);
        pathMappings = List.copyOf(pathMappings);
    }

    /// Settings that keep the error log from the agent.
    public Settings(boolean enabled,
                    String label,
                    String bindAddress,
                    int port,
                    Set<Tier> tiers,
                    List<String> launchAllowlist,
                    List<String> allowedOrigins,
                    List<PathMapping> pathMappings,
                    boolean agentMayStopUserLaunches,
                    boolean agentMayDebugUserLaunches,
                    boolean askBeforeNewClients) {
        this(enabled,
             label,
             bindAddress,
             port,
             tiers,
             launchAllowlist,
             allowedOrigins,
             pathMappings,
             agentMayStopUserLaunches,
             agentMayDebugUserLaunches,
             askBeforeNewClients,
             false);
    }

    /// Settings that do not ask before a new client uses the server, and keep the error log from the agent.
    public Settings(boolean enabled,
                    String label,
                    String bindAddress,
                    int port,
                    Set<Tier> tiers,
                    List<String> launchAllowlist,
                    List<String> allowedOrigins,
                    List<PathMapping> pathMappings,
                    boolean agentMayStopUserLaunches,
                    boolean agentMayDebugUserLaunches) {
        this(enabled,
             label,
             bindAddress,
             port,
             tiers,
             launchAllowlist,
             allowedOrigins,
             pathMappings,
             agentMayStopUserLaunches,
             agentMayDebugUserLaunches,
             false,
             false);
    }

    /// The settings of a workspace nobody configured: off, loopback, port 5189, all tiers, every launch allowed.
    public static Settings defaults(String workspaceName) {
        return new Settings(false,
                            workspaceName,
                            DEFAULT_BIND_ADDRESS,
                            DEFAULT_PORT,
                            EnumSet.allOf(Tier.class),
                            DEFAULT_LAUNCH_ALLOWLIST,
                            List.of(),
                            List.of(),
                            false,
                            false,
                            false,
                            false);
    }

    /// Reads settings from preference values. A missing or malformed value falls back to its default.
    ///
    /// @param preferences returns the stored value of a key, absent when none is stored
    public static Settings read(Function<String, @Nullable String> preferences, //
                                String workspaceName) {
        Settings defaults = defaults(workspaceName);

        String label = preferences.apply(KEY_LABEL);
        if (label == null || label.isBlank()) {
            label = defaults.label();
        }

        return new Settings(Boolean.parseBoolean(preferences.apply(KEY_ENABLED)),
                            label.trim(),
                            Objects.requireNonNullElse(preferences.apply(KEY_BIND_ADDRESS), defaults.bindAddress()),
                            port(preferences.apply(KEY_PORT), defaults.port()),
                            tiers(preferences.apply(KEY_TIERS), defaults.tiers()),
                            lines(preferences.apply(KEY_LAUNCH_ALLOWLIST), defaults.launchAllowlist()),
                            lines(preferences.apply(KEY_ALLOWED_ORIGINS), List.of()),
                            mappings(preferences.apply(KEY_PATH_MAPPINGS)),
                            Boolean.parseBoolean(preferences.apply(KEY_AGENT_MAY_STOP_USER_LAUNCHES)),
                            Boolean.parseBoolean(preferences.apply(KEY_AGENT_MAY_DEBUG_USER_LAUNCHES)),
                            Boolean.parseBoolean(preferences.apply(KEY_ASK_BEFORE_NEW_CLIENTS)),
                            Boolean.parseBoolean(preferences.apply(KEY_AGENT_MAY_READ_ERROR_LOG)));
    }

    /// The tiers added since the tier list was stored. They are off, because the stored list does not name them. Empty
    /// when no list is stored, because every tier is on then.
    ///
    /// @param preferences returns the stored value of a key, absent when none is stored
    public static Set<Tier> newTiers(Function<String, @Nullable String> preferences) {
        if (preferences.apply(KEY_TIERS) == null) {
            return Set.of();
        }

        Set<Tier> knownTiers = tiers(preferences.apply(KEY_KNOWN_TIERS), TIERS_BEFORE_DEBUG);

        Set<Tier> added = EnumSet.allOf(Tier.class);
        added.removeAll(knownTiers);
        return Set.copyOf(added);
    }

    /// The value of [#KEY_KNOWN_TIERS] for this version: every tier.
    static String allTierNames() {
        return Arrays.stream(Tier.values()) //
                     .map(Tier::name) //
                     .collect(Collectors.joining(TIER_SEPARATOR));
    }

    /// The preference values that [#read] turns back into these settings.
    public Map<String, String> toPreferences() {
        String tierNames = this.tiers.stream() //
                                     .sorted() //
                                     .map(Tier::name) //
                                     .collect(Collectors.joining(TIER_SEPARATOR));

        String mappings = this.pathMappings.stream() //
                                           .map(PathMapping::format) //
                                           .collect(Collectors.joining(LINE_SEPARATOR));

        Map<String, String> values = LinkedHashMap.newLinkedHashMap(13);
        values.put(KEY_ENABLED, Boolean.toString(this.enabled));
        values.put(KEY_LABEL, this.label);
        values.put(KEY_BIND_ADDRESS, this.bindAddress);
        values.put(KEY_PORT, Integer.toString(this.port));
        values.put(KEY_TIERS, tierNames);
        values.put(KEY_KNOWN_TIERS, allTierNames());
        values.put(KEY_LAUNCH_ALLOWLIST, String.join(LINE_SEPARATOR, this.launchAllowlist));
        values.put(KEY_ALLOWED_ORIGINS, String.join(LINE_SEPARATOR, this.allowedOrigins));
        values.put(KEY_PATH_MAPPINGS, mappings);
        values.put(KEY_AGENT_MAY_STOP_USER_LAUNCHES, Boolean.toString(this.agentMayStopUserLaunches));
        values.put(KEY_AGENT_MAY_DEBUG_USER_LAUNCHES, Boolean.toString(this.agentMayDebugUserLaunches));
        values.put(KEY_ASK_BEFORE_NEW_CLIENTS, Boolean.toString(this.askBeforeNewClients));
        values.put(KEY_AGENT_MAY_READ_ERROR_LOG, Boolean.toString(this.agentMayReadErrorLog));
        return values;
    }

    /// What is wrong with these settings, one message per problem. Empty when they are valid.
    public List<String> problems() {
        List<String> problems = new ArrayList<>();
        if (this.port < 1 || this.port > MAX_PORT) {
            problems.add("Port must be between 1 and 65535");
        }

        if (isIpLiteral(this.bindAddress) == false) {
            problems.add("Bind address must be an IP address such as 127.0.0.1");
        }

        if (Handout.fileName(this.label).isEmpty()) {
            problems.add("Label must contain a letter or digit");
        }

        for (String origin : this.allowedOrigins) {
            if (isOrigin(origin) == false) {
                problems.add("Origin '%s' must be scheme://host or scheme://host:port, without a path".formatted(origin));
            }
        }

        problems.addAll(mappingProblems(this.pathMappings.stream().map(PathMapping::format).toList()));

        return problems;
    }

    /// What is wrong with path mapping lines as entered, one message per line. Empty when all are valid. A line is
    /// `client prefix=host prefix`, both absolute paths.
    public static List<String> mappingProblems(List<String> lines) {
        List<String> problems = new ArrayList<>();
        for (String line : lines) {
            PathMapping mapping = PathMapping.parse(line);
            if (mapping == null) {
                problems.add("Path mapping '%s' must be 'client prefix=host prefix'".formatted(line.trim()));
            }
            else if (mapping.clientPrefix().startsWith("/") == false || mapping.hostPrefix().startsWith("/") == false) {
                problems.add("Path mapping '%s' needs an absolute path on both sides".formatted(line.trim()));
            }
        }

        return problems;
    }

    private static boolean isOrigin(String origin) {
        Matcher matcher = ORIGIN.matcher(origin);
        if (matcher.matches() == false) {
            return false;
        }

        String port = matcher.group(1);
        return port == null || Integer.parseInt(port) <= MAX_PORT;
    }

    /// A copy with `enabled` changed.
    public Settings withEnabled(boolean value) {
        return new Settings(value,
                            this.label,
                            this.bindAddress,
                            this.port,
                            this.tiers,
                            this.launchAllowlist,
                            this.allowedOrigins,
                            this.pathMappings,
                            this.agentMayStopUserLaunches,
                            this.agentMayDebugUserLaunches,
                            this.askBeforeNewClients,
                            this.agentMayReadErrorLog);
    }

    /// A copy with `tiers` added to the enabled tiers.
    public Settings withTiers(Set<Tier> added) {
        Set<Tier> enabled = EnumSet.noneOf(Tier.class);
        enabled.addAll(this.tiers);
        enabled.addAll(added);
        return new Settings(this.enabled,
                            this.label,
                            this.bindAddress,
                            this.port,
                            enabled,
                            this.launchAllowlist,
                            this.allowedOrigins,
                            this.pathMappings,
                            this.agentMayStopUserLaunches,
                            this.agentMayDebugUserLaunches,
                            this.askBeforeNewClients,
                            this.agentMayReadErrorLog);
    }

    private static boolean isIpLiteral(String address) {
        try {
            InetAddress.ofLiteral(address);
            return true;
        }
        catch (IllegalArgumentException _) {
            return false;
        }
    }

    private static int port(@Nullable String value, //
                            int fallback) {
        if (value == null) {
            return fallback;
        }

        try {
            int port = Integer.parseInt(value.trim());
            if (port < 1 || port > MAX_PORT) {
                return fallback;
            }

            return port;
        }
        catch (NumberFormatException _) {
            return fallback;
        }
    }

    private static Set<Tier> tiers(@Nullable String value, Set<Tier> fallback) {
        if (value == null) {
            return fallback;
        }

        Set<Tier> tiers = EnumSet.noneOf(Tier.class);
        for (String name : value.split(TIER_SEPARATOR)) {
            String upper = name.trim().toUpperCase(Locale.ROOT);
            if (upper.equals(FORMER_EXECUTE_TIER)) {
                tiers.add(Tier.BUILD);
                tiers.add(Tier.LAUNCH);
            }

            Arrays.stream(Tier.values()) //
                  .filter(tier -> tier.name().equals(upper)) //
                  .forEach(tiers::add);
        }

        return tiers;
    }

    private static List<String> lines(@Nullable String value, //
                                      List<String> fallback) {
        if (value == null) {
            return fallback;
        }

        return value.lines() //
                    .map(String::trim) //
                    .filter(line -> line.isEmpty() == false) //
                    .toList();
    }

    private static List<PathMapping> mappings(@Nullable String value) {
        return lines(value, List.of()).stream() //
                                      .map(PathMapping::parse) //
                                      .filter(Objects::nonNull) //
                                      .toList();
    }
}
