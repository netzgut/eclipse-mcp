package net.netzgut.eclipse.mcp.internal.approval;

import org.jspecify.annotations.NullMarked;

import net.netzgut.eclipse.mcp.internal.protocol.Caller;

/// Asks the user whether a client may use the server.
@NullMarked
public interface Prompt {

    /// What the user is asked.
    ///
    /// @param caller the client and where its first call came from
    /// @param target the tool or resource of that call
    record Question(Caller caller, //
                    String target) {
    }

    /// Receives the user's answer to one question. Each method may be called once; later calls are ignored.
    interface Responder {

        void allow();

        void deny();

        /// The user closed the question without an answer.
        void dismiss();
    }

    /// Shows the question and returns at once. The answer arrives later through the responder, on any thread.
    ///
    /// @return false when no question can be shown, such as without a workbench
    boolean show(Question question, //
                 Responder responder);
}
