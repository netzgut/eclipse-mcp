package net.netzgut.eclipse.mcp.internal.settings;

import java.util.Set;

import org.eclipse.core.runtime.preferences.IEclipsePreferences;
import org.jspecify.annotations.NullMarked;
import org.osgi.service.prefs.BackingStoreException;

/// Reads and writes [Settings] in the preferences of one workspace.
@NullMarked
public final class SettingsStore {

    private static final String KEY_OFFER_SHOWN = "offerShown";

    private final IEclipsePreferences node;
    private final String              workspaceName;

    /// @param node the plugin's instance-scope preference node, which Eclipse keeps per workspace
    /// @param workspaceName the default label
    public SettingsStore(IEclipsePreferences node, //
                         String workspaceName) {
        this.node = node;
        this.workspaceName = workspaceName;
    }

    public Settings load() {
        return Settings.read(key -> this.node.get(key, null), this.workspaceName);
    }

    public void save(Settings settings) throws BackingStoreException {
        settings.toPreferences().forEach(this.node::put);
        this.node.flush();
    }

    /// The settings of a workspace nobody configured.
    public Settings defaults() {
        return Settings.defaults(this.workspaceName);
    }

    /// Whether the offer to enable the server was shown in this workspace.
    public boolean offerShown() {
        return this.node.getBoolean(KEY_OFFER_SHOWN, false);
    }

    public void markOfferShown() throws BackingStoreException {
        this.node.putBoolean(KEY_OFFER_SHOWN, true);
        this.node.flush();
    }

    /// Runs `action` whenever the stored value of [Settings#agentMayDebugUserLaunches] changes.
    public void onUserLaunchDebuggingChanged(Runnable action) {
        this.node.addPreferenceChangeListener(event -> {
            if (Settings.KEY_AGENT_MAY_DEBUG_USER_LAUNCHES.equals(event.getKey())) {
                action.run();
            }
        });
    }

    /// Runs `action` whenever the stored tier list changes.
    public void onTiersChanged(Runnable action) {
        this.node.addPreferenceChangeListener(event -> {
            if (Settings.KEY_TIERS.equals(event.getKey())) {
                action.run();
            }
        });
    }

    /// The tiers added since this workspace stored its tier list. They are off until the user switches them on.
    public Set<Tier> newTiers() {
        return Settings.newTiers(key -> this.node.get(key, null));
    }

    /// Records that the user was told about every tier of this version. [#newTiers] is empty afterwards, and no tier is
    /// switched on by it.
    public void markTiersKnown() throws BackingStoreException {
        this.node.put(Settings.KEY_KNOWN_TIERS, Settings.allTierNames());
        this.node.flush();
    }
}
