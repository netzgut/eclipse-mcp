package net.netzgut.eclipse.mcp.internal.ui;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.preference.PreferencePage;
import org.eclipse.swt.SWT;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.osgi.service.prefs.BackingStoreException;

import net.netzgut.eclipse.mcp.internal.Activator;
import net.netzgut.eclipse.mcp.internal.ServerController.Status;
import net.netzgut.eclipse.mcp.internal.settings.Handout;
import net.netzgut.eclipse.mcp.internal.settings.PathMapping;
import net.netzgut.eclipse.mcp.internal.settings.Settings;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.settings.TokenSource;

/// Preferences > MCP Server: the server settings of the current workspace, its token and its status.
///
/// OK stores the settings and applies them at once, which restarts a running server.
@NullMarked
public class McpPreferencePage extends PreferencePage implements IWorkbenchPreferencePage {

    public static final String ID = "net.netzgut.eclipse.mcp.preferences";

    private static final int    LIST_LINES = 3;
    private static final String NO_TOKEN   = "Created when the server is enabled";

    private final Map<Tier, Button> tierButtons    = new EnumMap<>(Tier.class);
    private final Consumer<Status>  statusListener = this::showStatusLater;

    private @Nullable Button enabled;
    private @Nullable Text   label;
    private @Nullable Text   bindAddress;
    private @Nullable Text   port;
    private @Nullable Label  status;
    private @Nullable Text   token;
    private @Nullable Button copyButton;
    private @Nullable Button regenerateButton;
    private @Nullable Label  handoutPath;
    private @Nullable Text   launchAllowlist;
    private @Nullable Button agentMayStopUserLaunches;
    private @Nullable Button agentMayDebugUserLaunches;
    private @Nullable Button agentMayReadErrorLog;
    private @Nullable Button askBeforeNewClients;
    private @Nullable Text   allowedOrigins;
    private @Nullable Text   pathMappings;

    @Override
    public void init(@Nullable IWorkbench workbench) {
        setDescription("Serves this workspace to MCP clients such as Claude Code. Settings apply to this workspace.");
    }

    @Override
    protected Control createContents(@Nullable Composite parent) {
        if (parent == null) {
            throw new IllegalStateException("JFace passes a parent");
        }

        Composite page = new Composite(parent, SWT.NONE);
        page.setLayout(new GridLayout(1, false));

        createServerGroup(page);
        createAccessGroup(page);
        createPermissionsGroup(page);
        createAdvancedGroup(page);

        Settings settings = Activator.settings().load();
        fill(settings);
        showToken(settings.enabled());
        watchForProblems();
        showStatus(Activator.controller().status());

        Activator.controller().addListener(this.statusListener);

        return page;
    }

    @Override
    public void dispose() {
        Activator.controller().removeListener(this.statusListener);
        super.dispose();
    }

    @Override
    protected void performDefaults() {
        fill(Activator.settings().defaults());
        super.performDefaults();
    }

    @Override
    public boolean performOk() {
        Settings settings = read();
        if (validate() == false) {
            return false;
        }

        try {
            Activator.settings().save(settings);
        }
        catch (BackingStoreException e) {
            Activator.logError("Cannot store the MCP server settings", e);
            setErrorMessage("The settings cannot be stored: " + e.getMessage());
            return false;
        }

        Status result = Activator.controller().apply(settings);
        if (result instanceof Status.Failed(var message)) {
            Notifications.showProblem(message);
        }

        showToken(settings.enabled());

        return true;
    }

    /// Checks the entries on every change. A problem shows as the page's error and disables OK and Apply.
    private void watchForProblems() {
        for (Text text : List.of(require(this.label),
                                 require(this.bindAddress),
                                 require(this.port),
                                 require(this.allowedOrigins),
                                 require(this.pathMappings))) {
            text.addModifyListener(_ -> validate());
        }

        validate();
    }

    /// Whether the entries are valid. Shows the problems otherwise.
    boolean validate() {
        List<String> problems = new ArrayList<>(read().problems());
        List<String> unreadable =
            lines(require(this.pathMappings)).stream().filter(line -> PathMapping.parse(line) == null).toList();

        problems.addAll(Settings.mappingProblems(unreadable));

        setErrorMessage(problems.isEmpty() ? null : String.join(". ", problems));
        setValid(problems.isEmpty());

        return problems.isEmpty();
    }

    /// The path mappings field, for tests.
    Text pathMappingsField() {
        return require(this.pathMappings);
    }

    /// The checkbox for asking before a new client uses the server, for tests.
    Button askBeforeNewClientsField() {
        return require(this.askBeforeNewClients);
    }

    /// The checkbox that lets the agent read the error log, for tests.
    Button agentMayReadErrorLogField() {
        return require(this.agentMayReadErrorLog);
    }

    /// The settings as entered, for tests.
    Settings entered() {
        return read();
    }

    /// Whether the token field, Copy and Regenerate can be used, for tests.
    boolean tokenControlsEnabled() {
        return require(this.copyButton).isEnabled()
               || require(this.regenerateButton).isEnabled()
               || require(this.token).isEnabled();
    }

    private void createServerGroup(Composite page) {
        Group group = group(page, "Server", 2);

        Button enabledButton = new Button(group, SWT.CHECK);
        enabledButton.setText("Enable the MCP server for this workspace");
        enabledButton.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        this.enabled = enabledButton;

        this.label = textField(group, "Label (names the handout file):");
        this.bindAddress = textField(group, "Bind address:");

        Text bindText = require(this.bindAddress);
        bindText.setToolTipText("127.0.0.1 serves this machine only. 0.0.0.0 listens on every interface and accepts "
                                + "every address of this machine as Host, as the interfaces were at start.");
        this.port = textField(group, "Port:");

        new Label(group, SWT.NONE).setText("Status:");
        Label statusLabel = new Label(group, SWT.WRAP);
        statusLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        this.status = statusLabel;
    }

    private void createAccessGroup(Composite page) {
        Group group = group(page, "Access", 4);

        new Label(group, SWT.NONE).setText("Token:");
        Text tokenText = new Text(group, SWT.BORDER | SWT.READ_ONLY);
        tokenText.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        this.token = tokenText;

        Button copy = new Button(group, SWT.PUSH);
        copy.setText("Copy");
        copy.addListener(SWT.Selection, _ -> copyToken());
        this.copyButton = copy;

        Button regenerate = new Button(group, SWT.PUSH);
        regenerate.setText("Regenerate...");
        regenerate.addListener(SWT.Selection, _ -> regenerateToken());
        this.regenerateButton = regenerate;

        new Label(group, SWT.NONE).setText("Handout file:");
        Label handout = new Label(group, SWT.WRAP);
        handout.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
        this.handoutPath = handout;
    }

    private void createPermissionsGroup(Composite page) {
        Group group = group(page, "Permissions", 1);

        createTierButton(group, Tier.READ, "Read: problems, code navigation, editor context, console output");
        createTierButton(group, Tier.EDIT, "Edit: refactorings, formatting, quick fixes, opening editors");
        createTierButton(group, Tier.BUILD, "Build and test: builds, Gradle and tests. Runs any code the agent wrote");
        createTierButton(group, Tier.LAUNCH, "Launch: starts and stops the configurations below");
        createTierButton(group, Tier.DEBUG, "Debug: breakpoints, stack, variables, stepping. Evaluation runs code");

        new Label(group, SWT.NONE).setText("Launch configurations the agent may start (glob patterns, one per line):");
        this.launchAllowlist = multiLineText(group);

        Button mayStop = new Button(group, SWT.CHECK);
        mayStop.setText("The agent may stop launches I started");
        this.agentMayStopUserLaunches = mayStop;

        Button mayDebug = new Button(group, SWT.CHECK);
        mayDebug.setText("The agent may debug launches I started");
        this.agentMayDebugUserLaunches = mayDebug;

        Button mayReadLog = new Button(group, SWT.CHECK);
        mayReadLog.setText("The agent may read the error log");
        this.agentMayReadErrorLog = mayReadLog;

        Button ask = new Button(group, SWT.CHECK);
        ask.setText("Ask before a new client uses the server, until Eclipse closes");
        this.askBeforeNewClients = ask;
    }

    private void createAdvancedGroup(Composite page) {
        Group group = group(page, "Advanced", 1);

        new Label(group, SWT.NONE).setText("Allowed Origin headers, one per line (browser-based clients only):");
        this.allowedOrigins = multiLineText(group);

        new Label(group, SWT.NONE).setText("Path mappings, one 'client prefix=host prefix' per line:");
        this.pathMappings = multiLineText(group);
    }

    private void createTierButton(Group group, Tier tier, String text) {
        Button button = new Button(group, SWT.CHECK);
        button.setText(text);
        this.tierButtons.put(tier, button);
    }

    private void fill(Settings settings) {
        require(this.enabled).setSelection(settings.enabled());
        require(this.label).setText(settings.label());
        require(this.bindAddress).setText(settings.bindAddress());
        require(this.port).setText(Integer.toString(settings.port()));

        this.tierButtons.forEach((tier, button) -> button.setSelection(settings.tiers().contains(tier)));

        require(this.launchAllowlist).setText(String.join("\n", settings.launchAllowlist()));
        require(this.agentMayStopUserLaunches).setSelection(settings.agentMayStopUserLaunches());
        require(this.agentMayDebugUserLaunches).setSelection(settings.agentMayDebugUserLaunches());
        require(this.askBeforeNewClients).setSelection(settings.askBeforeNewClients());
        require(this.agentMayReadErrorLog).setSelection(settings.agentMayReadErrorLog());
        require(this.allowedOrigins).setText(String.join("\n", settings.allowedOrigins()));

        String mappings = settings.pathMappings() //
                                  .stream() //
                                  .map(PathMapping::format) //
                                  .collect(Collectors.joining("\n"));

        require(this.pathMappings).setText(mappings);

        showHandoutPath(settings.label());
    }

    /// The settings as entered. An unparsable port becomes 0, which [Settings#problems] reports.
    private Settings read() {
        Set<Tier> tiers = EnumSet.noneOf(Tier.class);
        this.tierButtons.forEach((tier, button) -> {
            if (button.getSelection()) {
                tiers.add(tier);
            }
        });

        int portNumber = 0;
        try {
            portNumber = Integer.parseInt(require(this.port).getText().trim());
        }
        catch (NumberFormatException _) {
            // Reported by Settings.problems()
        }

        List<PathMapping> mappings = lines(require(this.pathMappings)).stream() //
                                                                      .map(PathMapping::parse) //
                                                                      .filter(Objects::nonNull) //
                                                                      .toList();

        return new Settings(require(this.enabled).getSelection(),
                            require(this.label).getText().trim(),
                            require(this.bindAddress).getText().trim(),
                            portNumber,
                            tiers,
                            lines(require(this.launchAllowlist)),
                            lines(require(this.allowedOrigins)),
                            mappings,
                            require(this.agentMayStopUserLaunches).getSelection(),
                            require(this.agentMayDebugUserLaunches).getSelection(),
                            require(this.askBeforeNewClients).getSelection(),
                            require(this.agentMayReadErrorLog).getSelection());
    }

    private static List<String> lines(Text text) {
        return text.getText() //
                   .lines() //
                   .map(String::trim) //
                   .filter(line -> line.isEmpty() == false) //
                   .toList();
    }

    /// Shows the token only for an enabled workspace, so opening the page never touches secure storage otherwise. The
    /// token controls are disabled while the stored settings have the workspace off: Regenerate would otherwise create a
    /// token for a workspace that never opens a port.
    private void showToken(boolean serverEnabled) {
        Text tokenText = require(this.token);
        tokenText.setEnabled(serverEnabled);

        require(this.copyButton).setEnabled(serverEnabled);
        require(this.regenerateButton).setEnabled(serverEnabled);

        if (serverEnabled == false) {
            tokenText.setText(NO_TOKEN);
            return;
        }

        try {
            tokenText.setText(Activator.controller().token());
        }
        catch (TokenSource.TokenException e) {
            tokenText.setText("");
            setErrorMessage(e.getMessage());
        }
    }

    private void copyToken() {
        String value = require(this.token).getText();
        if (value.isEmpty() || value.equals(NO_TOKEN)) {
            return;
        }

        Clipboard clipboard = new Clipboard(getShell().getDisplay());
        try {
            clipboard.setContents(new Object[] { value }, //
                                  new Transfer[] { TextTransfer.getInstance() });
        }
        finally {
            clipboard.dispose();
        }
    }

    private void regenerateToken() {
        Settings stored = Activator.settings().load();
        if (stored.enabled() == false) {
            return;
        }

        String question = "The current token stops working at once. Every client needs the new one.";
        if (read().equals(stored) == false) {
            question += " Your other changes on this page are not saved yet; Apply or OK saves them.";
        }

        boolean confirmed = MessageDialog.openConfirm(getShell(), "Regenerate Token", question + " Continue?");
        if (confirmed == false) {
            return;
        }

        try {
            Activator.controller().regenerateToken(stored);
            showToken(true);
        }
        catch (TokenSource.TokenException e) {
            setErrorMessage(e.getMessage());
        }
    }

    private void showHandoutPath(String labelText) {
        Path home = Path.of(System.getProperty("user.home"));
        String fileName = Handout.fileName(labelText);
        String text = "(no valid label)";

        if (fileName.isEmpty() == false) {
            text = Handout.path(home, labelText).toString();
        }

        require(this.handoutPath).setText(text);
    }

    private void showStatusLater(Status newStatus) {
        Label statusLabel = this.status;
        if (statusLabel == null || statusLabel.isDisposed()) {
            return;
        }

        statusLabel.getDisplay().asyncExec(() -> {
            if (statusLabel.isDisposed() == false) {
                showStatus(newStatus);
            }
        });
    }

    private void showStatus(Status current) {
        String text = switch (current) {
            case Status.Stopped _ -> "Stopped";
            case Status.Running running -> "Running at " + running.url();
            case Status.Failed(var message) -> "Failed: " + message;
        };

        Label statusLabel = require(this.status);
        statusLabel.setText(text);
        statusLabel.getParent().layout();
    }

    private static Group group(Composite page, String title, int columns) {
        Group group = new Group(page, SWT.NONE);
        group.setText(title);
        group.setLayout(new GridLayout(columns, false));
        group.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        return group;
    }

    private static Text textField(Composite parent, String labelText) {
        new Label(parent, SWT.NONE).setText(labelText);
        Text text = new Text(parent, SWT.BORDER);
        text.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        return text;
    }

    private static Text multiLineText(Composite parent) {
        Text text = new Text(parent, SWT.BORDER | SWT.MULTI | SWT.V_SCROLL);
        GridData layout = new GridData(SWT.FILL, SWT.TOP, true, false);
        layout.heightHint = text.getLineHeight() * LIST_LINES;
        text.setLayoutData(layout);
        return text;
    }

    /// The control, which exists once [#createContents] has run.
    private static <T> T require(@Nullable T control) {
        return Objects.requireNonNull(control, "The page has no controls yet");
    }
}
