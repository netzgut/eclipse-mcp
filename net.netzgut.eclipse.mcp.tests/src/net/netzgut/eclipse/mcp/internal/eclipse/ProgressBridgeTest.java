package net.netzgut.eclipse.mcp.internal.eclipse;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.RequestMeta;

@NullMarked
class ProgressBridgeTest {

    private static final long MILLI = 1_000_000L;

    private final AtomicLong     now      = new AtomicLong(1_000 * MILLI);
    private final List<String>   messages = new ArrayList<>();
    private final ProgressBridge bridge   = new ProgressBridge(new NullProgressMonitor(),   //
                                                               recording(),
                                                               () -> false,
                                                               this.now::get);

    @Test
    void shouldSendTheFirstReportAtOnce() {
        // ACT
        this.bridge.beginTask("Building", 100);

        // ASSERT
        assertEquals(List.of("Building"), this.messages);
    }

    @Test
    void shouldNotSendASubtaskPerFile() {
        // ARRANGE
        this.bridge.beginTask("Building", 100);

        // ACT
        for (int i = 0; i < 1000; i++) {
            this.bridge.subTask("File" + i + ".java");
        }

        // ASSERT
        assertEquals(1, this.messages.size());
    }

    @Test
    void shouldSendTheLatestMessageAfterTheInterval() {
        // ARRANGE
        this.bridge.beginTask("Building", 100);
        this.bridge.subTask("A.java");
        this.bridge.subTask("B.java");

        // ACT
        this.now.addAndGet(250 * MILLI);
        this.bridge.worked(1);

        // ASSERT
        assertEquals(List.of("Building", "Building: B.java"), this.messages);
    }

    private CallContext recording() {
        JsonObject meta = new JsonObject();
        RequestMeta requestMeta = new RequestMeta("2026-07-28", meta, null, null);

        return new CallContext() {

            @Override
            public RequestMeta meta() {
                return requestMeta;
            }

            @Override
            public void progress(double progress, @Nullable Double total, @Nullable String message) {
                ProgressBridgeTest.this.messages.add(String.valueOf(message));
            }

            @Override
            public boolean isCancelled() {
                return false;
            }
        };
    }
}
