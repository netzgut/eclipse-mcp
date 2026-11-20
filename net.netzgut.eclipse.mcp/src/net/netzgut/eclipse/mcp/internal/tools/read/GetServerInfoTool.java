package net.netzgut.eclipse.mcp.internal.tools.read;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.Protocol;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.PathMapping;
import net.netzgut.eclipse.mcp.internal.settings.Settings;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.Json;

/// `get_server_info`: version, enabled tiers, path mappings and workspace state.
@NullMarked
public final class GetServerInfoTool extends BaseTool {

    private static final String NAME  = "get_server_info";
    private static final String TITLE = "Server Info";

    private static final String DESCRIPTION =
        "Shows the server version, the enabled permission tiers (read, edit, build, launch, debug), the configured path "
                                              + "mappings, the number of open projects and whether Eclipse builds automatically. Call it when a "
                                              + "tool is missing or a path does not resolve.";

    private static final String INPUT_SCHEMA = """
                                               {"type": "object", "properties": {}, "additionalProperties": false}
                                               """;

    private static final JsonObject OUTPUT_SCHEMA =
        JsonParser.parseString("""
                               {"type": "object", "properties": {
                                  "version": {"type": "string"}, "protocolVersion": {"type": "string"},
                                  "workspace": {"type": "string"}, "tiers": {"type": "array", "items": {"type": "string"}},
                                  "pathMappings": {"type": "array", "items": {"type": "string"}},
                                  "openProjects": {"type": "integer"}, "autoBuild": {"type": "boolean"}},
                                "required": ["version", "protocolVersion", "workspace", "tiers", "pathMappings",
                                             "openProjects", "autoBuild"]}
                               """)
                  .getAsJsonObject();

    private final Environment environment;

    public GetServerInfoTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.READ, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, CallContext context) {
        Settings settings = this.environment.settings().get();
        long openProjects = Arrays.stream(ResourcesPlugin.getWorkspace().getRoot().getProjects()) //
                                  .filter(IProject::isOpen) //
                                  .count();

        boolean autoBuild = ResourcesPlugin.getWorkspace().isAutoBuilding();
        List<String> tierNames = Arrays.stream(Tier.values()) //
                                       .filter(settings.tiers()::contains) //
                                       .map(tier -> tier.name().toLowerCase(Locale.ROOT)) //
                                       .toList();

        List<String> mappings = settings.pathMappings() //
                                        .stream() //
                                        .map(PathMapping::format) //
                                        .toList();

        JsonObject info = new JsonObject();
        info.addProperty("version", this.environment.serverVersion());
        info.addProperty("protocolVersion", Protocol.VERSION);
        info.addProperty("workspace", settings.label());
        info.add("tiers", Json.strings(tierNames));
        info.add("pathMappings", Json.strings(mappings));
        info.addProperty("openProjects", openProjects);
        info.addProperty("autoBuild", autoBuild);

        String mappingText = "inferred from each call's paths";
        if (mappings.isEmpty() == false) {
            mappingText = String.join(", ", mappings);
        }

        String text = """
                      Eclipse MCP server %s (MCP %s), workspace %s
                      Tiers: %s
                      Path mapping: %s
                      Open projects: %d. Build automatically: %s.""".formatted(this.environment.serverVersion(),
                                                                               Protocol.VERSION,
                                                                               settings.label(),
                                                                               String.join(", ", tierNames),
                                                                               mappingText,
                                                                               openProjects,
                                                                               autoBuild);

        return ToolResult.of(text, info);
    }
}
