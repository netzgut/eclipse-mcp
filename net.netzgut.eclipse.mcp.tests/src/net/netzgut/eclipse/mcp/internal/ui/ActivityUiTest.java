package net.netzgut.eclipse.mcp.internal.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.jface.action.ActionContributionItem;
import org.eclipse.jface.action.IAction;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CLabel;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.Activator;
import net.netzgut.eclipse.mcp.internal.approval.ApprovalAdmission;
import net.netzgut.eclipse.mcp.internal.approval.ClientApprovals;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.Caller;
import net.netzgut.eclipse.mcp.internal.protocol.Exchange;
import net.netzgut.eclipse.mcp.internal.protocol.Implementation;
import net.netzgut.eclipse.mcp.internal.protocol.Incoming;
import net.netzgut.eclipse.mcp.internal.protocol.McpRequest;
import net.netzgut.eclipse.mcp.internal.protocol.McpServer;
import net.netzgut.eclipse.mcp.internal.protocol.MessageParser;
import net.netzgut.eclipse.mcp.internal.protocol.Protocol;
import net.netzgut.eclipse.mcp.internal.protocol.Reply;
import net.netzgut.eclipse.mcp.internal.protocol.RequestMeta;
import net.netzgut.eclipse.mcp.internal.protocol.ResourceCatalog;
import net.netzgut.eclipse.mcp.internal.protocol.Tool;
import net.netzgut.eclipse.mcp.internal.protocol.ToolDefinition;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;

/// The activity view and the status bar item in the test workbench, fed through the plugin's activity log.
@NullMarked
class ActivityUiTest {

    @AfterEach
    void clear() {
        Activator.activity().clear();
        Activator.approvals().clear();
        onUi(() -> {
            IWorkbenchPage page = page();
            page.hideView(page.findView(ActivityView.ID));
            return Boolean.TRUE;
        });
    }

    @Test
    void shouldListACallInTheView() {
        // ARRANGE
        ActivityView view = showView();

        // ACT
        Activator.activity().answered(toolCall());

        // ASSERT
        int rows = onUi(() -> {
            view.refresh();
            return view.rows();
        });
        assertEquals(1, rows);
    }

    @Test
    void shouldCopyTheSelectedRows() {
        // ARRANGE
        ActivityView view = showView();
        Activator.activity().answered(toolCall());
        Activator.activity().answered(toolCall());
        onUi(() -> {
            view.refresh();
            view.select(2);
            return Boolean.TRUE;
        });

        // ACT
        String copied = onUi(view::copiedRows);

        // ASSERT
        assertEquals(3, copied.lines().count(), copied);
    }

    @Test
    void shouldCopyNothingWithoutASelection() {
        // ARRANGE
        ActivityView view = showView();
        Activator.activity().answered(toolCall());
        onUi(() -> {
            view.refresh();
            return Boolean.TRUE;
        });

        // ACT
        String copied = onUi(view::copiedRows);

        // ASSERT
        assertEquals("", copied);
    }

    @Test
    void shouldShowAnIconOnEveryToolbarButton() {
        // ARRANGE
        ActivityView view = showView();

        // ACT
        List<String> withoutIcon =
            onUi(() -> Arrays.stream(view.getViewSite().getActionBars().getToolBarManager().getItems()) //
                             .filter(ActionContributionItem.class::isInstance) //
                             .map(item -> ((ActionContributionItem) item).getAction()) //
                             .filter(action -> action.getImageDescriptor() == null) //
                             .map(IAction::getText) //
                             .toList());

        // ASSERT
        assertEquals(List.of(), withoutIcon);
    }

    @Test
    void shouldShowTheLatestClientInTheStatusBarItem() {
        // ARRANGE
        Activator.activity().answered(toolCall());

        // ACT
        String text = onUi(() -> {
            Shell shell = new Shell(PlatformUI.getWorkbench().getDisplay());
            try {
                CLabel label = (CLabel) new StatusItem().createControl(shell);
                return label.getText();
            }
            finally {
                shell.dispose();
            }
        });

        // ASSERT
        assertTrue(text.startsWith("MCP"), text);
    }

    @Test
    void shouldRunACallOnceTheUserAllowsItInTheDialog() throws Exception {
        // ARRANGE
        ActivityView view = showView();
        McpServer server = new McpServer(new Implementation("test", "1"),
                                         null,
                                         () -> List.of(new EchoTool()),
                                         ResourceCatalog.NONE,
                                         McpServer.Observer.NONE,
                                         _ -> {
                                         },
                                         new ApprovalAdmission(Activator.approvals(), () -> true));
        McpRequest request = request("{\"name\":\"echo\",\"arguments\":{}}");
        CompletableFuture<Reply> reply = CompletableFuture.supplyAsync(() -> server.handle(request,
                                                                                         CallContext.of(request.meta(),
                                                                                                        _ -> {
                                                                                                        },
                                                                                                        () -> false,
                                                                                                        "127.0.0.1")));

        // ACT
        assertTrue(pressInDialog("Allow"), "No approval dialog opened");

        // ASSERT
        JsonObject result = reply.get(10, TimeUnit.SECONDS).body().getAsJsonObject("result");
        assertFalse(result.get("isError").getAsBoolean(), result.toString());
        int clients = onUi(() -> {
            view.refresh();
            return view.clientRows();
        });
        assertEquals(1, clients);
    }

    @Test
    void shouldHideARevokedClient() throws Exception {
        // ARRANGE
        ActivityView view = showView();
        CompletableFuture<ClientApprovals.State> asked =
            CompletableFuture.supplyAsync(() -> Activator.approvals()
                                                         .ask(new Caller("claude-code", "2.1", "127.0.0.1"), "echo"));
        assertTrue(pressInDialog("Deny"), "No approval dialog opened");
        asked.get(10, TimeUnit.SECONDS);

        // ACT
        int clients = onUi(() -> {
            view.refresh();
            view.forgetFirstClient();
            view.refresh();
            return view.clientRows();
        });

        // ASSERT
        assertEquals(0, clients);
        assertEquals(List.of(), Activator.approvals().entries());
    }

    /// Waits up to ten seconds for the approval dialog and presses one of its buttons.
    private static boolean pressInDialog(String label) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            boolean pressed = onUi(() -> {
                for (Shell shell : PlatformUI.getWorkbench().getDisplay().getShells()) {
                    if (shell.isDisposed() == false && ApprovalDialog.TITLE.equals(shell.getText())) {
                        Button button = button(shell, label);
                        if (button != null) {
                            button.notifyListeners(SWT.Selection, new Event());
                            return Boolean.TRUE;
                        }
                    }
                }
                return Boolean.FALSE;
            });
            if (pressed) {
                return true;
            }
            Thread.sleep(50);
        }

        return false;
    }

    private static @Nullable Button button(Composite parent, String label) {
        for (Control child : parent.getChildren()) {
            if (child instanceof Button button && label.equals(button.getText())) {
                return button;
            }
            if (child instanceof Composite composite) {
                Button found = button(composite, label);
                if (found != null) {
                    return found;
                }
            }
        }

        return null;
    }

    private static McpRequest request(String params) {
        JsonObject body = JsonParser.parseString("""
            {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {}}
            """).getAsJsonObject();
        JsonObject parameters = JsonParser.parseString(params).getAsJsonObject();
        parameters.add("_meta", JsonParser.parseString("""
            {"io.modelcontextprotocol/protocolVersion": "2026-07-28",
             "io.modelcontextprotocol/clientInfo": {"name": "ui-test", "version": "1"},
             "io.modelcontextprotocol/clientCapabilities": {}}
            """));
        body.add("params", parameters);
        return ((Incoming.Request) MessageParser.parse(body.toString())).request();
    }

    /// Answers every call with "ok".
    private static final class EchoTool implements Tool {

        @Override
        public ToolDefinition definition() {
            return new ToolDefinition("echo", null, "Answers ok.", JsonParser.parseString("{\"type\":\"object\"}")
                                                                              .getAsJsonObject(), null, null);
        }

        @Override
        public ToolResult call(JsonObject arguments, CallContext context) {
            return ToolResult.of("ok", null);
        }
    }

    private static ActivityView showView() {
        return onUi(() -> {
            try {
                IWorkbenchPage page = page();
                return (ActivityView) page.showView(ActivityView.ID);
            }
            catch (PartInitException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private static Exchange toolCall() {
        RequestMeta meta =
            new RequestMeta(Protocol.VERSION, new JsonObject(), new Implementation("claude-code", "2.1"), null);
        return new Exchange(Instant.now(),
                            meta,
                            "tools/call",
                            "list_projects",
                            new JsonObject(),
                            Duration.ofMillis(3),
                            Exchange.Outcome.OK,
                            "2 projects");
    }

    /// The page of the active window, or of the first window while none is active yet. On a slow start the tests can run
    /// before the workbench activates its window.
    private static IWorkbenchPage page() {
        IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        if (window == null) {
            window = PlatformUI.getWorkbench().getWorkbenchWindows()[0];
        }

        return window.getActivePage();
    }

    private static <T> T onUi(Supplier<T> action) {
        AtomicReference<T> result = new AtomicReference<>();
        PlatformUI.getWorkbench().getDisplay().syncExec(() -> result.set(action.get()));
        return result.get();
    }
}
