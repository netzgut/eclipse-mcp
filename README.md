<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/netzgut-logo-dark.png">
  <img alt="netzgut" src="docs/images/netzgut-logo-light.png" height="48">
</picture>

# MCP Server for Eclipse

An [MCP](https://modelcontextprotocol.io/) server inside Eclipse, for coding agents such as Claude Code.

The agent sees what Eclipse sees: compile errors, the Java model, launches and tests.
It can refactor, build, run tests and launch, within limits you set per workspace.

It speaks MCP `2026-07-28` over Streamable HTTP.

## Requirements

- Eclipse 2026-09 (4.41) or later, running on Java 25, with the Java development tools (JDT)
- Linux and macOS only
- Buildship for the `sync_gradle` tool, m2e for the `sync_maven` tool
- An MCP client that speaks `2026-07-28`

## Installation

1. _Help > Install New Software..._
2. _Add..._ the update site `https://netzgut.github.io/eclipse-mcp/`
3. Select _MCP Server for Eclipse_ and finish the wizard.
   Releases are PGP-signed: on the first install, Eclipse asks whether to trust the signing key.
   Its fingerprint is `2965 0907 B006 5376 4FDE  2A24 43F3 9FDF 926D C24B`.

## Setup

The server is off by default in every workspace until you enable it.

1. After the install, a notification offers to enable it for the current workspace.
   Or tick _Enable the MCP server for this workspace_ in _Preferences > MCP Server_.
2. Enabling creates a token and writes `~/.eclipse-mcp/<workspace label>.json` with the URL and the token.
   The file is readable by you only.
   It exists while the server runs and survives an Eclipse shutdown.
   A failed start and _Stop Server_ in the MCP Activity view delete it.
   When the port is taken at start, the token is replaced, because a client may have sent it to whatever holds the port.
   Run the playbook or `claude mcp add` again after that.
3. Connect your client.
   For Claude Code:

   ```sh
   F=~/.eclipse-mcp/<workspace label>.json
   claude mcp add --transport http eclipse "$(jq -r .url "$F")" \
     --header "Authorization: Bearer $(jq -r .token "$F")"
   ```

The default address is `http://127.0.0.1:5189/mcp`.
The port, the bind address and the workspace label are preferences.
Each workspace needs its own port when several Eclipse instances run at once.

### Working with Devcontainers

If the client is in a container:

- Set the bind address to an address the container can reach.
- The client sends `Host: host.docker.internal`, which is allowed by default.
- Paths inside the container usually differ from the host's.
  The server infers the mapping from the path: `/workspace/shop/src/A.java` matches the project whose folder is
  named `shop`.
  Where that is ambiguous or wrong, set a path mapping in the preferences, such as `/workspace=/Users/me/ws`.
- Files in a linked folder, one that links to a location outside its project, cannot be addressed in version 1.

### Calling it by hand

Every POST must accept both JSON and an event stream, as MCP requires, or a 406 is returned.
A `tools/call` always answers as an event stream, so closing the connection cancels the call.

```sh
curl -N http://127.0.0.1:5189/mcp \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -H 'Accept: application/json, text/event-stream' \
  -H 'MCP-Protocol-Version: 2026-07-28' -H 'Mcp-Method: tools/list' \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{"_meta":{
       "io.modelcontextprotocol/protocolVersion":"2026-07-28",
       "io.modelcontextprotocol/clientCapabilities":{}}}}'
```

## Security

- Off by default until enabled, per workspace.
  A workspace that was never enabled never opens a port.
- Bound to `127.0.0.1` by default.
- Every request needs the bearer token.
  The token lives in Eclipse's secure storage and in the handout file.
  _Regenerate..._ in the preferences replaces it.
- `Host` and `Origin` are checked against DNS rebinding.
  Browser origins are refused unless you allow them.
  An allowed origin, such as the MCP Inspector's, gets CORS answers.
- At most 24 tool calls run at once.
  Further calls get a busy answer.
- The tools come in five tiers, each switched on or off per workspace: read, edit, build and test, launch, and debug.
  A disabled tier's tools are not offered at all.
- Build and test runs any code the agent wrote, on your machine: a test, an annotation processor, a builder.
  Switch it off if that is not acceptable.
- `launch` only starts configurations on the launch allowlist, a list of name patterns such as `App *`.
  Every configuration in a launch group must be on it too.
  The allowlist keeps the agent from starting the wrong configuration. It does not limit what code runs:
  the agent can edit the code an allowed configuration starts.
- The agent may stop the launches it started.
  It may stop yours only when _The agent may stop launches I started_ is on.
- The agent may debug the launches it started.
  It may debug yours only when _The agent may debug launches I started_ is on.
- Debug values and evaluation results are returned as they are, like console output.
  A variable can hold a secret the console never prints.
- `evaluate`, `toString: true` and logpoints run code in a launch the agent may debug. Their side effects are real.
- The agent's breakpoints stop only the launches it may debug.
  Your breakpoints stop an agent launch only when the agent asks for them.
- A _Remote Java Application_ configuration may attach to `localhost` or `127.0.0.1` only.
- Launch configurations are listed with name, type, project and main class only.
  Arguments and environment variables are never shown.
  Console output is returned as it is.
- _Ask before a new client uses the server_ makes a client's first tool call or resource read wait for your OK in a dialog.
  The OK holds for that client name and address until Eclipse closes. It is off by default.
  The name is self-declared, so this guards against an agent working while you are away, not against a malicious one.

## Tools

Paths are absolute paths as the client sees them.
Workspace paths such as `/project/src/A.java` work as well.
A Java symbol is named by `path`, `line` and `name`, or by a qualified name such as `com.x.Foo#bar(String)`.

The active editor, the selection and the problems of a project are also MCP resources.

See also: [Tools documentation](docs/tools.md)

### Read (21 tools)

| Tier   | Tool                   | What it does                                                             |
| ------ | ---------------------- | ------------------------------------------------------------------------ |
| read   | `get_server_info`      | version, enabled tiers, path mapping, open projects                      |
| read   | `list_projects`        | projects with path and kind (Java, Gradle, Maven)                        |
| read   | `get_classpath`        | the build path of a Java project, with containers resolved into jars     |
| read   | `get_project_settings` | Java level, JDK, encoding, null analysis and stricter compiler checks    |
| read   | `refresh`              | refreshes paths from disk and waits for the build                        |
| read   | `get_problems`         | errors and warnings of a file, folder, project or the workspace          |
| read   | `get_editor_context`   | active editor, caret, selection, open editors, unsaved files             |
| read   | `find_types`           | types by name pattern or camel case                                      |
| read   | `find_references`      | references to a symbol in the workspace                                  |
| read   | `find_implementations` | subtypes of a type, overrides of a method, lambdas on request            |
| read   | `get_definition`       | the declaration of a symbol and its source                               |
| read   | `get_type_hierarchy`   | superclasses, interfaces and subtypes                                    |
| read   | `get_call_hierarchy`   | callers or callees, to a depth of five                                   |
| read   | `get_outline`          | the types and members of a file                                          |
| read   | `get_javadoc`          | the Javadoc of a symbol                                                  |
| read   | `get_source`           | the source of any type or member by name, library types included         |
| read   | `get_quick_fixes`      | the quick fixes for a problem                                            |
| read   | `list_launch_configs`  | run configurations, and whether the agent may start them                 |
| read   | `list_launches`        | launches with id, origin and exit code                                   |
| read   | `read_console`         | the console output of a launch                                           |
| read   | `read_error_log`       | entries of the error log, with secrets masked; off by default            |

### Edit (12 tools)

| Tier   | Tool                  | What it does                                                             |
| ------ | --------------------- | ------------------------------------------------------------------------ |
| edit   | `rename_symbol`       | the rename refactoring, with every reference, preview and errors after   |
| edit   | `move_symbol`         | moves a type to a package, or a static member to another class           |
| edit   | `inline_symbol`       | inlines a method, local variable or constant at every use                |
| edit   | `change_signature`    | changes parameters, return type or visibility, with every caller         |
| edit   | `extract_code`        | extracts code into a method, local variable or constant                  |
| edit   | `create_type`         | a new class, interface, record, enum or annotation in its own file       |
| edit   | `apply_source_action` | generates overrides, accessors, constructors, equals, hashCode, toString |
| edit   | `clean_up`            | runs the project's Clean Up profile, or a named one, on files            |
| edit   | `organize_imports`    | Organize Imports on a file or package                                    |
| edit   | `format_code`         | formats a file or a range of lines                                       |
| edit   | `apply_quick_fix`     | applies a quick fix                                                      |
| edit   | `open_in_editor`      | opens a file at a line in your Eclipse                                   |

A refactoring that Eclipse warns about is refused unless the call sets `acceptWarnings`.
`rename_symbol` applied such a rename before.

### Build (5 tools)

| Tier   | Tool                  | What it does                                                             |
| ------ | --------------------- | ------------------------------------------------------------------------ |
| build  | `build`               | builds a project or the workspace and returns the problems               |
| build  | `sync_gradle`         | Gradle > Refresh Gradle Project, through Buildship                       |
| build  | `sync_maven`          | Maven > Update Project, through m2e, and the Maven errors left           |
| build  | `run_tests`           | runs JUnit 5 or 6 tests and returns each result, also in debug mode      |
| build  | `get_test_results`    | the results of a test run, such as one that stopped in debug mode        |

### Launch (2 tools)

| Tier   | Tool                  | What it does                                                             |
| ------ | --------------------- | ------------------------------------------------------------------------ |
| launch | `launch`              | starts an allowed configuration; `restart` stops the agent's earlier run |
| launch | `terminate`           | stops a launch, or disconnects from an attached JVM                      |

### Debug (11 tools)

| Tier   | Tool                  | What it does                                                             |
| ------ | --------------------- | ------------------------------------------------------------------------ |
| debug  | `set_breakpoint`      | a line, method, exception, field or class load breakpoint, or a logpoint |
| debug  | `remove_breakpoint`   | removes the agent's breakpoints                                          |
| debug  | `list_breakpoints`    | every breakpoint, the agent's and yours                                  |
| debug  | `read_logpoints`      | the values logpoints logged, without stopping the launch                 |
| debug  | `get_stack`           | where a launch stopped, with the top frame's variables                   |
| debug  | `get_variables`       | the variables of a frame, expanded by path, `toString()` on request      |
| debug  | `resume`              | resumes, steps or drops to a frame, and waits for the next stop          |
| debug  | `suspend`             | suspends a launch to see where it hangs                                  |
| debug  | `get_threads`         | the threads of a launch; a dump adds stacks, monitors and deadlocks      |
| debug  | `evaluate`            | evaluates a Java expression in a stopped frame                           |
| debug  | `set_variable`        | sets a local, field or array element in a stopped frame                  |

### How they behave

- A tool that reads code state first refreshes from disk and waits for the build, so it never sees stale state.
  With _Build Automatically_ off, it builds the affected projects itself and says so.
- Every result names the files with unsaved changes in an editor.
- An edit tool refuses to touch a file with unsaved changes.
  It saves what it changes and returns a diff.
  _Edit > Undo_ reverts a rename, Organize Imports or a format.
- `launch` and `run_tests` refuse a project with compile errors, instead of Eclipse asking you in a dialog.
- Long calls report progress.
  Cancelling in the client stops the Eclipse job.
  `timeoutSeconds` sets a limit, at most 30 minutes.

### When the agent debugs

A stop in an agent launch behaves like any stop, as Eclipse is configured.
Eclipse may switch to the Debug perspective, activate its window and open the stop in an editor.
Two preferences keep Eclipse quiet:

- _Open the associated perspective when an application suspends_: set it to _Never_, in _Preferences > Run/Debug > Perspectives_.
- _Activate the workbench when a breakpoint is hit_: turn it off, in _Preferences > Run/Debug_.

Both apply to your own debugging as well.

Hot code replace works in agent launches as Eclipse does it.
A failed replace opens no dialog there; the agent's next debug result reports it instead.

## In Eclipse

- The status bar shows whether the server runs, its port and the most recent client.
  A click opens the _MCP Activity_ view.
- _Window > Show View > Other... > MCP > MCP Activity_ lists the last 500 tool calls with client, arguments,
  duration and result. It can stop and start the server.
  The context menu copies the selected rows, or only their arguments or results.
- _Preferences > MCP Server_ holds every setting of the workspace.

## Documentation

- [Tools](docs/tools.md): every tool, its arguments and how it behaves
- [Settings](docs/settings.md): every preference and what it changes
- [In Eclipse](docs/eclipse-ui.md): the status bar, the MCP Activity view and notifications
- [Changelog](CHANGELOG.md): what each release added and changed

## Building

You need Java 25 and Maven 3.9 or later.

```sh
mvn clean verify  # or: just build
```

This runs the tests in a headless workbench and produces the update site in
`net.netzgut.eclipse.mcp.repository/target/repository`.
Add that folder as a local update site to try a build.

For development, open the projects in an Eclipse with PDE and set `target-platform/mcp.target` as the active
target platform.

### Measuring performance

`scripts/benchmark.sh` times the calls that grow with the workspace, against a running Eclipse.
Run it on the machine where Eclipse runs. It reads the URL and token from the handout file.
Name a type, a method, a package folder and a file of your workspace as targets:

```sh
just benchmark --label myworkspace --type com.example.OrderService \
  --method 'com.example.OrderService#place(Order)' \
  --package /shop/src/main/java/com/example --file /shop/src/main/java/com/example/OrderService.java
```

Each call runs twice, letting the first run pay for cold caches.
Read calls change nothing.
`--edits` adds Organize Imports on the package and a rename of the method and back, so commit your work first!

## Releasing

Releases are built, PGP-signed and published.
You need [just](https://just.systems/), GnuPG with the release signing key, and a clean `main` that is pushed to
`origin`.
Add the release to `CHANGELOG.md` with its date and commit it first.

```sh
just release 0.1.0
```

This checks that `pom.xml` is at `0.1.0-SNAPSHOT` and `v0.1.0` doesn't exist yet.
It then builds and tests with `mvn -Prelease`, which signs the update site with the key set in the `justfile`.
The site is committed to the `gh-pages` branch, and `main` is tagged `v0.1.0`.
Both are pushed only after confirmation.
Afterwards, create the release on GitHub for the tag, with its section of `CHANGELOG.md` as the notes.
Then run `just set-version 0.2.0-SNAPSHOT` and commit.

## AI Disclosure

This project was built mostly with the help of Claude.
I don't have much experience with developing Eclipse plugins, and the documentation is... let's say "not that good".
That's why AI can bridge the gap to get the project up and running and help with implementing the details.
It's a tool, and should be used as such, not as a replacement for the full process.

## License

[Apache License, Version 2.0](LICENSE)
