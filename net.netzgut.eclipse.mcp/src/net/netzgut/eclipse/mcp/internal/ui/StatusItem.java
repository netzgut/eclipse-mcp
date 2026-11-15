package net.netzgut.eclipse.mcp.internal.ui;

import java.util.List;
import java.util.function.Consumer;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CLabel;
import org.eclipse.swt.events.MouseAdapter;
import org.eclipse.swt.events.MouseEvent;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.menus.WorkbenchWindowControlContribution;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.Activator;
import net.netzgut.eclipse.mcp.internal.ServerController;

/// The status bar item: whether the server runs, on which port, and the most recent client. A click
/// opens the MCP Activity view.
@NullMarked
public final class StatusItem extends WorkbenchWindowControlContribution {

    private static final int REFRESH_MILLIS = 60_000;

    private @Nullable CLabel                        label;
    private final Consumer<ServerController.Status> statusListener   = _ -> refreshLater();
    private final Runnable                          activityListener = this::refreshLater;

    /// Re-reads the recent clients once a minute while some are listed, so a client that went quiet
    /// drops out.
    private final Runnable tick = this::refresh;

    public StatusItem() {
        super("net.netzgut.eclipse.mcp.statusItem");
    }

    /// The parameter is `@Nullable`: the unannotated workbench API promises nothing.
    @Override
    protected Control createControl(@Nullable Composite parent) {
        if (parent == null) {
            throw new IllegalStateException("The workbench passes a parent");
        }

        CLabel created = new CLabel(parent, SWT.NONE);
        created.addMouseListener(new MouseAdapter() {

            @Override
            public void mouseUp(@Nullable MouseEvent event) {
                openActivityView();
            }
        });

        this.label = created;

        Activator.controller().addListener(this.statusListener);
        Activator.activity().addListener(this.activityListener);

        created.addDisposeListener(_ -> {
            Activator.controller().removeListener(this.statusListener);
            Activator.activity().removeListener(this.activityListener);
        });

        refresh();

        return created;
    }

    private void refreshLater() {
        CLabel current = this.label;
        if (current == null || current.isDisposed()) {
            return;
        }

        current.getDisplay().asyncExec(this::refresh);
    }

    private void refresh() {
        CLabel current = this.label;
        if (current == null || current.isDisposed()) {
            return;
        }

        ServerController.Status status = Activator.controller().status();
        List<String> clients = Activator.activity().recentClients();
        current.setText(StatusText.label(status, clients));
        current.setToolTipText(StatusText.tooltip(status, clients));
        current.getParent().layout(true);

        if (clients.isEmpty()) {
            return;
        }

        current.getDisplay().timerExec(REFRESH_MILLIS, this.tick);
    }

    private void openActivityView() {
        IWorkbenchWindow window = getWorkbenchWindow();
        if (window == null || window.getActivePage() == null) {
            return;
        }
        try {
            window.getActivePage().showView(ActivityView.ID);
        }
        catch (PartInitException e) {
            Activator.logError("Cannot open the MCP Activity view", e);
        }
    }
}
