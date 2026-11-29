package net.netzgut.eclipse.mcp.internal.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import org.eclipse.swt.SWT;
import org.eclipse.swt.SWTError;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

import net.netzgut.eclipse.mcp.internal.approval.Prompt;
import net.netzgut.eclipse.mcp.internal.protocol.Caller;

/// The queue of [DialogPrompt], with a stand-in for the UI thread and the dialog.
@NullMarked
class DialogPromptTest {

    private final Deque<Runnable> uiThread = new ArrayDeque<>();
    private final List<String>    answers  = new ArrayList<>();
    private final List<String>    opened   = new ArrayList<>();
    private int                   depth;
    private int                   deepest;

    @Test
    void shouldShowTheQuestionsOneAfterTheOther() {
        // ARRANGE
        DialogPrompt prompt = new DialogPrompt(() -> true, this.uiThread::add, question -> {
            this.opened.add(question.caller().name());
            return DialogPrompt.Outcome.ALLOW;
        });
        prompt.show(question("claude-code"), responder("claude-code"));
        prompt.show(question("opencode"), responder("opencode"));

        // ACT
        runUiThread();

        // ASSERT
        assertEquals(List.of("claude-code", "opencode"), this.opened);
        assertEquals(List.of("claude-code allow", "opencode allow"), this.answers);
    }

    @Test
    void shouldNotOpenAQuestionOnTopOfAnOpenOne() {
        // ARRANGE
        List<DialogPrompt> self = new ArrayList<>();
        DialogPrompt prompt = new DialogPrompt(() -> true, this.uiThread::add, question -> {
            this.depth++;
            this.deepest = Math.max(this.deepest, this.depth);
            if (question.caller().name().equals("claude-code")) {
                // A question that arrives while this dialog runs its event loop
                self.getFirst().show(question("opencode"), responder("opencode"));
                runUiThread();
            }
            this.depth--;
            return DialogPrompt.Outcome.DENY;
        });
        self.add(prompt);
        prompt.show(question("claude-code"), responder("claude-code"));

        // ACT
        runUiThread();

        // ASSERT
        assertEquals(1, this.deepest);
        assertEquals(List.of("claude-code deny", "opencode deny"), this.answers);
    }

    @Test
    void shouldReportAClosedDialogAsDismissed() {
        // ARRANGE
        DialogPrompt prompt = new DialogPrompt(() -> true, this.uiThread::add, _ -> DialogPrompt.Outcome.DISMISS);
        prompt.show(question("claude-code"), responder("claude-code"));

        // ACT
        runUiThread();

        // ASSERT
        assertEquals(List.of("claude-code dismiss"), this.answers);
    }

    @Test
    void shouldGoOnAskingAfterADialogFailedWithAnError() {
        // ARRANGE
        DialogPrompt prompt = new DialogPrompt(() -> true, this.uiThread::add, question -> {
            if (question.caller().name().equals("claude-code")) {
                throw new SWTError(SWT.ERROR_NO_HANDLES);
            }
            return DialogPrompt.Outcome.ALLOW;
        });
        prompt.show(question("claude-code"), responder("claude-code"));
        runUiThread();

        // ACT
        prompt.show(question("opencode"), responder("opencode"));
        runUiThread();

        // ASSERT
        assertEquals(List.of("claude-code dismiss", "opencode allow"), this.answers);
    }

    @Test
    void shouldShowNothingWithoutAWorkbench() {
        // ARRANGE
        DialogPrompt prompt = new DialogPrompt(() -> false, this.uiThread::add, _ -> DialogPrompt.Outcome.ALLOW);

        // ACT
        boolean shown = prompt.show(question("claude-code"), responder("claude-code"));

        // ASSERT
        assertFalse(shown);
        assertTrue(this.uiThread.isEmpty());
    }

    private void runUiThread() {
        Runnable next;
        while ((next = this.uiThread.pollFirst()) != null) {
            next.run();
        }
    }

    private static Prompt.Question question(String name) {
        return new Prompt.Question(new Caller(name, "1", "127.0.0.1"), "get_problems");
    }

    private Prompt.Responder responder(String name) {
        return new Prompt.Responder() {

            @Override
            public void allow() {
                DialogPromptTest.this.answers.add(name + " allow");
            }

            @Override
            public void deny() {
                DialogPromptTest.this.answers.add(name + " deny");
            }

            @Override
            public void dismiss() {
                DialogPromptTest.this.answers.add(name + " dismiss");
            }
        };
    }
}
