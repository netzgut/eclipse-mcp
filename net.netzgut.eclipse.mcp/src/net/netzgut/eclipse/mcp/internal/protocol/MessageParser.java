package net.netzgut.eclipse.mcp.internal.protocol;

import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.util.Objects;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

/// Turns one HTTP request body into an [Incoming].
///
/// The body must be a single JSON-RPC object in strict JSON. Batches are rejected. A request must
/// carry `_meta` with a supported `protocolVersion` and with `clientCapabilities`. Every rejection
/// carries the HTTP status 400.
@NullMarked
public final class MessageParser {

    private static final String INITIALIZE = "initialize";

    /// Parses and validates a request body. Never throws.
    public static Incoming parse(String body) {
        try {
            JsonObject message = parseObject(body);
            return classify(message);
        }
        catch (Rejection rejection) {
            return new Incoming.Rejected(rejection.reply);
        }
    }

    private static JsonObject parseObject(String body) throws Rejection {
        JsonElement element;
        try (JsonReader reader = new JsonReader(new StringReader(body))) {
            reader.setStrictness(Strictness.STRICT);
            element = JsonParser.parseReader(reader);
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw rejection(null, //
                                ErrorCode.PARSE_ERROR,
                                "Parse error: content after the JSON value");
            }
        }
        catch (JsonParseException | IOException | IllegalStateException e) {
            throw rejection(null, //
                            ErrorCode.PARSE_ERROR,
                            "Parse error: " + e.getMessage());
        }

        if (element instanceof JsonObject object) {
            return object;
        }

        throw rejection(null, //
                        ErrorCode.INVALID_REQUEST,
                        "A message must be a single JSON-RPC object");
    }

    private static Incoming classify(JsonObject message) throws Rejection {
        JsonPrimitive id = readableId(message);

        if (isString(message.get("jsonrpc"), Protocol.JSONRPC_VERSION) == false) {
            throw rejection(id, //
                            ErrorCode.INVALID_REQUEST,
                            "jsonrpc must be \"2.0\"");
        }

        String method = string(message.get("method"));
        if (method == null) {
            throw rejection(id, //
                            ErrorCode.INVALID_REQUEST,
                            "method must be a string");
        }

        JsonElement paramsElement = message.get("params");
        JsonObject params = new JsonObject();
        if (paramsElement instanceof JsonObject paramsObject) {
            params = paramsObject;
        }
        else if (paramsElement != null) {
            throw rejection(id, //
                            ErrorCode.INVALID_REQUEST,
                            "params must be an object");
        }

        if (message.has("id") == false) {
            return new Incoming.Notification(method);
        }

        if (id == null) {
            throw rejection(null, //
                            ErrorCode.INVALID_REQUEST,
                            "id must be a string or an integer");
        }

        if (INITIALIZE.equals(method)) {
            throw unsupportedVersion(id, params.get("protocolVersion"));
        }

        RequestMeta meta = meta(id, params);
        return new Incoming.Request(new McpRequest(id, method, params, meta));
    }

    private static RequestMeta meta(JsonPrimitive id, //
                                    JsonObject params) throws Rejection {
        JsonObject meta = requireObject(id, //
                                        params.get(Protocol.META),
                                        "params._meta is missing");

        JsonElement versionElement = meta.get(Protocol.META_PROTOCOL_VERSION);
        String version = string(versionElement);
        if (version == null) {
            throw rejection(id, ErrorCode.INVALID_PARAMS, "_meta lacks " + Protocol.META_PROTOCOL_VERSION);
        }

        if (Protocol.SUPPORTED_VERSIONS.contains(version) == false) {
            throw unsupportedVersion(id, versionElement);
        }

        JsonObject capabilities = requireObject(id,
                                                meta.get(Protocol.META_CLIENT_CAPABILITIES),
                                                "_meta lacks " + Protocol.META_CLIENT_CAPABILITIES);

        Implementation clientInfo = implementation(meta.get(Protocol.META_CLIENT_INFO));
        JsonPrimitive progressToken = stringOrInteger(meta.get(Protocol.META_PROGRESS_TOKEN));

        return new RequestMeta(version, capabilities, clientInfo, progressToken);
    }

    private static JsonObject requireObject(JsonPrimitive id,
                                            @Nullable JsonElement element,
                                            String error) throws Rejection {
        if (element instanceof JsonObject object) {
            return object;
        }

        throw rejection(id, //
                        ErrorCode.INVALID_PARAMS,
                        error);
    }

    /// The id if it is a string or an integer, so that even an error about another field can
    /// carry it.
    private static @Nullable JsonPrimitive readableId(JsonObject message) {
        return stringOrInteger(message.get("id"));
    }

    private static @Nullable JsonPrimitive stringOrInteger(@Nullable JsonElement element) {
        if (element instanceof JsonPrimitive primitive) {
            if (primitive.isString()) {
                return primitive;
            }

            if (primitive.isNumber() && isInteger(primitive)) {
                return primitive;
            }
        }

        return null;
    }

    /// Whether a JSON number is an integer. A number [BigDecimal] cannot hold, such as
    /// `1e2147483648`, is not.
    private static boolean isInteger(JsonPrimitive number) {
        try {
            return number.getAsBigDecimal().stripTrailingZeros().scale() <= 0;
        }
        catch (NumberFormatException | ArithmeticException _) {
            return false;
        }
    }

    /// The client's self-description. A malformed one is dropped: it serves display only.
    private static @Nullable Implementation implementation(@Nullable JsonElement element) {
        if (element instanceof JsonObject object) {
            String name = string(object.get("name"));
            String version = string(object.get("version"));
            if (name != null && version != null) {
                return new Implementation(name, version);
            }
        }

        return null;
    }

    private static @Nullable String string(@Nullable JsonElement element) {
        if (element instanceof JsonPrimitive primitive && primitive.isString()) {
            return primitive.getAsString();
        }

        return null;
    }

    private static boolean isString(@Nullable JsonElement element, //
                                    String expected) {
        return expected.equals(string(element));
    }

    private static Rejection unsupportedVersion(JsonPrimitive id, @Nullable JsonElement requested) {
        JsonArray supported = new JsonArray();
        Protocol.SUPPORTED_VERSIONS.forEach(supported::add);

        JsonObject data = new JsonObject();
        data.add("supported", supported);
        data.add("requested", Objects.requireNonNullElse(requested, JsonNull.INSTANCE));

        String message = "Unsupported protocol version. This server supports " + Protocol.VERSION;
        Reply reply = Reply.error(id, //
                                  ErrorCode.UNSUPPORTED_PROTOCOL_VERSION,
                                  message,
                                  data,
                                  Reply.BAD_REQUEST);
        return new Rejection(reply);
    }

    private static Rejection rejection(@Nullable JsonPrimitive id, //
                                       ErrorCode code,
                                       String message) {
        Reply reply = Reply.error(id, //
                                  code,
                                  message,
                                  null,
                                  Reply.BAD_REQUEST);
        return new Rejection(reply);
    }

    /// Ends parsing early with a finished error reply.
    private static final class Rejection extends Exception {

        private static final long serialVersionUID = 1L;

        private final transient Reply reply;

        Rejection(Reply reply) {
            super(null, //
                  null,
                  false,
                  false);
            this.reply = reply;
        }
    }

    private MessageParser() {
        // Static functions only
    }
}
