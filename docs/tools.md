# Tools

The server offers 51 tools in five tiers.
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

### `get_classpath`

Shows the build path of a Java project as Eclipse compiles it.
`path` names the project or any file in it.

- Each entry has a kind: `source`, `library`, `project`, `jre` or `unresolved`.
- A container, such as the Gradle or Maven dependencies, is listed as its jars.
  Each jar names the container it comes from.
- The JRE is one entry with its name and install folder, not its modules.
- A library shows its source attachment, unless that is the library itself.
- `test` marks test code only, and `missing` an entry that is not on disk.
- `clientPath: false` marks a path on the Eclipse host, such as a jar in a Gradle cache.
- A page holds 50 entries.
- `filter` keeps the entries whose name matches a glob, such as `*jackson*`.

The result also names the default output folder and the compiler's Java level.
A Gradle or Maven project shows the state of its last `sync_gradle` or `sync_maven`.

### `get_project_settings`

Shows the settings of a Java project that decide how code must be written.
`path` names the project or any file in it.

- **Compiler:** compliance, source and target level, `--release`, and preview features.
- **JRE:** the container entry, and the JDK it resolves to with its Java version and install folder.
- **Encoding:** the project's default, and the number of files and folders with their own.
- **Null analysis:** on or off, and the annotation types it uses, secondary ones included.
- **Annotation processing:** on or off, and the folders for generated sources and generated test sources.
- **Raised to error:** the compiler problems set to `error` whose JDT default is milder, such as `unusedImport`.

Each value has an `origin`.
`project` means the project's own settings set it.
`workspace` means the workspace preferences or the default.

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

`baseline: true` stores the problems of the call and returns a `baseline` id.
`since` takes such an id and lists only the problems added after it.
`fixed` counts the baseline's problems that are gone.

- `since` takes the path and severity from the baseline.
  A different `path` or `severity` is refused.
- A problem is the same when its file, problem id, message and line text match.
  A problem on a line that an edit moved therefore stays old.
- `baseline` and `since` together compare first, then store a new baseline.
- The newest 32 baselines are kept, until Eclipse restarts.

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

### `find_implementations`

Lists what implements a Java type or method in the workspace.

- For a type, it lists the subtypes at every level.
  `implementation` says what each one is: `class`, `abstract class`, `interface`, `anonymous class`, `local class`, and so on.
- For a method, it lists the methods that override it, each in its type.
  Type arguments are substituted, so `save(String)` in a `Repository<String>` overrides `save(T)`.
  An overload with other parameter types is not listed.
- `lambdas: true` adds the lambdas and method references that implement a functional interface.
  They are left out by default, because the method references need a search over every method reference in the workspace.
  Constructor references such as `Foo::new` are not found.

A class that inherits the method from a superclass outside the hierarchy is listed as a subtype, but not as an override.

### `get_definition`

Goes to the declaration of a Java symbol, named where it is used.
It returns the kind, qualified name, location and declaration source.

The source is cut at 100 lines.
A library symbol has source only when it is attached.
For a whole type, or a symbol you know only by name, use `get_source`.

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
For the code itself, use `get_source`.

### `get_source`

Returns the source of a type or member by qualified name, anywhere on the classpath.
`symbol` takes the form `java.util.List#add(Object)`, as the other Java tools return it.

- A top-level type returns its whole file, from the package line on.
- A nested type returns its own source, Javadoc included.
- A method or field returns its own source with its Javadoc, in one piece.
- A type comes in pages of 400 lines, with `cursor` for the next page.
- Each line of the text starts with its line number in the file.
  The structured `source` has no numbers, and `startLine` and `endLine` place it in the file.
- A library type names its source attachment.
- A library without attached source returns the outline of the class file, with a note.
  The outline has no line numbers.

For a symbol named where it is used, use `get_definition`.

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
In a launch the agent may debug, a suspended thread is listed with its stop id, such as `S7`, while the debug tier is on.

### `read_console`

Reads the console output of a launch, standard output and error interleaved.

Without `offset` it returns the last lines.

With `offset` it returns the lines from there on.

Pass the returned `nextOffset` to follow a running launch.
`maxLines` defaults to 200 and allows up to 5000.

The last million characters per launch are kept.
One read returns at most 100'000 characters.

### `read_error_log`

Reads entries of the Eclipse error log, newest first.
It refuses while _The agent may read the error log_ is off, and names that setting.

- `severity` is the lowest severity: `error`, `warning` or `info`.
  The default is `warning`.
- `plugin` keeps only the entries of one plug-in id.
- `since` keeps only entries after an ISO-8601 time.
  A time without a zone is local time, as in the log.
- `mark` keeps only entries written after an earlier call.
- `limit` defaults to 20 and allows up to 100.
  `limit: 0` returns only the mark.
- `stackFrames` is the number of frames kept per throwable.
  It defaults to 20 and allows up to 200.
  A cut trace ends with `... N more frames`.

Each entry has its time, severity, plug-in id, code, message, stack trace and child entries.
The filters apply to the top entry. Its children stay with it.

Every result has a `mark` for the end of the log.
Get one with `limit: 0` before a step, and pass it after the step to see only what the step logged.
A mark that no longer fits the file is reported, and the result starts at the beginning of the file.
That happens when Eclipse rotated or emptied the log.

The tool reads at most the last 4 MB of the log.
`!SESSION` blocks are skipped, because they hold the command line and the system properties.

Secrets are replaced by `[masked]`, and `masked` counts them:

- the password in a URL such as `https://user:password@host`;
- the value of a key that contains `password`, `passwd`, `pwd`, `secret`, `token`, `apikey`, `api_key`, `api-key` or `credential`;
- the value after `Authorization:`, `Bearer` or `Basic`;
- the server's own token.

The masking knows these patterns only.
A secret in another shape stays visible.

## Edit

Edit tools save what they change and return a diff.
They refuse a file with unsaved changes.
_Edit > Undo_ in Eclipse reverts a refactoring, Organize Imports and a format.

### Refactorings

These rules hold for every refactoring tool.

- `preview: true` returns the diff and changes nothing.
  A file the refactoring would move or rename is listed in `moves`.
- An error, such as a name clash, refuses the refactoring.
- A warning refuses it too, and the refusal lists the warnings.
  The same call with `acceptWarnings: true` applies it, and lists the warnings in `warnings`.
  Eclipse warns, for example, when a file the refactoring touches already has compile errors.
- After the change, the result lists the compile errors in the changed files under `errors`.
  The projects that depend on the changed ones are built too.
  When the build could not run, `errorsChecked` is `false` and a note says why.
  That happens while another build holds the workspace, when the time runs out during the build, and with _Build Automatically_ off and the build and test tier off.
- A refactoring that has started runs to its end, even when the time runs out.
  If it fails part way, the refusal lists the files it changed already.
- _Edit > Undo_ in Eclipse reverts the change.

### `rename_symbol`

Renames a Java element with Eclipse's rename refactoring and updates every reference.
It renames a type, method, field, variable, parameter, type parameter or package.
`newName` is the new simple name, or the full name of a package.
Renaming a type also renames its file.
Overriding methods are renamed with the method.

A rename Eclipse warns about is refused unless `acceptWarnings` is set.

### `move_symbol`

Moves a Java element with Eclipse's move refactoring and updates every reference.

- A top-level type moves to `package`, with its file.
  - `sourceFolder` names a source folder in another folder or project; by default the type stays in its own.
  - A missing package is created as a step of its own, so _Edit > Undo_ takes two steps.
    A preview of such a move is refused, because the package does not exist yet.
    When Eclipse refuses the move, the created package is removed again.
  - A file that holds more than one type is refused: the move would take them all.
  - A destination that already holds a file of the same name is refused.
- A static method, field or constant moves to `targetType`, given by its full name.
  `keepDelegate: true` leaves a deprecated delegate at the old place.
- Anything else, such as an instance method or a nested type, is refused.

### `inline_symbol`

Inlines a method, a local variable or a constant at every use, and removes its declaration.

- A constant is a `static final` field, or a field of an interface.
- `keepDeclaration: true` keeps a method or constant, such as one also used outside the workspace.
  A local variable is always removed.
- A recursive method cannot be inlined.

### `change_signature`

Changes the parameters, return type or visibility of a method or constructor.
Every caller and overriding method follows.

- `parameters` is the full new parameter list, in the new order.
  - `{"from": "price"}` keeps a parameter.
  - `{"from": "price", "name": "unitPrice", "type": "long"}` renames it or changes its type.
  - `{"name": "locale", "type": "java.util.Locale", "default": "java.util.Locale.ROOT"}` adds a parameter.
    Every caller passes `default`.
    A full type name is imported in the declaration.
  - An old parameter that is not listed is removed.
- `returnType` changes the return type.
  Callers are not adapted.
  A return type that a caller cannot take, such as `long` assigned to an `int`, is refused by Eclipse.
- `visibility` is `public`, `protected`, `package` or `private`.
- `keepDelegate: true` keeps the old signature as a deprecated method that calls the new one.
- A call that changes nothing is refused.
- A method that overrides another is refused by Eclipse.
  Change the method it overrides instead.

Renaming the method is `rename_symbol`'s job.

### `extract_code`

Extracts code into a new method, local variable or constant.

- `path`, `startLine` and `endLine` name the lines that hold the code.
- `text` is the exact code, such as `price * count`.
  - It must occur exactly once in those lines.
  - Any run of whitespace matches any other, so code over several lines can be given on one.
  - Whitespace next to punctuation is optional, so `foo(a,b)` matches `foo(a, b)`.
    Two operators keep the spacing of the text, so `+ +` does not match `++`.
  - A name in the text never matches part of a longer name: `count` does not match inside `discount`.
  - A text that is missing, or there twice, is refused with the lines as they are now.
- `kind` is `method`, `variable` or `constant`, and `name` is the new name.
- Only the named code is replaced.
  `replaceAll: true` also replaces the same expression in its scope, or the duplicate statements for a method.
- `visibility` sets the visibility of a new method or constant, `private` by default.
  A constant in an interface is always public.
- Code Eclipse cannot extract, such as half a statement, is refused with Eclipse's message.

### `create_type`

Creates a new Java type in its own file, as Eclipse's New Type wizard writes it.

- `name` is the qualified name, such as `com.x.Foo`. A missing package is created.
- `kind` is `class`, `interface`, `record`, `enum` or `annotation`.
- `path` names the project, or a source folder or anything inside one.
  A project with more than one source folder needs the folder; the refusal lists them.
- `superclass`, for a class, and `interfaces` take qualified names, type arguments allowed.
  They are imported, unless the simple name would clash.
- `modifiers` defaults to `public`.
  Modifiers that exclude each other or do not fit the kind are refused, such as `abstract final`, or `final` on an interface.
- An existing type of that name, or an existing file, is refused.
- A package named like an existing type, such as `com.x.Outer` in `com.x.Outer.Inner`, is refused.
  `create_type` creates top-level types only.
- The file uses the project's formatter.
  It gets the file and type comment templates only when the project has _Automatically add comments_ on, as in Eclipse.
- `preview: true` shows the file without creating it.

Edit > Undo in Eclipse deletes the file again, and each package folder it created.

### `apply_source_action`

Generates members in a Java type, as Eclipse's Source menu does.
`symbol` names the type, `action` picks the generator.

| `action` | Generates | Arguments |
| -------- | --------- | --------- |
| `override` | Implementations or overrides of inherited methods | `methods`, such as `run` or `compareTo(Object)`; every abstract method without it |
| `accessors` | Getters and setters | `fields`, `getters` and `setters`, both true by default |
| `constructor` | A constructor from fields, or one per super constructor | `fields`, `superConstructors` such as `()` or `(String, int)`, or both |
| `equalsHashCode` | `equals` and `hashCode` | `fields` |
| `toString` | `toString` | `fields` |

- `fields` defaults to every field that is neither static nor transient, for `equalsHashCode` and `toString`.
  `accessors` generates in the order the type declares the fields; the other actions use the order of `fields`.
- `methods` may name a method by the erasure of its declaration.
  `compareTo(Object)` names `compareTo(Foo)` of `Comparable<Foo>`.
  A name that matches nothing is refused, and the refusal lists the methods of that name, or else all, that can be overridden.
- A constructor from fields calls the super constructor without arguments, unless `superConstructors` names one.
- `after` names a member to insert after, such as `name` or `greet(String)`.
  For a field declared together with others, as `a` in `int a, b;`, it inserts after the whole declaration.
  The default is the end of the type.
- A member that exists already is refused, unless `replace: true`.
  The diff then shows the old member as removed.
- A record is refused for `accessors`, `constructor` and `equalsHashCode`, an interface for everything but `override`.
- The code follows the project's code templates, comment setting and formatter.
  `equals`, `hashCode` and `toString` follow the style last chosen in Eclipse's Generate dialogs, or the dialogs' defaults.
- An argument that does not apply to the action is refused.
- `preview: true` shows the diff without changing anything.

Edit > Undo in Eclipse reverts it.

### `clean_up`

Runs Eclipse's Source > Clean Up on `path`, a Java file, a folder or a project.

- The Clean Up profile is the one each project uses, from its own settings or the workspace's.
  `profile` names another profile of the workspace, such as `Eclipse [built-in]`, or one a project keeps in its own settings.
  An unknown name is refused, and the refusal lists the known ones.
- The result names the profile and each clean-up that changed something, with its number of files.
- More than 200 files is refused, with the count, unless `acceptLarge: true`.
  `preview: true` on more than 200 files returns the count only, without running the clean-ups.
- `preview: true` shows the diff without changing anything.
- A warning from Eclipse refuses the clean-up unless `acceptWarnings: true`.

Edit > Undo in Eclipse reverts it.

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

### `sync_maven`

Runs _Maven > Update Project_ through m2e.
Dependencies, source folders and compiler settings then follow the pom.
It updates the given project and every Maven project inside its folder, such as the modules of a parent.

- `forceUpdate` checks the remote repositories for newer snapshots and releases.
- The result lists the Maven errors left afterwards, such as a dependency that cannot be resolved.
  The first 10 are listed; `get_problems` shows the rest.

Call it after changing a `pom.xml`.
It is listed only when m2e is installed.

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

`debug: true` runs the tests in debug mode and needs the debug tier.
The call then also returns at the first stop, with the stop and the launch id.
`resume` continues the run, and `get_test_results` reads its results later.
In debug mode `timeoutSeconds` ends the call, not the run.
`breakpoints` and `userBreakpoints` work as for `launch`.

### `get_test_results`

Returns the results of a test run that `run_tests` started, by launch id, in the form `run_tests` returns.
Use it after a debug run stopped or ran out of time.
`waitSeconds` waits for the run to end.
A run that has not ended returns the tests that finished so far, and says so.

## Launch

### `launch`

Starts a run configuration and returns its launch id at once, such as `L4`.
Only configurations on the launch allowlist may start.

`mode` is `run`, the default, or `debug`.

`restart` first stops the agent's running launches of that configuration.

`mode: debug` needs the debug tier.
In debug mode every agent breakpoint applies, or only those named in `breakpoints`, such as `["B1"]`.
Your breakpoints apply only with `userBreakpoints: true`.
Eclipse's _Suspend execution on uncaught exceptions_ applies as your preferences say.
`get_stack` shows where the launch stopped.

A _Remote Java Application_ configuration attaches to a running JVM.
It may attach to `localhost` or `127.0.0.1` only, through a socket.
Every other host is refused.
This covers a JVM started by a Gradle task, or a container port published on this machine.

A project with compile errors is refused.
`read_console` follows the output, `terminate` stops the launch.

### `terminate`

Stops a launch by its id and waits up to 10 seconds for it to end.
The agent may always stop its own launches.
It stops your starts only when _The agent may stop launches I started_ is on.

A launch that attached to a JVM is disconnected instead.
The JVM resumes and keeps running, and the result says `disconnected: true`.

## Debug

The debug tools work on launches the agent may debug.
These are the launches it started, and yours while _The agent may debug launches I started_ is on.
Every debug tool refuses any other launch and names the setting.

A **stop** is one suspension of one thread, with an id such as `S7`.
It ends when its thread resumes, steps or terminates.
A call naming an ended stop is refused, and says which stop followed it, if any.
A **frame** is named by its stop and its index, 0 being the top.

An **agent breakpoint** is one the agent set, with an id such as `B1`.
It stops only launches the agent may debug.
It is not saved, and it shows in the Breakpoints view.
Every other breakpoint is yours.
Yours stop an agent launch only when it was started with `userBreakpoints: true`.

A **logpoint** is an agent breakpoint that does not stop.
At each hit it evaluates an expression and records the value, which `read_logpoints` returns.

When the server stops, the agent breakpoints are removed.
Stopped agent launches are terminated, and attached ones disconnected.
The agent's running launches keep running.
In your launches, the threads the agent holds run on: at an agent breakpoint, after an agent step, or suspended by `suspend`.

`evaluate` and `get_variables` with `toString: true` run code in the debugged JVM.
They refuse a stop from `suspend`: the JVM calls methods only in a thread stopped by a breakpoint or a step.

**Hot code replace:** after a build, Eclipse replaces changed classes in a running debug launch.
The next result of `get_stack`, `suspend`, `resume`, `get_variables` or `evaluate` for an agent launch reports it under `hotCodeReplace`:

- `replaced`: the changed classes run from now on.
  Eclipse drops the affected frames and steps back in, so the thread gets a new stop.
- `failed`, with Eclipse's reason: the JVM refused the change, such as an added field.
  The old classes keep running.
- `obsolete`: a frame runs a method that was replaced, and finishes with the old code.

Eclipse names no classes, so neither does the report.
A failed replace opens no dialog for an agent launch.
Your own launches keep Eclipse's dialog.

### `set_breakpoint`

Sets an agent breakpoint and returns its id.

| Kind         | Arguments                                                              |
| ------------ | ---------------------------------------------------------------------- |
| Line         | `path` and `line`                                                      |
| Method entry | `symbol`, such as `com.x.Foo#bar(String)`                              |
| Exception    | `exception`, such as `java.lang.IllegalStateException`, with `caught` and `uncaught` |
| Watchpoint   | `field`, such as `com.x.Foo#count`, with `modification` and `access`   |
| Class load   | `classLoad`, a qualified type name, such as `com.x.Foo`                |

- A line without code moves to the next line with code in the same method.
  The result names the line it moved to.
- `condition` is a Java expression.
  The breakpoint stops only where it is true.
  An exception breakpoint and a class load breakpoint take no condition.
- `hitCount` stops at the nth hit only.
- `suspendPolicy` is `thread`, the default, or `vm`.
  `vm` stops every thread, for a race or a consistent snapshot.
- `launches` names the only running debug launches it applies to, whatever their `breakpoints` list says.
  A launch in run mode is refused.
- Without `launches`, it applies to every launch started without a list, running or later.
- A watchpoint stops where the field is written (`modification`, default true) or read (`access`, default false).
  At least one of them is true.
  A field of a superclass or an interface counts, such as `com.x.Foo#count` for a field `Foo` inherits.
  An unknown field is refused, and the refusal lists the type's fields.
  A compile-time constant is refused: the compiler copies its value into the code, so the JVM never reads or writes the field.
- A class load breakpoint stops when the class is prepared, in the thread that loads it.
  It takes the exact qualified name of a type an open Java project knows, no pattern.
  It does not stop for a class that a running launch has loaded already; the result names those launches in `notes`.
- `log` makes a line, method or field breakpoint a logpoint.
  It is a Java expression, such as `"total=" + total`.
  At each hit it is evaluated in the top frame, and the thread runs on.
  `condition` and `hitCount` apply as for a breakpoint that stops.
  An exception or class load breakpoint cannot log, and a logpoint takes no `suspendPolicy`.
- The result says when _Skip All Breakpoints_ is on in Eclipse.

### `remove_breakpoint`

Removes an agent breakpoint by `id`, or all of them with `all`.
Your breakpoints cannot be removed.
An agent breakpoint you deleted in Eclipse is reported as such.

### `list_breakpoints`

Lists every Java breakpoint, the agent's with their id and yours.
Each has its kind, location, condition, hit count, whether it is enabled and who set it.
A logpoint has its `log` expression.
A watchpoint has its `field`, and whether it stops on `modification`, `access` or both.
A class load breakpoint has the kind `classLoad` and its `type`.
Eclipse's suspend on uncaught exceptions and on compilation errors is not listed.

### `read_logpoints`

Returns the hits of logpoints, oldest first.

- Each hit has its sequence number, time, launch, logpoint and thread.
- It has the value of the expression as `text`, or why there is none as `error`.
  An expression that does not compile or throws is reported at each hit.
- The value is rendered as Java concatenates it, calling `toString()` on an object.
  It is cut at 1000 characters.
- `launch` and `breakpoint` narrow the hits.
  Hits in your launches are returned only while _The agent may debug launches I started_ is on.
- Without `offset` it returns the last hits.
  With `offset` it returns the hits from there on.
  Pass the returned `nextOffset` to follow a running launch.
- `maxEntries` defaults to 100, at most 500.
- The last 10000 hits of all logpoints are kept.
  `lostBefore` says that hits before `offset` are gone.

The expression runs code in the debugged JVM, so a side effect is real.
It may run 5 seconds per hit.
After a longer run, that logpoint logs nothing more in that launch.
Each hit compiles the expression again, which slows a hot loop.

### `get_stack`

Lists the stops of a launch, by launch id.

- Each stop has its id, thread, reason and frames.
- The reason is an agent breakpoint, one of yours, an exception, the end of a step, or a suspend.
- A stop from Eclipse's suspend on uncaught exceptions or compilation errors names the breakpoint `eclipse`.
- An exception stop names the type that was thrown.
- The top 20 frames are listed with method, line and file, the rest are counted.
- A frame of a replaced method is marked `obsolete`.
  A frame whose class is older than its source is marked `stale`; its lines may not match the file.
- The top frame's local variables are included, one level deep.
- `this` is included only by its type and number of fields.
- A value that changed since the thread's previous stop in the same method is marked.
- `waitSeconds` waits for the first stop when there is none yet, such as after `launch`.
  The wait ends early when the launch ends.

JVM system threads are left out, unless a breakpoint stopped one.

### `get_variables`

Reads the variables of a frame, by `stop` and `frame`.

- Without `path` it returns `this` and the local variables.
- `path` expands one value, such as `this.items[3].name`.
  A path may start with an `evaluate` result, such as `$1.name`.
- `depth` expands nested values, up to 3. The default is 1.
- Each value has its name, declared type, runtime type and value.
- A collection shows its elements, and a map its entries with their fields, such as `key` and `value`.
  They are read with `toArray()` in the thread of the stop, up to 5 seconds each and 30 seconds per call.
  A collection that takes longer, or any collection in a stop from `suspend`, shows its fields instead.
- Strings are cut at 1000 characters.
  Arrays and collections are paged, 100 elements per page; `cursor` gets the next page.
- Without `toString`, no method is called, except `toArray()` for collections and maps.
- `toString: true` adds each object's and collection's `toString()`, cut at 1000 characters.
  It runs code in the debugged JVM, such as a lazy load.
  A call that throws or runs longer than 5 seconds is reported in place of the text.
  All calls of one request may run 60 seconds together.
  After a call that ran too long, the rest are not called.

### `resume`

Resumes the thread of a stop, by `stop` and `action`.

| `action`        | Effect                                          |
| --------------- | ----------------------------------------------- |
| `resume`        | runs on, the default                            |
| `step_over`     | the next line in this method                    |
| `step_into`     | into the call on this line                      |
| `step_return`   | back to the caller                              |
| `drop_to_frame` | runs the method of `frame` again from its start |

- A step skips what Eclipse's step filter list names.
  The list applies even when the _Use Step Filters_ toggle is off.
- A step waits for its own thread.
  `resume` waits for the next new stop in any thread of the launch.
- Both wait up to `waitSeconds`: 30 by default, at most 1800.
- The result is the new stop, as `get_stack` returns it.
  Otherwise it says that the launch still runs, or that it ended.
- It lists the launch's other open stops.
- An ended test run points to `get_test_results`.
- Cancelling in the client ends the wait, not the launch.
- `drop_to_frame` needs `frame`, the index of the frame whose method runs again.
  The frames above it are popped, and the thread stops at the start of that method with a new stop.
  Step filters do not apply, so it stops there even in a filtered class, such as one of the JDK.
  Side effects of the dropped frames stay, such as changed fields or written files; the result says so.
  It is refused for the bottom frame, at or above a native frame, while the thread runs an evaluation, and when the JVM cannot pop frames.

### `suspend`

Suspends every thread of a launch and returns its stops, as `get_stack` does.
It finds where a launch hangs or loops.

### `get_threads`

Lists the threads of a launch: name, state, daemon flag, and the stop of a stopped thread.
JVM system threads are left out.

- The state is JDI's: `running`, `sleeping`, `waiting`, `monitor` (blocked on entering a monitor), `zombie`, `not started` or `unknown`.
  A thread stopped at a breakpoint shows the state it had before.
- Without `dump`, nothing is suspended.
- `dump: true` suspends the JVM for the read and resumes it.
  Each thread gets its top 20 frames, the monitors it holds, the monitor it waits for, and that monitor's owner.
- A thread that was stopped stays stopped and keeps its stop.
  The dump creates no stops.
- `deadlocks` lists each cycle of threads that wait for each other's monitors.
  Only `synchronized` monitors count: JDI does not show who holds a `java.util.concurrent` lock.
  The result says so.
- A JVM without monitor information gives the stacks only, and the result says so.
- In a launch with several JVMs, each thread and each deadlock carries `jvm`, 0 for the first.
  Deadlocks are found within each JVM.

### `evaluate`

Evaluates a Java expression in a frame, by `stop`, `frame` and `expression`.

- The expression sees what the frame sees: locals, `this`, fields and the classpath.
- It runs code in the debugged JVM.
  A side effect, such as an assignment, is real.
- Breakpoints do not stop it.
  Its result is not printed to the console, but what the expression writes to `System.out` is.
- The result is rendered like a variable and named, such as `$1`.
  `get_variables` expands it until the stop ends.
- An expression that does not compile is refused with Eclipse's messages.
- An exception it throws is reported with its type and message.
- `timeoutSeconds` defaults to 30.
  An evaluation that runs longer is reported as `timedOut`.
  Eclipse is asked to end it, and a method call in progress runs until it returns.

### `set_variable`

Sets a variable in a frame, by `stop`, `frame`, `variable` and `value`.

- `variable` is a path as `get_variables` takes it, such as `count`, `this.total` or `items[2]`.
  It names a local, a field or an array element.
  Its first step may also be a field the frame sees without `this`, such as a static field of its class.
- An element of a collection is refused: `get_variables` shows a copy of its elements.
  Call a method such as `set` with `evaluate` instead.
- A result of `evaluate`, such as `$1`, is no variable and is refused.
- A final field is refused.
  The compiler copies a static final constant into the code that reads it, and the JVM may keep the old value of other final fields.
- `value` is a Java expression evaluated in the frame, as `evaluate` does, with `timeoutSeconds` defaulting to 30.
  It runs in the debugged JVM.
- Java's assignment rules apply, as if `value` were assigned in the source.
  `5` boxes into an `Integer` and fits a `byte`, while `300` does not fit a `byte` and is refused with the compiler's reason.
- In a stop from `suspend` the JVM cannot call methods, so only a value that needs no call can be set, such as a literal into an `int`.
  Boxing needs a call.
- The result has the value `before` and `after`, rendered as `get_variables` renders them.

## Resources

Three read-only MCP resources mirror read tools.

| Resource                       | Mirrors                        |
| ------------------------------ | ------------------------------ |
| `eclipse://editor/active`      | `get_editor_context`           |
| `eclipse://editor/selection`   | `get_editor_context`           |
| `eclipse://problems/{project}` | `get_problems` for one project |
