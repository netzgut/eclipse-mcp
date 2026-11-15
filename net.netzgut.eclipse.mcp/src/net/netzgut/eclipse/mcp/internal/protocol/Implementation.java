package net.netzgut.eclipse.mcp.internal.protocol;

import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonObject;

/// Name and version of a client or server, as self-reported in `_meta`.
///
/// The values are not verified. They serve display and logging only.
@NullMarked
public record Implementation(String name, //
                             String version) {

    JsonObject toJson() {
        JsonObject json = new JsonObject();
        json.addProperty("name", this.name);
        json.addProperty("version", this.version);
        return json;
    }
}
