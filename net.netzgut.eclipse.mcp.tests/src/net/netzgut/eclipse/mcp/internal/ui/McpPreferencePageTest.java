package net.netzgut.eclipse.mcp.internal.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.PlatformUI;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import net.netzgut.eclipse.mcp.internal.Activator;

/// Builds the page in a shell of the running workbench. Opening it must not touch secure storage.
@NullMarked
class McpPreferencePageTest {

    @Test
    void shouldBuildItsControlsForADisabledWorkspace() {
        // ACT
        List<Throwable> failures = onPage(_ -> {
        });

        // ASSERT
        assertEquals(List.of(), failures);
    }

    @Test
    void shouldDisableTheTokenControlsWhileTheWorkspaceIsOff() {
        // ARRANGE
        assumeFalse(Activator.settings().load().enabled(), "The test workspace has the server enabled");
        List<Boolean> enabled = new ArrayList<>();

        // ACT
        List<Throwable> failures = onPage(page -> enabled.add(page.tokenControlsEnabled()));

        // ASSERT
        assertEquals(List.of(), failures);
        assertEquals(List.of(false), enabled);
    }

    @Test
    void shouldRefuseAMappingWithoutAnEqualsSign() {
        // ARRANGE
        List<Boolean> valid = new ArrayList<>();
        List<@Nullable String> messages = new ArrayList<>();

        // ACT
        List<Throwable> failures = onPage(page -> {
            page.pathMappingsField().setText("/workspace");
            valid.add(page.isValid());
            messages.add(page.getErrorMessage());
            page.pathMappingsField().setText("/workspace=/home/me/workspace");
            valid.add(page.isValid());
        });

        // ASSERT
        assertEquals(List.of(), failures);
        assertFalse(valid.get(0));
        String message = messages.get(0);
        assertTrue(message != null && message.contains("'/workspace'"), String.valueOf(message));
        assertTrue(valid.get(1));
    }

    @Test
    void shouldReadTheApprovalCheckbox() {
        // ARRANGE
        List<Boolean> asked = new ArrayList<>();

        // ACT
        List<Throwable> failures = onPage(page -> {
            page.askBeforeNewClientsField().setSelection(true);
            asked.add(page.entered().askBeforeNewClients());
            page.askBeforeNewClientsField().setSelection(false);
            asked.add(page.entered().askBeforeNewClients());
        });

        // ASSERT
        assertEquals(List.of(), failures);
        assertEquals(List.of(true, false), asked);
    }

    @Test
    void shouldReadTheErrorLogCheckbox() {
        // ARRANGE
        List<Boolean> allowed = new ArrayList<>();

        // ACT
        List<Throwable> failures = onPage(page -> {
            page.agentMayReadErrorLogField().setSelection(true);
            allowed.add(page.entered().agentMayReadErrorLog());
            page.agentMayReadErrorLogField().setSelection(false);
            allowed.add(page.entered().agentMayReadErrorLog());
        });

        // ASSERT
        assertEquals(List.of(), failures);
        assertEquals(List.of(true, false), allowed);
    }

    /// Runs the action on a freshly built page and returns what it threw.
    private static List<Throwable> onPage(Consumer<McpPreferencePage> action) {
        Display display = PlatformUI.getWorkbench().getDisplay();
        List<Throwable> failures = new ArrayList<>();
        display.syncExec(() -> {
            Shell shell = new Shell(display);
            McpPreferencePage page = new McpPreferencePage();
            try {
                page.init(PlatformUI.getWorkbench());
                page.createControl(shell);
                action.accept(page);
            }
            catch (RuntimeException e) {
                failures.add(e);
            }
            finally {
                page.dispose();
                shell.dispose();
            }
        });
        return failures;
    }
}
