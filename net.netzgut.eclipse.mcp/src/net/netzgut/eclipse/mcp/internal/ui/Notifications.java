package net.netzgut.eclipse.mcp.internal.ui;

import java.util.function.Consumer;

import org.eclipse.jface.notifications.NotificationPopup;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Link;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.dialogs.PreferencesUtil;
import org.jspecify.annotations.NullMarked;

/// The plugin's notification popups. Callable from any thread.
@NullMarked
final class Notifications {

    private static final String TITLE = "MCP Server";

    private Notifications() {
        // Static functions only
    }

    /// Shows a message with a link to the preference page.
    static void showProblem(String message) {
        asyncOnDisplay(display -> NotificationPopup.forDisplay(display) //
                                                   .title(TITLE, true) //
                                                   .content(parent -> body(parent,
                                                                           message,
                                                                           "Open preferences",
                                                                           Notifications::openPreferences)) //
                                                   .open());
    }

    /// Offers to enable the server for this workspace.
    static void offerEnable(Runnable enable) {
        String message = "Coding agents such as Claude Code can use this workspace through the MCP server. "
                         + "It is off until you enable it.";
        asyncOnDisplay(display -> NotificationPopup.forDisplay(display) //
                                                   .title(TITLE, true) //
                                                   .content(parent -> body(parent,
                                                                           message,
                                                                           "Enable for this workspace",
                                                                           enable)) //
                                                   .delay(30_000) //
                                                   .open());
    }

    /// Offers to switch on the debug tier, which is off in a workspace that stored its tiers before the tier existed.
    static void offerDebugTier(Runnable enable) {
        String message = "The MCP server has a new permission tier, Debug. "
                         + "It lets the agent set breakpoints, read and control debug launches, and evaluate "
                         + "expressions. It is off in this workspace until you switch it on.";
        asyncOnDisplay(display -> NotificationPopup.forDisplay(display) //
                                                   .title(TITLE, true) //
                                                   .content(parent -> body(parent,
                                                                           message,
                                                                           "Switch on the debug tier",
                                                                           enable)) //
                                                   .delay(30_000) //
                                                   .open());
    }

    /// Opens Preferences > MCP Server.
    static void openPreferences() {
        asyncOnDisplay(display -> PreferencesUtil.createPreferenceDialogOn(display.getActiveShell(),
                                                                           McpPreferencePage.ID,
                                                                           null,
                                                                           null)
                                                 .open());
    }

    private static Composite body(Composite parent, //
                                  String message,
                                  String linkText,
                                  Runnable action) {
        Composite body = new Composite(parent, SWT.NONE);
        body.setLayout(new GridLayout(1, false));

        Label text = new Label(body, SWT.WRAP);
        text.setText(message);

        Link link = new Link(body, SWT.NONE);
        link.setText("<a>" + linkText + "</a>");
        link.addListener(SWT.Selection, _ -> action.run());

        return body;
    }

    private static void asyncOnDisplay(Consumer<Display> action) {
        if (PlatformUI.isWorkbenchRunning() == false) {
            return;
        }

        Display display = PlatformUI.getWorkbench().getDisplay();
        display.asyncExec(() -> action.accept(display));
    }
}
