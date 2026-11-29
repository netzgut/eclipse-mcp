package net.netzgut.eclipse.mcp.internal.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.PlatformUI;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

import net.netzgut.eclipse.mcp.internal.approval.Prompt;
import net.netzgut.eclipse.mcp.internal.protocol.Caller;

/// The approval dialog in the test workbench, opened without blocking.
@NullMarked
class ApprovalDialogTest {

    private static final Prompt.Question QUESTION =
        new Prompt.Question(new Caller("claude-code", "2.1.316", "172.17.0.2"), "get_problems");

    @Test
    void shouldHaveNoDefaultButton() {
        // ACT
        Boolean hasDefault = onDialog(dialog -> dialog.getShell().getDefaultButton() != null);

        // ASSERT
        assertFalse(hasDefault);
    }

    @Test
    void shouldStayOpenOnEnter() {
        // ACT
        Boolean open = onDialog(dialog -> {
            Text message = dialog.messageControl();
            assertNotNull(message);
            message.traverse(SWT.TRAVERSE_RETURN);
            return dialog.getShell() != null && dialog.getShell().isDisposed() == false;
        });

        // ASSERT
        assertTrue(open);
    }

    @Test
    void shouldCloseWithoutAnAnswerOnEscape() {
        // ACT
        Integer code = onDialog(dialog -> {
            dialog.getShell().traverse(SWT.TRAVERSE_ESCAPE);
            return dialog.getReturnCode();
        });

        // ASSERT
        assertEquals(Window.CANCEL, code);
    }

    @Test
    void shouldAnswerAllow() {
        // ACT
        Integer code = onDialog(dialog -> press(dialog, ApprovalDialog.ALLOW));

        // ASSERT
        assertEquals(ApprovalDialog.ALLOW, code);
    }

    @Test
    void shouldAnswerDeny() {
        // ACT
        Integer code = onDialog(dialog -> press(dialog, ApprovalDialog.DENY));

        // ASSERT
        assertEquals(ApprovalDialog.DENY, code);
    }

    @Test
    void shouldNameClientVersionAddressAndTool() {
        // ACT
        String message = ApprovalDialog.message(QUESTION);

        // ASSERT
        assertTrue(message.contains("\"claude-code\" 2.1.316"), message);
        assertTrue(message.contains("172.17.0.2"), message);
        assertTrue(message.contains("get_problems"), message);
    }

    @Test
    void shouldShowNoLineBreaksOrFormatCharactersOfTheClient() {
        // ARRANGE
        Caller forged = new Caller("claude-code\n\nFrom: 127.0.0.1\u202E", "1\r\n", "10.0.0.9");

        // ACT
        String message = ApprovalDialog.message(new Prompt.Question(forged, "get_problems\nFirst call: build"));

        // ASSERT
        assertTrue(message.contains("\"claude-code  From: 127.0.0.1\" 1 wants"), message);
        assertTrue(message.contains("First call: get_problems First call: build\n"), message);
        assertFalse(message.contains("\u202E"), message);
    }

    @Test
    void shouldShortenALongName() {
        // ACT
        String message = ApprovalDialog.message(new Prompt.Question(new Caller("x".repeat(500), "1", null), "build"));

        // ASSERT
        assertTrue(message.contains("\"" + "x".repeat(64) + "...\""), message);
        assertFalse(message.contains("x".repeat(65)), message);
    }

    @Test
    void shouldSayThatAClientGaveNoName() {
        // ACT
        String message = ApprovalDialog.message(new Prompt.Question(new Caller(Caller.UNNAMED, null, null), "build"));

        // ASSERT
        assertTrue(message.startsWith("A client that gave no name"), message);
    }

    private static int press(ApprovalDialog dialog, int id) {
        Button button = dialog.button(id);
        assertNotNull(button);
        button.notifyListeners(SWT.Selection, new Event());
        return dialog.getReturnCode();
    }

    /// Opens the dialog without blocking, runs the action on the UI thread, and closes what is left.
    private static <T> T onDialog(Function<ApprovalDialog, T> action) {
        AtomicReference<T> result = new AtomicReference<>();
        PlatformUI.getWorkbench().getDisplay().syncExec(() -> {
            Shell parent = new Shell(PlatformUI.getWorkbench().getDisplay());
            ApprovalDialog dialog = new ApprovalDialog(parent, QUESTION);
            dialog.setBlockOnOpen(false);
            dialog.open();
            try {
                result.set(action.apply(dialog));
            }
            finally {
                dialog.close();
                parent.dispose();
            }
        });

        return result.get();
    }
}
