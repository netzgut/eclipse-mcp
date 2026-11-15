package net.netzgut.eclipse.mcp.internal.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.jface.action.ActionContributionItem;
import org.eclipse.jface.action.IAction;
import org.eclipse.swt.custom.CLabel;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.Activator;
import net.netzgut.eclipse.mcp.internal.protocol.Exchange;
import net.netzgut.eclipse.mcp.internal.protocol.Implementation;
import net.netzgut.eclipse.mcp.internal.protocol.Protocol;
import net.netzgut.eclipse.mcp.internal.protocol.RequestMeta;

/// The activity view and the status bar item in the test workbench, fed through the plugin's activity log.
@NullMarked
class ActivityUiTest {

    @AfterEach
    void clear() {
        Activator.activity().clear();
        onUi(() -> {
            IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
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

    private static ActivityView showView() {
        return onUi(() -> {
            try {
                IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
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

    private static <T> T onUi(Supplier<T> action) {
        AtomicReference<T> result = new AtomicReference<>();
        PlatformUI.getWorkbench().getDisplay().syncExec(() -> result.set(action.get()));
        return result.get();
    }
}
