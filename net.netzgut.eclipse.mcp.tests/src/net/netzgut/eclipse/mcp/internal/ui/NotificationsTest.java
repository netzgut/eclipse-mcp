package net.netzgut.eclipse.mcp.internal.ui;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.jface.notifications.NotificationPopup;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Link;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.PlatformUI;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// The plugin's notification popups in the test workbench.
@NullMarked
class NotificationsTest {

    private static final long CLOSE_WAIT_MILLIS = 5_000L;

    @Test
    void shouldCloseThePopupWhenTheLinkIsClicked() {
        // ARRANGE
        Display display = PlatformUI.getWorkbench().getDisplay();
        AtomicBoolean closed = new AtomicBoolean();

        display.syncExec(() -> {
            NotificationPopup popup = Notifications.popup(display, "Message", "Do it", () -> {
                // Nothing to do; the click alone has to close the popup
            }).build();
            popup.open();
            Shell shell = popup.getShell();
            Link link = link(shell);
            assertNotNull(link);

            // ACT
            link.notifyListeners(SWT.Selection, new Event());

            long end = System.currentTimeMillis() + CLOSE_WAIT_MILLIS;
            while (shell.isDisposed() == false && System.currentTimeMillis() < end) {
                if (display.readAndDispatch() == false) {
                    display.sleep();
                }
            }
            closed.set(shell.isDisposed());
            if (closed.get() == false) {
                popup.close();
            }
        });

        // ASSERT
        assertTrue(closed.get());
    }

    @Test
    void shouldRunTheActionWhenTheLinkIsClicked() {
        // ARRANGE
        Display display = PlatformUI.getWorkbench().getDisplay();
        AtomicBoolean ran = new AtomicBoolean();

        display.syncExec(() -> {
            NotificationPopup popup = Notifications.popup(display, "Message", "Do it", () -> ran.set(true)).build();
            popup.open();
            try {
                Link link = link(popup.getShell());
                assertNotNull(link);

                // ACT
                link.notifyListeners(SWT.Selection, new Event());
            }
            finally {
                popup.close();
            }
        });

        // ASSERT
        assertTrue(ran.get());
    }

    private static @Nullable Link link(Control control) {
        if (control instanceof Link link) {
            return link;
        }

        if (control instanceof Composite composite) {
            for (Control child : composite.getChildren()) {
                Link found = link(child);
                if (found != null) {
                    return found;
                }
            }
        }

        return null;
    }
}
