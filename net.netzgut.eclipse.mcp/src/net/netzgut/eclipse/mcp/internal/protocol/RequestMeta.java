package net.netzgut.eclipse.mcp.internal.protocol;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/// The per-request protocol fields from a request's `_meta`.
///
/// @param protocolVersion the protocol version the request is written in
/// @param clientCapabilities the capabilities the client declared for this request
/// @param clientInfo the client's name and version, absent when the client sent none
/// @param progressToken the token for progress notifications, absent when the client wants none
@NullMarked
public record RequestMeta(String protocolVersion,
                          JsonObject clientCapabilities,
                          @Nullable Implementation clientInfo,
                          @Nullable JsonPrimitive progressToken) {
}
