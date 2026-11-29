package net.netzgut.eclipse.mcp.internal.ui;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.approval.Prompt;
import net.netzgut.eclipse.mcp.internal.protocol.Caller;

/// Asks whether a client may use the MCP server until Eclipse closes.
///
/// It has no default button, and the focus starts on the message, so neither Enter nor Space answers it. Escape and the
/// window button close it without an answer.
@NullMarked
final class ApprovalDialog extends Dialog {

    static final String TITLE = "MCP Client Approval";

    static final int ALLOW = IDialogConstants.CLIENT_ID + 1;
    static final int DENY  = IDialogConstants.CLIENT_ID + 2;

    /// The most characters of a client's name, version or first call the dialog shows.
    static final int MAX_LENGTH = 64;

    private final Prompt.Question question;
    private @Nullable Text        message;

    ApprovalDialog(@Nullable Shell parent, //
                   Prompt.Question question) {
        super(parent);
        this.question = question;
    }

    /// The message of the dialog.
    static String message(Prompt.Question question) {
        Caller caller = question.caller();
        StringBuilder text = new StringBuilder();
        if (Caller.UNNAMED.equals(caller.name()) && caller.version() == null) {
            text.append("A client that gave no name wants to use the MCP server of this workspace.");
        }
        else {
            text.append("The client \"%s\"".formatted(clean(caller.name())));
            String version = caller.version();
            if (version != null) {
                text.append(' ').append(clean(version));
            }
            text.append(" wants to use the MCP server of this workspace.");
        }

        text.append("\n\nFrom: ").append(caller.remoteAddress() == null ? "unknown address" : caller.remoteAddress());
        text.append("\nFirst call: ").append(clean(question.target()));
        text.append("\n\nAllow lets it call tools until Eclipse closes. Deny refuses it until Eclipse closes.");
        text.append(" The MCP Activity view can revoke either.");
        return text.toString();
    }

    /// A text the client chose, on one line and at most [#MAX_LENGTH] characters, so it cannot fake lines of the dialog
    /// or push them out of view. Line breaks, control and format characters, such as a right-to-left override,
    /// become spaces.
    static String clean(String text) {
        StringBuilder clean = new StringBuilder();
        text.codePoints().forEach(codePoint -> {
            int type = Character.getType(codePoint);
            boolean hidden = type == Character.CONTROL
                             || type == Character.FORMAT
                             || type == Character.LINE_SEPARATOR
                             || type == Character.PARAGRAPH_SEPARATOR;
            clean.appendCodePoint(hidden ? ' ' : codePoint);
        });

        String stripped = clean.toString().strip();
        if (stripped.codePointCount(0, stripped.length()) <= MAX_LENGTH) {
            return stripped;
        }

        return stripped.substring(0, stripped.offsetByCodePoints(0, MAX_LENGTH)) + "...";
    }

    @Override
    protected void configureShell(@Nullable Shell shell) {
        super.configureShell(shell);
        if (shell != null) {
            shell.setText(TITLE);
        }
    }

    @Override
    protected Control createDialogArea(@Nullable Composite parent) {
        Composite area = (Composite) super.createDialogArea(parent);
        Text text = new Text(area, SWT.READ_ONLY | SWT.MULTI | SWT.WRAP);
        text.setText(message(this.question));
        GridData layout = new GridData(SWT.FILL, SWT.FILL, true, true);
        layout.widthHint = convertHorizontalDLUsToPixels(IDialogConstants.MINIMUM_MESSAGE_AREA_WIDTH);
        text.setLayoutData(layout);
        this.message = text;
        return area;
    }

    @Override
    protected void createButtonsForButtonBar(@Nullable Composite parent) {
        createButton(parent, ALLOW, "Allow", false);
        createButton(parent, DENY, "Deny", false);
    }

    @Override
    public void create() {
        super.create();
        Text text = this.message;
        if (text != null) {
            text.setFocus();
        }
    }

    @Override
    protected void buttonPressed(int buttonId) {
        setReturnCode(buttonId);
        close();
    }

    /// A button of the dialog, for tests.
    @Nullable
    Button button(int id) {
        return getButton(id);
    }

    /// The message control, for tests.
    @Nullable
    Text messageControl() {
        return this.message;
    }
}
