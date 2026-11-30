# Settings

Every setting is on _Preferences > MCP Server_.
Settings apply to the current workspace only.
Eclipse stores them in the workspace's preferences.
The token is the exception: it lives in Eclipse's secure storage.

## Server

### Enable the MCP server for this workspace

Starts the server in this workspace.
It is off by default until you tick it.
A workspace that was never enabled never opens a port.

After the install, a notification offers to enable it.

### Label

Names the handout file, `~/.eclipse-mcp/<label>.json`.

The default is the name of the workspace folder.
The file name keeps letters, digits, `.`, `_` and `-`.
Every other character becomes `_`.
A label needs at least one letter or digit.

### Bind address

The IP address the server listens on.
The default is `127.0.0.1`, which serves this machine only.
Host names are not accepted besides `localhost`, `127.0.0.1`, `::1` and `host.docker.internal`.

`0.0.0.0` listens on every network interface.
The server then accepts every address of this machine in the `Host` header.
It reads those addresses once, at start.

### Port

The default is 5189.
Each workspace needs its own port when several Eclipse instances run at once.

When the port is taken, the server won't start.
The access token is then replaced, because a client may have sent it to whatever holds the port.

### Status

Shows whether the server runs, and its URL.
After a failed start it shows the reason.

## Access

### Token

Every request must send it as `Authorization: Bearer <token>`.

Enabling the server creates a token and stores it in the handout file.

_Copy_ puts it on the clipboard.

_Regenerate..._ replaces it after a confirmation, invalidating the previous one immediately.
Calls in flight go on.

### Handout file

Shows the path of the handout file.

The file holds the URL and the token, for scripts such as a provisioning playbook.

```json
{
    "label": "shop",
    "workspace": "/Users/me/ws",
    "url": "http://127.0.0.1:5189/mcp",
    "port": 5189,
    "token": "..."
}
```

Only you can read it: the folder has mode 0700, the file 0600.
It exists while the server runs, but survives an Eclipse shutdown, because the token stays valid.

A failed start, disabling and _Stop Server_ delete it.

## Permissions

### Tiers

Each tool belongs to one tier.
All five tiers are on by default.
A disabled tier's tools are not offered to the client at all.

| Tier           | Allows                                                    |
| -------------- | --------------------------------------------------------- |
| Read           | problems, code navigation, editor context, console output |
| Edit           | refactorings, formatting, quick fixes, opening editors    |
| Build and test | builds, Gradle, Maven and tests                           |
| Launch         | starting and stopping the configurations on the allowlist |
| Debug          | breakpoints, stacks, variables, stepping, evaluation      |

Build and test runs any code the agent wrote, on your machine.
That includes a test, an annotation processor and a builder.
Switch the tier off if that is not acceptable.

With the tier off, read tools do not build either.

With _Build Automatically_ off, their results may then be stale, but they say so.

A workspace that stored its tiers before the debug tier existed has it off.
A notification offers to switch it on, once.

With the debug tier off, `launch` and `run_tests` refuse debug mode.
With the launch tier off, the agent can still debug a test run.

[tools.md](tools.md) lists the tools of each tier.

### Launch configurations the agent may start

Glob patterns of launch configuration names, one per line.
`*` matches any run of characters, `?` exactly one character.

A pattern covers the whole name and is case-sensitive.
The default `*` allows every configuration.

Every configuration in a launch group must match as well.
The allowlist decides which configuration starts.

It does not limit what code runs: the agent can edit that code.

### The agent may stop launches I started

The agent is always allowed stop the launches it started.
With this on, it may also stop yours.
It's off by default.

### The agent may debug launches I started

The agent may always debug the launches it started.
With this on, it may also debug yours: stop them at its breakpoints, read their variables and step through them.
It's off by default.

Turning it off removes the agent breakpoints from your running launches at once.
Turning it on installs them.

Variables and evaluation results are returned as they are, like console output.
They can hold secrets the console never prints, such as a password in a field.

The agent can also run code in a launch it may debug: an expression, or an object's `toString()`.
A side effect of that code is real.

### The agent may read the error log

With this on, the agent may read the Eclipse error log with `read_error_log`.
It's off by default.

The log holds messages of every plug-in, and some of them name a host, a user or a path.
The tool masks passwords, tokens and similar values it recognises.
A secret in another shape stays visible.

### Ask before a new client uses the server, until Eclipse closes

With this on, a client's first tool call or resource read after an Eclipse start opens a dialog.
_Allow_ lets that client call tools until Eclipse closes.
_Deny_ refuses it until Eclipse closes, without asking again.
It's off by default.

- A client is the name it gives, such as `claude-code`, together with the address it calls from.
  The same name from another address asks again.
  A client that gives no name counts as `unnamed`, apart from one that calls itself `unnamed`.
- The name is not verified.
  A process that holds the token can claim another client's name.
  So this guards against an agent working while you are away, not against a malicious one.
- Listing the tools needs no approval.
  A client therefore connects normally before you answer.
- A tool call waits up to 45 seconds for your answer, and reports that it waits.
  Then it is refused with a hint to retry, and the dialog stays open.
  Claude Code ends a request after 60 seconds by default, so the refusal reaches it first.
- At most 3 questions are open at once.
  A further client is refused at once, until you answer one of them.
- At most 4 calls of one client, and 8 of all clients, wait for an answer.
  Further calls are refused at once with the same hint to retry.
- The dialog shows a client's name, version and first call on one line each, at most 64 characters long.
- The dialog has no default button, so a stray Enter does not answer it.
  Escape closes it without an answer.
  The calls waiting for it are refused with the hint to retry, and the next call opens it again.
- The MCP Activity view lists the approved and denied clients.
  _Revoke_ or _Lift_ there makes a client ask again.
- _Stop Server_ and _Regenerate..._ forget every client.

## Advanced

### Allowed Origin headers

Only browser-based clients need this, such as the MCP Inspector.

A request _without_ an `Origin` header is always accepted.\
A request _with_ an origin not on the list is refused.

One origin per line, as `scheme://host` or `scheme://host:port`.
An origin carries no path.
An allowed origin also gets CORS answers.

### Path mappings

Needed when the client sees other paths than Eclipse, such as a client in a container.
One mapping per line, as `client prefix=host prefix`.
Both sides are absolute paths, such as `/workspace=/Users/me/ws`.

Most setups need no mapping.
The server resolves a client path in this order:

1. A configured mapping whose client prefix matches.
   The longest prefix wins.
2. A workspace path such as `/shop/src/A.java`, whose first segment names a project.
3. Inference: a project whose folder name occurs in the path, where the file exists.

Inference picks the outermost occurrence in the path.
A tie between different files is an error that names both.
Results then use the client's paths again.

Files in a linked folder cannot be addressed.
