package net.netzgut.eclipse.mcp.internal.ui;

import java.util.Set;
import java.util.function.UnaryOperator;

import org.eclipse.ui.IStartup;
import org.jspecify.annotations.NullMarked;
import org.osgi.service.prefs.BackingStoreException;

import net.netzgut.eclipse.mcp.internal.Activator;
import net.netzgut.eclipse.mcp.internal.ServerController;
import net.netzgut.eclipse.mcp.internal.settings.Settings;
import net.netzgut.eclipse.mcp.internal.settings.SettingsStore;
import net.netzgut.eclipse.mcp.internal.settings.Tier;

/// Runs once after the workbench is up: starts the server if enabled, or offers to enable it once per workspace. It
/// offers a tier added since the tiers were stored, once: at startup in an enabled workspace, or when the user accepts
/// the offer to enable the server.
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

            offerNewTiers(store);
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

    /// Offers the debug tier once, when the stored tier list predates it.
    private static void offerNewTiers(SettingsStore store) {
        Set<Tier> added = store.newTiers();
        if (added.contains(Tier.DEBUG) == false) {
            return;
        }

        Notifications.offerDebugTier(() -> enableTiers(Set.of(Tier.DEBUG)));
        try {
            store.markTiersKnown();
        }
        catch (BackingStoreException e) {
            Activator.logError("Cannot store that the new tiers were offered", e);
        }
    }

    /// Switches tiers on in the stored settings and applies them.
    static void enableTiers(Set<Tier> tiers) {
        saveAndApply(settings -> settings.withTiers(tiers));
    }

    /// Enables the server with the stored settings and reports a failure. Offers the debug tier when the stored tier
    /// list predates it: saving marks every tier as known, so no later start would.
    static void enable() {
        boolean debugTierIsNew = Activator.settings().newTiers().contains(Tier.DEBUG);
        saveAndApply(settings -> settings.withEnabled(true));
        if (debugTierIsNew) {
            Notifications.offerDebugTier(() -> enableTiers(Set.of(Tier.DEBUG)));
        }
    }

    /// Changes the stored settings, saves them and applies them to the server. Reports a failed start.
    private static void saveAndApply(UnaryOperator<Settings> change) {
        SettingsStore store = Activator.settings();
        Settings changed = change.apply(store.load());
        try {
            store.save(changed);
        }
        catch (BackingStoreException e) {
            Activator.logError("Cannot store the MCP server settings", e);
        }

        ServerController.Status status = Activator.controller().apply(changed);
        if (status instanceof ServerController.Status.Failed(var message)) {
            Notifications.showProblem(message);
        }
    }
}
