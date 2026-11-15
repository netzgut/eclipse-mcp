package net.netzgut.eclipse.mcp.internal.tools;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;

/// One page of a tool's result list.
///
/// The cursor holds the offset of the next page and a short hash of the query it belongs to, opaque
/// to the client. It holds no server state, so a list that changed between two calls may show an
/// item twice or skip one. A cursor from another query is refused. A cursor past the end of a list
/// that shrank gives an empty last page.
///
/// @param items the items of this page
/// @param offset the index of the first item in the full list
/// @param total the size of the full list
/// @param nextCursor the cursor of the next page, absent on the last page
/// @param shrunk the cursor pointed past the end: the list is shorter than when the cursor was
///            handed out
@NullMarked
public record Page<T>(List<T> items, int offset, int total, @Nullable String nextCursor, boolean shrunk) {

    /// The default number of items per page.
    public static final int DEFAULT_LIMIT = 100;

    private static final String PREFIX = "offset:";
    private static final String SEPARATOR = ":";
    private static final int QUERY_HASH_BYTES = 6;

    public Page {
        items = List.copyOf(items);
    }

    /// The page the call's `cursor` argument names, or the first one.
    ///
    /// @throws ToolFailure for a cursor this server did not hand out, or one from another call
    public static <T> Page<T> of(List<T> all, //
                                 Arguments arguments,
                                 int limit) throws ToolFailure {
        return of(all, //
                  arguments.cursor(),
                  arguments.query(),
                  limit);
    }

    /// The whole list as one page, for a result that is never paged.
    public static <T> Page<T> all(List<T> all) {
        return new Page<>(all, //
                          0,
                          all.size(),
                          null,
                          false);
    }

    /// The page of `all` that starts at `cursor`, or at the start without one.
    ///
    /// @param query names the call, such as [Arguments#query]; a cursor is valid for the same query
    ///            only
    /// @throws ToolFailure for a cursor this server did not hand out, or one from another query
    public static <T> Page<T> of(List<T> all, //
                                 @Nullable String cursor,
                                 String query,
                                 int limit) throws ToolFailure {
        if (limit < 1) {
            throw new IllegalArgumentException("A page holds at least one item: " + limit);
        }

        int offset = offset(cursor, query);
        if (offset > all.size()) {
            return new Page<>(List.of(), //
                              all.size(),
                              all.size(),
                              null,
                              true);
        }

        int end = (int) Math.min(all.size(), (long) offset + limit);
        String next = null;
        if (end < all.size()) {
            next = encode(end, query);
        }

        return new Page<>(all.subList(offset, end), //
                          offset,
                          all.size(),
                          next,
                          false);
    }

    /// Whether items were left out of this page.
    public boolean isPartial() {
        return this.items.size() < this.total;
    }

    private static int offset(@Nullable String cursor, //
                              String query) throws ToolFailure {
        if (cursor == null) {
            return 0;
        }

        String decoded;
        int offset;
        String hash;

        try {
            decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            String[] parts = decoded.split(SEPARATOR);
            if (decoded.startsWith(PREFIX) == false || parts.length != 3) {
                throw invalidCursor();
            }

            offset = Integer.parseInt(parts[1]);
            hash = parts[2];
        }
        catch (IllegalArgumentException _) {
            // NumberFormatException is an IllegalArgumentException
            throw invalidCursor();
        }

        if (offset < 0) {
            throw invalidCursor();
        }

        if (hash.equals(hash(query)) == false) {
            throw new ToolFailure("This cursor belongs to another call. Pass the same arguments as the call that "
                                  + "returned it, or call again without a cursor.");
        }

        return offset;
    }

    private static ToolFailure invalidCursor() {
        return new ToolFailure("Invalid cursor. Call again without a cursor to start from the beginning.");
    }

    private static String encode(int offset, String query) {
        byte[] bytes = (PREFIX + offset + SEPARATOR + hash(query)).getBytes(StandardCharsets.UTF_8);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String hash(String query) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(query.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, QUERY_HASH_BYTES);
        }
        catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Every Java runtime has SHA-256", e);
        }
    }
}
