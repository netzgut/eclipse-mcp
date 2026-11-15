package net.netzgut.eclipse.mcp.internal.ui;

import org.eclipse.ui.IStartup;
import org.jspecify.annotations.NullMarked;
import org.osgi.service.prefs.BackingStoreException;

import net.netzgut.eclipse.mcp.internal.Activator;
import net.netzgut.eclipse.mcp.internal.ServerController;
import net.netzgut.eclipse.mcp.internal.settings.Settings;
import net.netzgut.eclipse.mcp.internal.settings.SettingsStore;

/// Runs once after the workbench is up: starts the server if enabled, or offers to enable it once
/// per workspace.
@NullMarked
public class StartupHook implements IStartup {

    @Override
    public void earlyStartup() {
        SettingsStore store = Activator.settings();
        Settings settings = store.load();

        if (settings.enabled()) {
            ServerController.Status status = Activator.controller().apply(settings);
            if (status instanceof ServerController.Status.Failed failed) {
                Notifications.showProblem(failed.message());
            }
            return;
        }

        if (store.offerShown()) {
            return;
        }

        Notifications.offerEnable(StartupHook::enable);
        try {
            store.markOfferShown();
        }
        catch (BackingStoreException e) {
            Activator.logError("Cannot store that the MCP server offer was shown", e);
        }
    }

    /// Enables the server with the stored settings and reports a failure.
    static void enable() {
        SettingsStore store = Activator.settings();
        Settings enabled = store.load().withEnabled(true);
        try {
            store.save(enabled);
        }
        catch (BackingStoreException e) {
            Activator.logError("Cannot store the MCP server settings", e);
        }

        ServerController.Status status = Activator.controller().apply(enabled);
        if (status instanceof ServerController.Status.Failed(var message)) {
            Notifications.showProblem(message);
        }
    }
}
