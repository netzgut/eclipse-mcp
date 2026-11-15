package net.netzgut.eclipse.mcp.internal.protocol;

import java.util.List;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

/// The resources currently offered.
@NullMarked
public interface ResourceCatalog {

    /// A resource with a fixed URI.
    ///
    /// @param uri the URI the client reads
    /// @param name a short name
    /// @param description what the resource contains, written for the model
    /// @param mimeType the type of the contents
    record Resource(String uri, //
                    String name,
                    String description,
                    String mimeType) {

        JsonObject toJson() {
            JsonObject json = new JsonObject();
            json.addProperty("uri", this.uri);
            json.addProperty("name", this.name);
            json.addProperty("description", this.description);
            json.addProperty("mimeType", this.mimeType);
            return json;
        }
    }

    /// A family of resources whose URIs follow an RFC 6570 template, such
    /// as `eclipse://problems/{project}`.
    record Template(String uriTemplate, //
                    String name,
                    String description,
                    String mimeType) {

        JsonObject toJson() {
            JsonObject json = new JsonObject();
            json.addProperty("uriTemplate", this.uriTemplate);
            json.addProperty("name", this.name);
            json.addProperty("description", this.description);
            json.addProperty("mimeType", this.mimeType);
            return json;
        }
    }

    /// The text contents of one resource.
    record Contents(String uri, //
                    String mimeType,
                    String text) {

        JsonObject toJson() {
            JsonObject json = new JsonObject();
            json.addProperty("uri", this.uri);
            json.addProperty("mimeType", this.mimeType);
            json.addProperty("text", this.text);
            return json;
        }
    }

    /// An empty catalog.
    ResourceCatalog NONE = new ResourceCatalog() {

        @Override
        public List<Resource> resources() {
            return List.of();
        }

        @Override
        public List<Template> templates() {
            return List.of();
        }

        @Override
        public @Nullable Contents read(String uri) {
            return null;
        }
    };

    /// The resources with fixed URIs, in a stable order.
    List<Resource> resources();

    /// The URI templates, in a stable order.
    List<Template> templates();

    /// The contents behind a URI. Absent when no resource has that URI.
    @Nullable
    Contents read(String uri);
}
