package net.netzgut.eclipse.mcp.internal.paths;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.settings.PathMapping;

/// Maps paths between the client's view of the file system and the host's.
///
/// A client in a container sees `/workspace/mycreon/src/A.java` where Eclipse has
/// `/Users/me/ws/mycreon/src/A.java`. [#resolve] turns a client path into a host path in this order:
///
/// 1. A configured [PathMapping] whose client prefix matches. The longest prefix wins.
/// 2. A workspace path such as `/mycreon/src/A.java`, whose first segment is a project name.
/// 3. Inference: every project whose folder name occurs in the path is a candidate. The outermost
///    occurrence wins, because a container mounts a root with the projects right below it. The file
///    must exist there; a missing file is an error, never a match deeper in the path. Among
///    candidates at that position whose file exists, the one that matches the most trailing segments
///    of its project location wins. That keeps `/workspace/.worktrees/x/mycreon` apart from
///    `/workspace/mycreon`. On a tie, the candidate whose implied client root covers more open
///    projects wins. That keeps `/workspace/mycreon` apart from a worktree of it, which would imply
///    `/workspace` = the worktree. A remaining tie between different files is an error naming them.
///
/// Inference also yields a [View], the prefix pair it implies. [#toOutput] uses the views of a
/// request to write result paths in the client's form.
@NullMarked
public final class PathMapper {

    /// A workspace project and its location on the host.
    public record Project(String name, //
                          String location) {
    }

    /// A prefix pair: below `clientPrefix` on the client is below `hostPrefix` on the host. Empty
    /// prefixes mean both sides see the same paths.
    public record View(String clientPrefix, //
                       String hostPrefix) {
    }

    /// The outcome of [#resolve].
    public sealed interface Resolution {

        /// @param hostPath the absolute host path, which exists
        /// @param project the innermost project containing it, absent outside every project
        /// @param view the prefix pair this resolution implies, absent for a workspace path
        record Resolved(String hostPath, //
                        @Nullable String project,
                        @Nullable View view)
            implements
                Resolution {
        }

        /// The path cannot be mapped. The message says why and what to do.
        record Failed(String message) implements Resolution {
        }
    }

    /// A result path and whether it is in the client's form.
    public record Output(String path, boolean clientForm) {
    }

    private final List<Project>     projects;
    private final List<PathMapping> overrides;
    private final Predicate<String> existsOnHost;

    /// @param projects the open projects with their host locations
    /// @param overrides configured prefix pairs; they win over inference
    /// @param existsOnHost whether a host path exists
    public PathMapper(List<Project> projects, List<PathMapping> overrides, Predicate<String> existsOnHost) {
        this.projects = projects.stream() //
                                .map(project -> new Project(project.name(), normalize(project.location()))) //
                                .toList();

        this.overrides = overrides.stream() //
                                  .map(o -> new PathMapping(normalize(o.clientPrefix()), normalize(o.hostPrefix()))) //
                                  .sorted(Comparator.comparingInt((PathMapping o) -> o.clientPrefix().length())
                                                    .reversed()) //
                                  .toList();

        this.existsOnHost = existsOnHost;
    }

    /// Maps a client path, or a workspace path, to an existing host path.
    public Resolution resolve(String clientPath) {
        String path = normalize(clientPath);
        if (isAbsolute(path) == false) {
            return new Resolution.Failed("Use an absolute path, or a workspace path such as /project/src/A.java: "
                                         + clientPath);
        }

        List<String> segments = segments(path);
        if (segments.contains("..") || segments.contains(".")) {
            return new Resolution.Failed("A path must not contain . or .. segments: " + clientPath);
        }

        for (PathMapping override : this.overrides) {
            String rest = rest(path, override.clientPrefix());
            if (rest != null) {
                String host = join(override.hostPrefix(), rest);
                if (this.existsOnHost.test(host) == false) {
                    return new Resolution.Failed("%s does not exist. The path mapping %s=%s points it to %s.".formatted(clientPath,
                                                                                                                        override.clientPrefix(),
                                                                                                                        override.hostPrefix(),
                                                                                                                        host));
                }

                View view = new View(override.clientPrefix(), override.hostPrefix());

                return new Resolution.Resolved(host, //
                                               projectOf(host),
                                               view);
            }
        }

        Resolution.Resolved workspacePath = workspacePath(segments);
        if (workspacePath != null) {
            return workspacePath;
        }

        return infer(path, segments);
    }

    /// A host path in the best known form: the client form through the request's views or the
    /// configured mappings, else a workspace path `/project/...`, else the host path itself.
    public Output toOutput(String hostPath, List<View> requestViews) {
        String path = normalize(hostPath);
        for (View view : requestViews) {
            String rest = rest(path, view.hostPrefix());
            if (rest != null) {
                return new Output(//
                                  join(view.clientPrefix(), rest),
                                  true);
            }
        }

        for (PathMapping override : this.overrides) {
            String rest = rest(path, override.hostPrefix());
            if (rest != null) {
                return new Output(join(override.clientPrefix(), rest), //
                                  true);
            }
        }

        Project project = innermostProject(path);
        if (project != null) {
            String rest = rest(path, project.location());
            String relative = "";
            if (rest != null) {
                relative = rest;
            }

            return new Output(join("/" + project.name(), relative), //
                              false);
        }

        return new Output(path, false);
    }

    private Resolution.@Nullable Resolved workspacePath(List<String> segments) {
        if (segments.isEmpty()) {
            return null;
        }

        String first = segments.getFirst();
        for (Project project : this.projects) {
            if (project.name().equals(first)) {
                String host = join(project.location(), String.join("/", segments.subList(1, segments.size())));
                if (this.existsOnHost.test(host)) {
                    return new Resolution.Resolved(host, project.name(), null);
                }
            }
        }

        return null;
    }

    /// @param position the index of the client segment that is the project folder; smaller is
    ///            further out
    private record Candidate(String hostPath, //
                             Project project,
                             int position,
                             int score,
                             View view,
                             boolean exists) {
    }

    private Resolution infer(String path, List<String> clientSegments) {
        List<Candidate> candidates = new ArrayList<>();
        for (Project project : this.projects) {
            List<String> locationSegments = segments(project.location());
            if (locationSegments.isEmpty()) {
                continue;
            }

            String folder = locationSegments.getLast();
            for (int idx = 0; idx < clientSegments.size(); idx++) {
                if (sameName(clientSegments.get(idx), folder)) {
                    candidates.add(candidate(project, locationSegments, clientSegments, idx));
                }
            }
        }

        if (candidates.stream().noneMatch(Candidate::exists)) {
            if (candidates.isEmpty()) {
                return new Resolution.Failed(noProject(path));
            }

            return missing(path, //
                           outermost(candidates),
                           List.of());
        }

        // The outermost project folder wins: a container mounts a root, and projects sit right below it.
        // Existence only confirms the winner, so a missing file never resolves to a deeper match elsewhere.
        List<Candidate> outermost = outermost(candidates);
        List<Candidate> existing = outermost.stream() //
                                            .filter(Candidate::exists) //
                                            .toList();
        if (existing.isEmpty()) {
            List<Candidate> deeper = candidates.stream().filter(Candidate::exists).toList();
            return missing(path, outermost, deeper);
        }

        int bestScore = existing.stream().mapToInt(Candidate::score).max().orElse(0);
        List<Candidate> best = existing.stream() //
                                       .filter(candidate -> candidate.score() == bestScore) //
                                       .toList();

        int bestCoverage = best.stream().mapToInt(this::coverage).max().orElse(0);
        Map<String, Candidate> byHostPath = new LinkedHashMap<>();
        best.stream() //
            .filter(candidate -> coverage(candidate) == bestCoverage) //
            .sorted(Comparator.comparingInt((Candidate c) -> c.project().location().length()).reversed()) //
            .forEach(candidate -> byHostPath.putIfAbsent(candidate.hostPath(), candidate));

        if (byHostPath.size() > 1) {
            String names = byHostPath.values().stream() //
                                     .map(c -> c.hostPath() + " (project " + c.project().name() + ")") //
                                     .collect(Collectors.joining(", "));

            return new Resolution.Failed("%s is ambiguous: it matches %s. Set a path mapping in Preferences > ".formatted(path,
                                                                                                                          names)
                                         + "MCP Server.");
        }

        Candidate chosen = byHostPath.values().iterator().next();

        // A nested project, such as fitnessraum/fitnessraum-web, owns the file rather than the outer one
        return new Resolution.Resolved(chosen.hostPath(), //
                                       projectOf(chosen.hostPath()),
                                       chosen.view());
    }

    /// The candidates at the outermost matching position.
    private static List<Candidate> outermost(List<Candidate> candidates) {
        int position = candidates.stream() //
                                 .mapToInt(Candidate::position) //
                                 .min() //
                                 .orElse(0);
        return candidates.stream() //
                         .filter(candidate -> candidate.position() == position) //
                         .toList();
    }

    /// The failure for a file that does not exist where the outermost match puts it.
    private static Resolution.Failed missing(String path, //
                                             List<Candidate> outermost,
                                             List<Candidate> deeper) {
        Candidate best = outermost.stream() //
                                  .max(Comparator.comparingInt(Candidate::score)) //
                                  .orElseThrow();

        String message =
            "%s does not exist. It would be %s in project %s.".formatted(path, best.hostPath(), best.project().name());
        if (deeper.isEmpty() == false) {
            String elsewhere = deeper.stream() //
                                     .map(c -> c.hostPath() + " (project " + c.project().name() + ")") //
                                     .collect(Collectors.joining(", "));
            message += " A file with this tail exists at "
                       + elsewhere
                       + ". If that one is meant, set a path mapping in Preferences > MCP Server.";
        }

        return new Resolution.Failed(message);
    }

    private String noProject(String path) {
        String known = this.projects.stream() //
                                    .map(Project::name) //
                                    .sorted() //
                                    .collect(Collectors.joining(", "));

        return "No open project contains "
               + path
               + ". Open projects: "
               + known
               + ". If the client sees the workspace under another path, set a path mapping in "
               + "Preferences > MCP Server.";
    }

    /// How many open projects lie below the host prefix the candidate implies. A client root that
    /// shows more of the workspace is the likelier one: it breaks a tie between a repository and its
    /// worktree, which both match `/workspace/mycreon/...`.
    private int coverage(Candidate candidate) {
        String hostPrefix = candidate.view().hostPrefix();
        return (int) this.projects.stream() //
                                  .filter(project -> rest(project.location(), hostPrefix) != null) //
                                  .count();
    }

    /// The candidate where client segment `index` is the project folder. Its score is the number of
    /// trailing location segments the client path repeats before that index.
    private Candidate candidate(Project project, List<String> location, List<String> client, int index) {
        int score = 0;
        while (index - score >= 0
               && location.size() - 1 - score >= 0
               && sameName(client.get(index - score), location.get(location.size() - 1 - score))) {
            score++;
        }

        String rest = String.join("/", client.subList(index + 1, client.size()));
        String hostPath = join(project.location(), rest);

        String clientPrefix = "/" + String.join("/", client.subList(0, index + 1 - score));
        String hostPrefix = prefixOf(project.location(), location.size() - score);

        return new Candidate(hostPath,
                             project,
                             index,
                             score,
                             new View(normalize(clientPrefix), hostPrefix),
                             this.existsOnHost.test(hostPath));
    }

    private @Nullable String projectOf(String hostPath) {
        Project project = innermostProject(hostPath);
        if (project == null) {
            return null;
        }

        return project.name();
    }

    private @Nullable Project innermostProject(String hostPath) {
        Project innermost = null;
        for (Project project : this.projects) {
            if (rest(hostPath, project.location()) != null
                && (innermost == null || project.location().length() > innermost.location().length())) {
                innermost = project;
            }
        }

        return innermost;
    }

    /// Whether two path segments name the same folder. macOS stores names decomposed (NFD), while a
    /// client in a container usually sends them composed (NFC), so `Müller` is compared in one form.
    private static boolean sameName(String a, //
                                    String b) {
        return a.equals(b) || composed(a).equals(composed(b));
    }

    private static String composed(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFC);
    }

    /// The first `count` segments of a path, keeping its root.
    private static String prefixOf(String path, //
                                   int count) {
        List<String> segments = segments(path);
        String joined = String.join("/", segments.subList(0, count));
        if (path.startsWith("/")) {
            return normalize("/" + joined);
        }

        return joined;
    }

    /// The part of `path` below `prefix`, empty for the prefix itself, absent when `path` is not
    /// below it. Compares whole segments: `/ws` is a prefix of `/ws/a`, not of `/wsx`.
    static @Nullable String rest(String path, //
                                 String prefix) {
        if (prefix.isEmpty() || prefix.equals("/")) {
            return path.replaceFirst("^/", "");
        }

        if (path.equals(prefix)) {
            return "";
        }

        if (path.startsWith(prefix + "/")) {
            return path.substring(prefix.length() + 1);
        }

        return null;
    }

    private static String join(String prefix, String rest) {
        if (rest.isEmpty()) {
            return normalize(prefix);
        }

        if (prefix.isEmpty()) {
            return normalize("/" + rest);
        }

        return normalize(prefix + "/" + rest);
    }

    /// Forward slashes, no repeated slashes, no trailing slash except for the root.
    static String normalize(String path) {
        String forward = path.replace('\\', '/').replaceAll("/{2,}", "/");
        if (forward.length() > 1 && forward.endsWith("/")) {
            return forward.substring(0, forward.length() - 1);
        }

        return forward;
    }

    private static boolean isAbsolute(String path) {
        return path.startsWith("/") || path.matches("[A-Za-z]:/.*");
    }

    private static List<String> segments(String path) {
        return Arrays.stream(path.split("/")) //
                     .filter(segment -> segment.isEmpty() == false) //
                     .toList();
    }
}
