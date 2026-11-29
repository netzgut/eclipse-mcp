# In Eclipse

The plugin adds a status bar item, a view, notifications and a preference page.

[settings.md](settings.md) describes the preference page.

## Status bar

The status bar shows whether the server runs, and on which port.
It also names the most recent client, such as `claude-code 2.1.316`.

A client drops out after ten minutes without a call.

Clicking on the status bar item opens the MCP Activity view.

## MCP Activity view

Open it with _Window > Show View > Other... > MCP > MCP Activity_, or by clicking on the status bar item.

It lists the last 500 tool calls, newest first.
Each row shows time, client, tool, arguments, duration, outcome and result.
The result column holds the first line of the result or the error.
Arguments longer than 500 characters are cut.
The list lives in memory and is gone after a restart.

The toolbar has three buttons:

- _Start Server_ starts the server, if it is enabled in the preferences.
- _Stop Server_ stops it until Eclipse restarts or the preferences are applied.
  It deletes the handout file.
  The workspace stays enabled.
- _Clear_ empties the list.

The view menu opens the preferences.

The context menu copies the selected rows.\
_Copy Arguments_ and _Copy Result_ copy only that column.\
_Edit > Copy_ works as well.

Below the calls, a second table lists the clients you approved or denied, with the time.
It is hidden while the list is empty.
Its context menu has _Revoke_ for an approved client and _Lift_ for a denied one.
Either makes the client's next call ask again.

## Approval dialog

With _Ask before a new client uses the server_ on, a client's first tool call or resource read opens the _MCP Client Approval_ dialog.
It names the client, its version, the address the call came from and the tool.

- _Allow_ lets the client call tools until Eclipse closes.
- _Deny_ refuses it until Eclipse closes.
- Escape or the window button close it without an answer.

It has no default button, so Enter does nothing.
With several new clients, the dialogs come one after the other.

## Notifications

A notification appears in these cases:

- After the install, once per workspace, it offers to enable the server.
- When the server fails to start, it names the reason and links to the preferences.
- In a workspace that stored its tiers before the debug tier existed, it offers to switch the debug tier on, once.

## Editors

Edit tools save the files they change.

_Edit > Undo_ reverts a rename, Organize Imports and a format.

A quick fix is applied in an editor, which stays open.
The undo of that editor reverts it.

`open_in_editor` opens a file at a line, to show you a place in the code.\
`launch` and `run_tests` show their runs in the Console and JUnit views, as usual.
