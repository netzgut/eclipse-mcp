package net.netzgut.eclipse.mcp.internal.ui;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import org.eclipse.swt.SWTException;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.jspecify.annotations.NullMarked;

import net.netzgut.eclipse.mcp.internal.approval.Prompt;

/// Shows each question in an [ApprovalDialog] on the UI thread, one after the other.
///
/// A modal dialog runs its own event loop, so a second question scheduled on the UI thread would open on top of the
/// first. The questions wait in a queue instead, and the next opens when the current one closed.
@NullMarked
public final class DialogPrompt implements Prompt {

    /// How a dialog ended.
    enum Outcome {
        ALLOW,
        DENY,
        DISMISS
    }

    private record Item(Question question, //
                        Responder responder) {
    }

    private final BooleanSupplier             available;
    private final Executor                    uiThread;
    private final Function<Question, Outcome> dialog;
    private final Deque<Item>                 queue = new ArrayDeque<>();
    private boolean                           showing;

    DialogPrompt(BooleanSupplier available, //
                 Executor uiThread,
                 Function<Question, Outcome> dialog) {
        this.available = available;
        this.uiThread = uiThread;
        this.dialog = dialog;
    }

    /// The prompt of the running workbench. Without one it shows nothing.
    public static DialogPrompt forWorkbench() {
        return new DialogPrompt(PlatformUI::isWorkbenchRunning,
                                runnable -> PlatformUI.getWorkbench().getDisplay().asyncExec(runnable),
                                DialogPrompt::open);
    }

    @Override
    public boolean show(Question question, //
                        Responder responder) {
        if (this.available.getAsBoolean() == false) {
            return false;
        }

        synchronized (this) {
            this.queue.addLast(new Item(question, responder));
            if (this.showing) {
                return true;
            }
            this.showing = true;
        }

        try {
            this.uiThread.execute(this::showAll);
        }
        catch (SWTException | IllegalStateException _) {
            synchronized (this) {
                this.queue.clear();
                this.showing = false;
            }
            return false;
        }

        return true;
    }

    /// Shows the queued questions until none is left. Runs on the UI thread.
    private void showAll() {
        while (true) {
            Item item;
            synchronized (this) {
                item = this.queue.pollFirst();
                if (item == null) {
                    this.showing = false;
                    return;
                }
            }

            Outcome outcome;
            try {
                outcome = this.dialog.apply(item.question());
            }
            catch (VirtualMachineError e) {
                // The next question schedules the queue again
                synchronized (this) {
                    this.showing = false;
                }
                item.responder().dismiss();
                throw e;
            }
            catch (Throwable _) {
                // Such as an SWTError for a lack of handles: without the catch no question would open again
                outcome = Outcome.DISMISS;
            }

            switch (outcome) {
                case ALLOW -> item.responder().allow();
                case DENY -> item.responder().deny();
                case DISMISS -> item.responder().dismiss();
            }
        }
    }

    private static Outcome open(Question question) {
        IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        Shell parent = window == null ? null : window.getShell();
        int code = new ApprovalDialog(parent, question).open();
        if (code == ApprovalDialog.ALLOW) {
            return Outcome.ALLOW;
        }
        if (code == ApprovalDialog.DENY) {
            return Outcome.DENY;
        }

        return Outcome.DISMISS;
    }
}
