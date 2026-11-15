# Tools

The server offers 26 tools in four tiers.
A disabled tier's tools are not offered at all.

[settings.md](settings.md) describes the tiers.

## Common rules

### Paths

A path is an absolute path as the client sees it.
A workspace path such as `/shop/src/A.java` works as well.
Its first segment names the project.
Results use the client's form of a path where the server knows it.
[settings.md](settings.md) explains how client paths are mapped.

Lines are 1-based.\
A column is the 1-based character index in the line.

### Java symbols

A tool that works on a Java symbol takes one of two addresses:

- `path`, `line` and `name`: the symbol's name as written on that line.
  `column` is only needed when the name occurs twice on the line.
- `symbol`: a qualified name.

Qualified names look like this:

| Symbol            | Example                      |
| ----------------- | ---------------------------- |
| Type              | `com.x.Foo`                  |
| Method            | `com.x.Foo#bar`              |
| Overloaded method | `com.x.Foo#bar(String, int)` |
| Field             | `com.x.Foo#field`            |

An ambiguous address is an error that lists the candidates.
`get_outline` returns the address of every member.

### Fresh state

A tool that reads code state first refreshes its paths from disk and waits for the auto-build, so its result is never stale.
Only code-holding paths are refreshed, like a project's root and every top-level folder that is not derived, `.git`, `.gradle` or another project.

`refresh` refreshes everything else.

`get_outline`, `format_code` and `open_in_editor` read only a file's text.
They refresh only that file and do not wait for the build.

With _Build Automatically_ off, a tool builds the affected projects itself and says so.
It builds only while the build and test tier is on.
Otherwise its result says it may be stale.

### Unsaved files

Every result names the files with unsaved changes in an editor.
An edit tool refuses to touch a file with unsaved changes.

### Results

Every result has a text for the agent and structured content.
Lists are paged, 100 items per page, a partial page carries `nextCursor`.
Pass it back as `cursor` for the next page.

### Long calls

Long calls report progress to the client.
Cancelling in the client stops the Eclipse job.

`timeoutSeconds` sets a limit of at most 1800 seconds.

A search stops after 120 seconds by default and returns what it found.

A build, a Gradle sync and a test run stop after 300 seconds by default.

### Limits

At most 24 tool calls run at once.
Further calls get a busy answer.

## Read

### `get_server_info`

Shows the server version, the enabled tiers and the configured path mappings.
It also shows the number of open projects and whether Eclipse builds automatically.
Call it when a tool is missing or a path does not resolve.

### `list_projects`

Lists the projects with name, path, whether open, and kind.
The kind is `java`, `gradle` or `maven`.

### `refresh`

Makes Eclipse pick up files changed on disk, then waits for the build.

`paths` names files or folders.
Without paths it refreshes every open project completely.

Other tools refresh the folders that hold code themselves.
Call `refresh` for anything else, such as after a git checkout.

### `get_problems`

Lists compile errors, warnings and other problems, errors first.

`path` limits it to a file, folder or project.
Without a path it covers the workspace.

`severity` sets the lowest severity: `error`, `warning` or `info`.
The default is `warning`.

Each problem has a `markerId` for `get_quick_fixes`.

### `get_editor_context`

Shows what you are looking at in Eclipse.
That is the active editor's file, the caret position and the selected text.
It also lists the open editors and the files with unsaved changes.

### `find_types`

Finds Java types by name.

| Pattern             | Finds                                        |
| ------------------- | -------------------------------------------- |
| `Greeter`           | `Greeter`, and types starting with `Greeter` |
| `Greet*`, `G?eeter` | names matching the wildcards                 |
| `NPE`               | `NullPointerException`, by camel case        |
| `com.x.*Service`    | types of that package                        |
| `Map.Entry`         | a member type                                |

`project` limits the search to one project.

`includeLibraries` also searches the JDK and libraries.

### `find_references`

Finds every reference to a Java symbol in the workspace sources.
That includes calls, type uses, and reads and writes of a field or variable.
Each reference has its file, line, containing member and line text.

### `get_definition`

Goes to the declaration of a Java symbol, named where it is used.
It returns the kind, qualified name, location and declaration source.

The source is cut at 100 lines.
A library symbol has source only when it is attached.

### `get_type_hierarchy`

Shows the superclass chain, the interfaces and the subtypes of a type.
For a method or field it uses the declaring type.

`direction` is `supertypes`, `subtypes` or `both`, the default.
Subtypes are searched in the workspace and paged.

### `get_call_hierarchy`

Shows the callers or the callees of a method or constructor, as a tree.

`direction` is `callers`, the default, or `callees`.

`depth` expands up to five levels; the default is one.

Each entry has the lines of the calls.

A member is expanded once, where it is nearest the root.
Elsewhere it is marked `repeated`.

A member without a declaration in source, such as a default constructor, is marked `implicit`.
The tree stops at 500 entries and says so.

### `get_outline`

Lists the types and members of a Java file in source order.
Each has its kind, signature, modifiers, the line of its name and its last line.

Nested, local and anonymous types are indented.
Each member carries a `symbol` to pass to the other Java tools.

### `get_javadoc`

Returns the Javadoc of a type, method, field or package, without comment markers.
It reads `/** */` and `///` comments.

A method without one inherits the comment of the method it overrides.
`{@inheritDoc}` is filled in.

A record component reads the record's `@param`.

A library symbol needs attached source.

### `get_quick_fixes`

Lists the quick fixes Eclipse offers for a problem, by `markerId`.
It changes nothing.

Each fix has an index and a label for `apply_quick_fix`.

### `list_launch_configs`

Lists the run configurations with name, type, project and main class.
It says whether the agent may start each one.
Arguments and environment variables are never shown.

### `list_launches`

Lists the launches Eclipse knows, oldest first.
Each has an id such as `L3`, its configuration, mode and origin.
The origin says whether the agent or you started it.
It also shows whether it ended, each process's exit code, and where a debug launch is suspended.

### `read_console`

Reads the console output of a launch, standard output and error interleaved.

Without `offset` it returns the last lines.

With `offset` it returns the lines from there on.

Pass the returned `nextOffset` to follow a running launch.
`maxLines` defaults to 200 and allows up to 5000.

The last million characters per launch are kept.
One read returns at most 100'000 characters.

## Edit

Edit tools save what they change and return a diff.
They refuse a file with unsaved changes.
_Edit > Undo_ in Eclipse reverts a rename, Organize Imports and a format.

### `rename_symbol`

Renames a Java element with Eclipse's rename refactoring and updates every reference.
It renames a type, method, field, variable, parameter, type parameter or package.
`newName` is the new simple name, or the full name of a package.
Renaming a type also renames its file.
Overriding methods are renamed with the method.
A refactoring error, such as a name clash, refuses the rename.

### `organize_imports`

Runs Organize Imports on a Java file or on every file of a package folder.
It adds missing imports, removes unused ones and sorts them by the project's order.
A name that matches several types is reported and left alone.
Pass the wanted type in `imports`, such as `java.util.List`.

### `format_code`

Formats a Java file with the formatter settings of its project, as _Source > Format_ does.
`startLine` and `endLine` limit it to a range of lines.

### `apply_quick_fix`

Applies a quick fix from `get_quick_fixes`, by `markerId`, `index` and `label`.
The call is refused when the fix at that index has another label now.
Eclipse applies the fix in an editor, which stays open.
The undo of that editor reverts it.
The call is refused while any editor has unsaved changes, because a fix may change any file.

### `open_in_editor`

Opens a file in your Eclipse, in the editor Eclipse picks for it.
`line` and `column` place the cursor.
It changes no file.

## Build and test

These tools run code the agent wrote, on your machine.

### `build`

Builds a project and the projects it depends on, after refreshing them.

Without `path` it builds the workspace.

`clean` throws away the build output first.

It returns the errors and warnings of every project built, errors first.
The first 100 are listed; `get_problems` pages through the rest.

### `sync_gradle`

Runs _Gradle > Refresh Gradle Project_ through Buildship.
Projects, source folders and dependencies then follow the build files.
It synchronizes the whole build the given project belongs to.

Call it after changing `build.gradle` or `settings.gradle`.

### `run_tests`

Runs JUnit 5 or 6 tests and waits for the results.

`symbol` names a test class or method, such as `com.x.FooTest#testBar`.
A method with parameters names them: `com.x.FooTest#check(String)`.

`path` names a test file, package folder, source folder or project instead.

Each test has its outcome, its duration and a trimmed failure trace.
Failures and errors are listed in full, including failures of a class itself.
Beyond 100, passed and skipped tests are only counted.
The run also shows in the JUnit view.

A project with compile errors is refused.

## Launch

### `launch`

Starts a run configuration and returns its launch id at once, such as `L4`.
Only configurations on the launch allowlist may start.

`mode` is `run`, the default, or `debug`.

`restart` first stops the agent's running launches of that configuration.

In debug mode your breakpoints apply.
A launch may stop at one until you resume it.
`list_launches` shows where it stopped.

A project with compile errors is refused.
`read_console` follows the output, `terminate` stops the launch.

### `terminate`

Stops a launch by its id and waits up to 10 seconds for it to end.
The agent may always stop its own launches.
It stops your starts only when _The agent may stop launches I started_ is on.

## Resources

Three read-only MCP resources mirror read tools.

| Resource                       | Mirrors                        |
| ------------------------------ | ------------------------------ |
| `eclipse://editor/active`      | `get_editor_context`           |
| `eclipse://editor/selection`   | `get_editor_context`           |
| `eclipse://problems/{project}` | `get_problems` for one project |
