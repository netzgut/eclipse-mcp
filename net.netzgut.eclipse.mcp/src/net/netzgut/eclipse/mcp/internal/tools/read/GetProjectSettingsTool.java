package net.netzgut.eclipse.mcp.internal.tools.read;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.JavaCore;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.ProjectSettings;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.ProjectSettings.Value;
import net.netzgut.eclipse.mcp.internal.eclipse.jdt.ProjectSettingsReader;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;

/// `get_project_settings`: the settings of a Java project that decide how its code must be written.
@NullMarked
public final class GetProjectSettingsTool extends BaseTool {

    private static final String NAME  = "get_project_settings";
    private static final String TITLE = "Get Project Settings";

    private static final String DESCRIPTION =
        "Shows the settings of a Java project that decide how code must be written: compliance, source and "
                                              + "target level, --release, preview features, the JRE and its JDK, the encoding, null analysis with "
                                              + "its annotation types, annotation processing, and the compiler problems raised to error beyond "
                                              + "Eclipse's defaults. Each value says whether the project or the workspace sets it.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "path": {"type": "string", "description": "A Java project, or any file or folder in it; absolute client path or /project/... path"}},
         "required": ["path"], "additionalProperties": false}
        """;

    private static final String VALUE =
        """
        {"type": "object", "properties": {"value": {"type": "string"},
         "origin": {"type": "string", "enum": ["project", "workspace"]}}, "required": ["value", "origin"]}""";

    private static final JsonObject OUTPUT_SCHEMA = JsonParser.parseString("""
        {"type": "object", "properties": {
           "project": {"type": "string"},
           "compiler": {"type": "object", "properties": {
              "compliance": %1$s, "source": %1$s, "target": %1$s, "release": %1$s, "preview": %1$s}},
           "jre": {"type": "object", "properties": {
              "container": {"type": "string"}, "name": {"type": "string"},
              "location": {"type": "string"}, "version": {"type": "string"}}},
           "encoding": {"type": "object", "properties": {
              "default": %1$s, "filesWithOwnEncoding": {"type": "integer"}}},
           "nullAnalysis": {"type": "object", "properties": {
              "enabled": %1$s, "nonNull": %1$s, "nullable": %1$s, "nonNullByDefault": %1$s,
              "secondaryNonNull": %1$s, "secondaryNullable": %1$s, "secondaryNonNullByDefault": %1$s}},
           "annotationProcessing": {"type": "object", "properties": {
              "enabled": %1$s, "generatedSources": %1$s, "generatedTestSources": %1$s}},
           "raisedToError": {"type": "array", "items": %1$s,
              "description": "Compiler problems set to error whose default is milder"}},
         "required": ["project", "compiler", "jre", "encoding", "nullAnalysis", "annotationProcessing", "raisedToError"]}
        """.formatted(VALUE)).getAsJsonObject();

    private final Environment environment;

    public GetProjectSettingsTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.READ, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, //
                             CallContext context) throws ToolFailure {
        String path = arguments.string("path");
        PathContext paths = this.environment.paths();
        IProject project = paths.resource(path).getProject();
        if (project == null || project.isOpen() == false) {
            throw new ToolFailure(path + " is not inside an open project.");
        }

        if (hasJavaNature(project) == false) {
            throw new ToolFailure(project.getName() + " is not a Java project.");
        }

        ProjectSettings settings;
        try {
            settings = ProjectSettingsReader.read(JavaCore.create(project));
        }
        catch (CoreException e) {
            throw new ToolFailure("Cannot read the settings of %s: %s".formatted(project.getName(),
                                                                                e.getStatus().getMessage()));
        }

        String location = settings.jre().location();
        @Nullable String jreLocation = location == null ? null : paths.output(location);
        return ToolResult.of(text(settings, jreLocation), json(settings, jreLocation));
    }

    private static boolean hasJavaNature(IProject project) {
        try {
            return project.hasNature(JavaCore.NATURE_ID);
        }
        catch (CoreException _) {
            return false;
        }
    }

    private static String text(ProjectSettings settings, //
                               @Nullable String jreLocation) {
        List<String> lines = new ArrayList<>();
        lines.add("Settings of " + settings.project());
        lines.add("Compliance: " + format(settings.compliance()));
        lines.add("Source: " + format(settings.source()));
        lines.add("Target: " + format(settings.target()));
        lines.add("--release: " + format(settings.release()));
        lines.add("Preview features: " + format(settings.preview()));

        ProjectSettings.Jre jre = settings.jre();
        String name = jre.name();
        String version = jre.version();
        lines.add("JRE: " + (name == null ? "none resolves" : name)
                  + (version == null ? "" : ", Java " + version)
                  + (jreLocation == null ? "" : ", at " + jreLocation)
                  + (jre.container() == null ? "" : ", container " + jre.container()));

        lines.add("Encoding: %s, %d files or folders with their own".formatted(format(settings.encoding()),
                                                                              settings.filesWithOwnEncoding()));

        ProjectSettings.NullAnalysis nullAnalysis = settings.nullAnalysis();
        lines.add("Null analysis: " + format(nullAnalysis.enabled()));
        if (JavaCore.ENABLED.equals(nullAnalysis.enabled().value())) {
            lines.add("  @NonNull: " + format(nullAnalysis.nonNull()));
            lines.add("  @Nullable: " + format(nullAnalysis.nullable()));
            lines.add("  @NonNullByDefault: " + format(nullAnalysis.nonNullByDefault()));
            addIfSet(lines, "  Secondary @NonNull: ", nullAnalysis.secondaryNonNull());
            addIfSet(lines, "  Secondary @Nullable: ", nullAnalysis.secondaryNullable());
            addIfSet(lines, "  Secondary @NonNullByDefault: ", nullAnalysis.secondaryNonNullByDefault());
        }

        ProjectSettings.AnnotationProcessing processing = settings.annotationProcessing();
        lines.add("Annotation processing: %s, generated sources in %s, generated test sources in %s"
                                                                                               .formatted(format(processing.enabled()),
                                                                                                          format(processing.generatedSources()),
                                                                                                          format(processing.generatedTestSources())));

        if (settings.raisedToError().isEmpty()) {
            lines.add("Raised to error: none");
        }
        else {
            lines.add("Raised to error: " + String.join(", ",
                                                        settings.raisedToError()
                                                                .stream()
                                                                .map(GetProjectSettingsTool::format)
                                                                .toList()));
        }

        return String.join("\n", lines);
    }

    private static void addIfSet(List<String> lines, //
                                 String label,
                                 Value value) {
        if (value.value().isEmpty() == false) {
            lines.add(label + format(value));
        }
    }

    private static String format(Value value) {
        String shown = value.value().isEmpty() ? "(none)" : value.value();
        return "%s (%s)".formatted(shown, value.origin().label());
    }

    private static JsonObject json(ProjectSettings settings, //
                                   @Nullable String jreLocation) {
        JsonObject compiler = new JsonObject();
        compiler.add("compliance", json(settings.compliance()));
        compiler.add("source", json(settings.source()));
        compiler.add("target", json(settings.target()));
        compiler.add("release", json(settings.release()));
        compiler.add("preview", json(settings.preview()));

        ProjectSettings.Jre jre = settings.jre();
        JsonObject jreJson = new JsonObject();
        addIfPresent(jreJson, "container", jre.container());
        addIfPresent(jreJson, "name", jre.name());
        addIfPresent(jreJson, "location", jreLocation);
        addIfPresent(jreJson, "version", jre.version());

        JsonObject encoding = new JsonObject();
        encoding.add("default", json(settings.encoding()));
        encoding.addProperty("filesWithOwnEncoding", settings.filesWithOwnEncoding());

        ProjectSettings.NullAnalysis nullAnalysis = settings.nullAnalysis();
        JsonObject nullJson = new JsonObject();
        nullJson.add("enabled", json(nullAnalysis.enabled()));
        nullJson.add("nonNull", json(nullAnalysis.nonNull()));
        nullJson.add("nullable", json(nullAnalysis.nullable()));
        nullJson.add("nonNullByDefault", json(nullAnalysis.nonNullByDefault()));
        nullJson.add("secondaryNonNull", json(nullAnalysis.secondaryNonNull()));
        nullJson.add("secondaryNullable", json(nullAnalysis.secondaryNullable()));
        nullJson.add("secondaryNonNullByDefault", json(nullAnalysis.secondaryNonNullByDefault()));

        ProjectSettings.AnnotationProcessing processing = settings.annotationProcessing();
        JsonObject processingJson = new JsonObject();
        processingJson.add("enabled", json(processing.enabled()));
        processingJson.add("generatedSources", json(processing.generatedSources()));
        processingJson.add("generatedTestSources", json(processing.generatedTestSources()));

        JsonArray raised = new JsonArray();
        settings.raisedToError().stream().map(GetProjectSettingsTool::json).forEach(raised::add);

        JsonObject json = new JsonObject();
        json.addProperty("project", settings.project());
        json.add("compiler", compiler);
        json.add("jre", jreJson);
        json.add("encoding", encoding);
        json.add("nullAnalysis", nullJson);
        json.add("annotationProcessing", processingJson);
        json.add("raisedToError", raised);
        return json;
    }

    private static JsonObject json(Value value) {
        JsonObject json = new JsonObject();
        json.addProperty("value", value.value());
        json.addProperty("origin", value.origin().label());
        return json;
    }

    private static void addIfPresent(JsonObject json, //
                                     String key,
                                     @Nullable String value) {
        if (value != null) {
            json.addProperty(key, value);
        }
    }
}
