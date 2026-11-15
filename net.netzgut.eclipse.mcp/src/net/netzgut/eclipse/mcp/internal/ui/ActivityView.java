package net.netzgut.eclipse.mcp.internal.ui;

import java.time.ZoneId;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import org.eclipse.debug.ui.DebugUITools;
import org.eclipse.debug.ui.IDebugUIConstants;
import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IToolBarManager;
import org.eclipse.jface.action.MenuManager;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.swt.SWT;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Table;
import org.eclipse.ui.ISharedImages;
import org.eclipse.ui.IWorkbenchCommandConstants;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.actions.ActionFactory;
import org.eclipse.ui.dialogs.PreferencesUtil;
import org.eclipse.ui.part.ViewPart;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.Activator;
import net.netzgut.eclipse.mcp.internal.ServerController;
import net.netzgut.eclipse.mcp.internal.activity.ActivityLog;

/// The "MCP Activity" view: the last tool calls with time, client, tool, arguments, duration and
/// outcome, newest first, and buttons to stop or start the server.
@NullMarked
public final class ActivityView extends ViewPart {

    public static final String ID = "net.netzgut.eclipse.mcp.activity";

    private static final String PREFERENCE_PAGE = "net.netzgut.eclipse.mcp.preferences";

    private @Nullable TableViewer                   viewer;
    private final ZoneId                            zone             = ZoneId.systemDefault();
    private final Runnable                          activityListener = this::refreshLater;
    private final Consumer<ServerController.Status> statusListener   = _ -> refreshLater();
    private final Action                            stop             = new Action("Stop Server") {

                                                                         @Override
                                                                         public void run() {
                                                                             Activator.controller().stopServing();
                                                                         }
                                                                     };
    private final Action                            start            = new Action("Start Server") {

                                                                         @Override
                                                                         public void run() {
                                                                             Activator.controller()
                                                                                      .apply(Activator.settings()
                                                                                                      .load());
                                                                         }
                                                                     };

    /// The parameter is `@Nullable`: the unannotated workbench API promises nothing.
    @Override
    public void createPartControl(@Nullable Composite parent) {
        if (parent == null) {
            throw new IllegalStateException("The workbench passes a parent");
        }

        TableViewer created = new TableViewer(parent, SWT.FULL_SELECTION | SWT.MULTI | SWT.V_SCROLL | SWT.H_SCROLL);
        Table table = created.getTable();
        table.setHeaderVisible(true);
        table.setLinesVisible(true);

        for (ActivityColumns.Column column : ActivityColumns.of(this.zone)) {
            column(created, column);
        }

        created.setContentProvider(ArrayContentProvider.getInstance());

        this.viewer = created;

        ISharedImages images = PlatformUI.getWorkbench().getSharedImages();
        this.stop.setImageDescriptor(images.getImageDescriptor(ISharedImages.IMG_ELCL_STOP));
        this.start.setImageDescriptor(DebugUITools.getImageDescriptor(IDebugUIConstants.IMG_ACT_RUN));
        this.stop.setToolTipText("Stop the MCP server until Eclipse restarts or the preferences are applied");
        this.start.setToolTipText("Start the MCP server, if it is enabled in the preferences");

        Action clear = new Action("Clear") {

            @Override
            public void run() {
                Activator.activity().clear();
            }
        };

        clear.setImageDescriptor(images.getImageDescriptor(ISharedImages.IMG_ETOOL_CLEAR));

        Action preferences = new Action("Preferences...") {

            @Override
            public void run() {
                PreferencesUtil.createPreferenceDialogOn(getSite().getShell(), PREFERENCE_PAGE, null, null).open();
            }
        };

        IToolBarManager toolbar = getViewSite().getActionBars().getToolBarManager();
        toolbar.add(this.start);
        toolbar.add(this.stop);
        toolbar.add(clear);

        getViewSite().getActionBars().getMenuManager().add(preferences);
        contextMenu(created);

        Activator.activity().addListener(this.activityListener);
        Activator.controller().addListener(this.statusListener);

        refresh();
    }

    @Override
    public void setFocus() {
        TableViewer current = this.viewer;
        if (current == null) {
            return;
        }

        current.getTable().setFocus();
    }

    @Override
    public void dispose() {
        Activator.activity().removeListener(this.activityListener);
        Activator.controller().removeListener(this.statusListener);
        super.dispose();
    }

    /// The number of rows, for tests.
    int rows() {
        TableViewer current = this.viewer;
        if (current == null) {
            return 0;
        }

        return current.getTable().getItemCount();
    }

    /// The context menu of the table: copy the selected rows, or only their arguments or results.
    /// Copy is also Edit > Copy and Ctrl+C.
    private void contextMenu(TableViewer viewer) {
        Action copy = copyAction("Copy", calls -> ActivityColumns.rows(calls, this.zone));
        copy.setImageDescriptor(PlatformUI.getWorkbench().getSharedImages()
                                          .getImageDescriptor(ISharedImages.IMG_TOOL_COPY));
        copy.setActionDefinitionId(IWorkbenchCommandConstants.EDIT_COPY);

        Action arguments =
            copyAction("Copy Arguments", calls -> ActivityColumns.values(calls, ActivityLog.Call::arguments));
        Action result = copyAction("Copy Result", calls -> ActivityColumns.values(calls, ActivityLog.Call::summary));

        getViewSite().getActionBars().setGlobalActionHandler(ActionFactory.COPY.getId(), copy);

        MenuManager menu = new MenuManager();
        menu.add(copy);
        menu.add(arguments);
        menu.add(result);

        viewer.getTable().setMenu(menu.createContextMenu(viewer.getTable()));
        viewer.addSelectionChangedListener(event -> {
            boolean selected = event.getStructuredSelection().isEmpty() == false;
            copy.setEnabled(selected);
            arguments.setEnabled(selected);
            result.setEnabled(selected);
        });

        copy.setEnabled(false);
        arguments.setEnabled(false);
        result.setEnabled(false);
    }

    private Action copyAction(String text, Function<List<ActivityLog.Call>, String> content) {
        return new Action(text) {

            @Override
            public void run() {
                String copied = copy(content);
                if (copied.isEmpty() == false) {
                    Clipboard clipboard = new Clipboard(getSite().getShell().getDisplay());
                    try {
                        clipboard.setContents(new Object[] { copied }, new Transfer[] { TextTransfer.getInstance() });
                    }
                    finally {
                        clipboard.dispose();
                    }
                }
            }
        };
    }

    /// The text `content` makes of the selected calls, in table order, or nothing without
    /// a selection.
    private String copy(Function<List<ActivityLog.Call>, String> content) {
        TableViewer current = this.viewer;
        if (current == null) {
            return "";
        }

        List<ActivityLog.Call> selected = current.getStructuredSelection() //
                                                 .stream() //
                                                 .filter(ActivityLog.Call.class::isInstance) //
                                                 .map(ActivityLog.Call.class::cast) //
                                                 .toList();

        if (selected.isEmpty()) {
            return "";
        }

        return content.apply(selected);
    }

    /// The text Copy puts on the clipboard for the current selection, for tests.
    String copiedRows() {
        return copy(calls -> ActivityColumns.rows(calls, this.zone));
    }

    /// Selects the first `count` rows, for tests.
    void select(int count) {
        TableViewer current = this.viewer;
        if (current == null) {
            return;
        }

        current.getTable().setSelection(0, count - 1);
    }

    private void refreshLater() {
        TableViewer current = this.viewer;
        if (current == null || current.getTable().isDisposed()) {
            return;
        }

        current.getTable().getDisplay().asyncExec(this::refresh);
    }

    void refresh() {
        TableViewer current = this.viewer;
        if (current == null || current.getTable().isDisposed()) {
            return;
        }

        current.setInput(Activator.activity().calls());

        boolean running = Activator.controller().status() instanceof ServerController.Status.Running;
        this.stop.setEnabled(running);
        this.start.setEnabled(running == false && Activator.settings().load().enabled());

        String state = "Server stopped";
        if (running) {
            state = "Server running";
        }

        setContentDescription("%s. %d calls kept, newest first.".formatted(state, current.getTable().getItemCount()));
    }

    private static void column(TableViewer viewer, //
                               ActivityColumns.Column definition) {
        TableViewerColumn column = new TableViewerColumn(viewer, SWT.NONE);
        column.getColumn().setText(definition.title());
        column.getColumn().setWidth(definition.width());
        column.setLabelProvider(new ColumnLabelProvider() {

            @Override
            public @Nullable String getText(@Nullable Object element) {
                if (element instanceof ActivityLog.Call call) {
                    return definition.text().apply(call);
                }

                return "";
            }
        });
    }
}
