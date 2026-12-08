# Changelog

## v0.3.0 - 2026-12-08

51 tools, up from 42.

### Read

- `read_error_log` reads the Eclipse error log, newest first.
  It needs the new setting _The agent may read the error log_, which is off by default.
  It filters by severity, plug-in id and time.
  Each result carries a log mark, and a later call with it returns only the newer entries.
  Passwords, tokens, authorization values and the server token are masked.
- `get_problems` takes `baseline: true` and returns an id.
  A later call with `since` lists only the problems added since, and counts the fixed ones.
- `get_project_settings` shows the settings that decide how code is written.
  It covers compliance, `--release`, preview features, the JRE, the encoding, null analysis and annotation processing.
  Each value says whether the project or the workspace sets it.
- `get_source` returns the source of a type or member by qualified name, library types included.
  Without attached source it returns the outline of the class file.
- `find_implementations` lists the subtypes of a type, or the methods that override a method.
  `lambdas: true` adds the lambdas and method references of a functional interface.

### Edit

- `create_type` creates a class, interface, record, enum or annotation in its own file.
  The file follows the project's code templates and formatter.
  A missing package is created.
- `apply_source_action` generates overrides, getters and setters, constructors, `equals` and `hashCode`, and `toString`.
  It does what Eclipse's _Source_ menu does.
  A member that exists already is refused unless `replace` is set.
- `clean_up` runs Eclipse's Clean Up on a file, folder or project.
  It uses the project's profile or a named one, and counts the files each clean-up changed.
  More than 200 files need `acceptLarge`.

### Debugging

- `get_threads` lists the threads of a debug launch without suspending anything.
  `dump: true` adds stacks and monitors, and reports deadlocks.
- `set_breakpoint` sets watchpoints on a field, for modification, access or both.
- `set_breakpoint` sets class load breakpoints with `classLoad`.
- `set_variable` sets a local, a field or an array element in a stopped frame.
  The value is a Java expression, and Java's assignment rules apply.
- `resume` takes `drop_to_frame` and runs a frame's method again from its start.

### Changed

- `get_outline` also reads class files.
- `get_definition` and `get_javadoc` point to `get_source`.

### Fixed

- `extract_code` no longer finds a name inside a longer name, such as `count` inside `discount`.
- `extract_code` finds code whether or not it has spaces next to punctuation.
- When Eclipse refuses a `move_symbol` into a new package, the package is removed again.
- A notification closes when you click its link, such as _Enable for this workspace_.

## v0.2.0 - 2026-11-29

42 tools, up from 26.
Every new tool is in a tier that is off by default or needs a setting you switch on.

### Debugging

A new **debug** tier with nine tools.
It is off by default.

- `set_breakpoint`, `remove_breakpoint` and `list_breakpoints` handle line, method entry and exception breakpoints.
  The agent's breakpoints are kept apart from yours, and they stop only the launches the agent may debug.
- Logpoints evaluate an expression at each hit and let the thread run on.
  `read_logpoints` returns the values with thread and time.
- `get_stack`, `get_variables` and `suspend` show where a launch stopped or hangs.
  `get_variables` expands objects and collections by path, and calls `toString()` on request.
- `resume` resumes or steps a thread and waits for the next stop.
- `evaluate` runs a Java expression in a stopped frame.
- `run_tests` can debug a test run, and the new build tool `get_test_results` reads its results later.
- `launch` can attach to a JVM on `localhost` or `127.0.0.1` through a _Remote Java Application_ configuration.
- Agent launches report what hot code replace did, without Eclipse's dialog for a failed replace.
- _The agent may debug launches I started_ lets the agent debug your own launches. It is off by default.
- Switching the tier off or stopping the server removes the agent's breakpoints.
  The agent's stopped launches end, and threads it holds in your launches resume.

### Refactoring

- `move_symbol` moves a type to another package, or a static member to another class.
- `inline_symbol` inlines a method, a local variable or a constant at every use.
- `change_signature` changes the parameters, return type or visibility of a method or constructor.
  Every caller and overriding method follows.
- `extract_code` extracts code into a new method, local variable or constant.
- Every refactoring tool, `rename_symbol` included, takes `preview: true` and then only returns the diff.
- After a refactoring, the result lists the compile errors in the changed files.
  `errorsChecked: false` says when the build could not be waited for.
- A refactoring that has started runs to its end, even when the call times out.

### Build and read

- `sync_maven` runs _Maven > Update Project_ through m2e, on a project and every Maven module inside its folder.
  It reports the Maven errors left, such as a dependency that cannot be resolved.
  It is offered only when m2e is installed.
- `get_classpath` lists the build path of a Java project as Eclipse compiles it.
  Containers such as the Gradle, Maven or plug-in dependencies are listed as their jars.

### Client approval

- _Ask before a new client uses the server_ opens a dialog in Eclipse on a client's first tool call or resource read.
  Allow or Deny holds for that client name and address until Eclipse closes.
  It is off by default.
- The MCP Activity view lists approved and denied clients with their address.
  Revoke and Lift make a client ask again.
- At most 3 questions are open and 8 calls wait at once, so a client cannot flood Eclipse with dialogs.

### Changed

- `rename_symbol` refuses a rename that Eclipse warns about, unless the call sets `acceptWarnings`.
  0.1.0 applied it.
- A launch group may start a member in debug mode only with the debug tier on.

## v0.1.0 - 2026-11-15

The first release.
An MCP server inside Eclipse, speaking MCP `2026-07-28` over Streamable HTTP.

### Tools

26 tools in four tiers, each switched on or off per workspace.

- **Read:** `get_server_info`, `list_projects`, `refresh`, `get_problems`, `get_editor_context`, `find_types`,
  `find_references`, `get_definition`, `get_type_hierarchy`, `get_call_hierarchy`, `get_outline`, `get_javadoc`,
  `get_quick_fixes`, `list_launch_configs`, `list_launches` and `read_console`.
- **Edit:** `rename_symbol`, `organize_imports`, `format_code`, `apply_quick_fix` and `open_in_editor`.
- **Build and test:** `build`, `sync_gradle` through Buildship, and `run_tests` for JUnit 5 and 6.
- **Launch:** `launch` and `terminate`.

The active editor, the selection and the problems of a project are also MCP resources.

### Behaviour

- A tool that reads code state refreshes from disk and waits for the build first.
- Every result names the files with unsaved changes in an editor.
- An edit tool refuses a file with unsaved changes. It saves what it changes and returns a diff.
- `launch` and `run_tests` refuse a project with compile errors.
- Long calls report progress, and cancelling in the client stops the Eclipse job.

### Security

- The server is off until you enable it, per workspace.
- It binds to `127.0.0.1` by default, and every request needs a bearer token.
- `Host` and `Origin` are checked against DNS rebinding.
- At most 24 tool calls run at once.
- `launch` starts only configurations on the launch allowlist.
- The agent stops your launches only when you allow it.
- Launch configurations are listed without arguments or environment variables.

### In Eclipse

- The status bar shows whether the server runs, its port and the most recent client.
- The MCP Activity view lists the last 500 tool calls, and stops and starts the server.
- _Preferences > MCP Server_ holds every setting of the workspace.
- Paths of a client in a devcontainer are mapped to the workspace.
