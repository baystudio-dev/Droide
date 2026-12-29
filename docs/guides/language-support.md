# Language support and optional tools

Language registration, file artwork, syntax highlighting and local completion are available without installing a compiler. External language servers start when their features are requested for a matching document. Opening or editing a file does not install packages, probe every toolchain or download a runtime.

| Files | Editing features | Optional external tools |
| --- | --- | --- |
| `.bat`, `.cmd` | Grammar, snippets, completion, label and variable outline, same-file definition navigation | A custom language server for additional analysis. Execution requires Windows `cmd.exe`; Linux shell interpreters are not substitutes. |
| `.ini`, `.conf`, `.cfg` | Grammar, section/key outline; section syntax checks for `.ini` | A custom server for a specific dialect or schema. Generic `.conf`/`.cfg` documents receive no INI syntax errors. |
| `.properties` | Java Properties highlighting, decoded-key outline and Unicode escape checks | A custom server for framework-specific validation. |
| `.makefile` suffix | Syntax support with an explicit status message | The reviewed Make server accepts `Makefile`, `GNUmakefile`, `.mk` and `.mak`. The `.makefile` suffix remains syntax-only unless a custom server supports it. |
| `.mdx` | Markdown editing plus optional dedicated MDX intelligence | Install **MDX** from Extensions. Its Node runtime and compatible TypeScript SDK are installed separately on demand. |
| `.goose` | Official Goose grammar and file icon, completion, snippets and Run registration | Separately install the aardappel/goose compiler; its built-in server supplies language intelligence. |
| `.luau` | Syntax highlighting, completion, block indentation, `require` paths and Run registration | Install **luau-lsp** for diagnostics, typed completion and navigation, and **Lute** for Run. |

Local document analysis uses the current unsaved editor buffer. It is read-only, bounded to 256 Ki characters and 2,000 symbols/diagnostics, and never scans the project. Held navigation results are invalidated when their document changes or closes. Local INI/Properties checks cover the rules listed above; a clean result does not certify application configuration. Batch local support does not claim syntax validation. Explicit custom server declarations take precedence.

## Code colors

The editor, code in chat and diffs share one set of colors, taken from VS Code's default dark and light themes. Each theme in Droide chooses the background and text color; a code color with too little contrast on that background is adjusted.

An imported VS Code theme or a project theme with `tokenColors` brings its own code colors. Droide applies them by kind of token, such as comment, string, keyword or function, and uses the most specific matching rule. Text the theme does not mention keeps the theme's text color. `editorBracketHighlight.foreground1` to `3` set the bracket colors. Rules for a scope Droide does not distinguish, and `tokenColors` that name a separate `.tmTheme` file, are not used. Such a theme falls back to the shared colors when none of its rules apply.

A running language server refines the colors. Parameters, for example, get their own color only from its results.

Markup in `.jsx`, `.tsx` and `.js` files is recognized where a value can start, so comparisons and type parameters such as `<T,>(x: T)` stay code.

## Files changed outside the editor

Language servers learn about saves, agent edits, moves and deletions in Droide right away, from the exact paths. Changes from a terminal command, Git, a linked folder or an external agent are found by one check when that work finishes. While a command keeps running, returning to the editor also starts a check.

A check compares the size and time of files that language servers use and never reads their contents. It runs only while a server that needs it is alive. There is no periodic scan, and changing tabs or focus does not start one. Hidden folders, `node_modules`, `site-packages`, `__pycache__`, `obj` and `intermediates` are skipped. A project with more than 50,000 entries or 10,000 such files is compared once. After that, only the folders of open files and of the selected C# solution are, so a project file that a command changes elsewhere does not ask for a new C# consent.

| Server | After a change |
| --- | --- |
| Pyright, gopls, Intelephense | Receives the changed paths and keeps running |
| Servers with an index that cannot be refreshed | Restart on the next request after a change made in Droide, as before. After a change found by a check, they restart only when one of their own files is affected. |
| C# | Code changes stop the current analysis and keep your consent, so **Retry project analysis** is enough. A changed project file (`.csproj`, `.sln`, `.props`, `.targets`, `nuget.config`, `global.json` and similar) needs a new consent, because it decides what analysis may run. |

Packages installed into a Python environment are outside this check. Pyright finds them after the next Python file is added to the project, or when the project is opened again.

## Run for one file

- A `.sh` file runs with the shell named in its first line, such as `#!/bin/bash` or `#!/usr/bin/env zsh`, including its flags. Without one it runs with `sh`, which is `dash` in Ubuntu.
- C files are linked with the math library. Rust files use the 2021 edition; a Cargo project keeps the edition in its own manifest.

## Path suggestions

Typing a path in one of these places lists the files and folders of the project with their file icons. No language server is needed.

| Where | Example |
| --- | --- |
| HTML, Vue, Svelte, PHP and Markdown attributes that hold a URL (`src`, `href`, `poster`, `action` and similar) | `<link rel="stylesheet" href="src/` |
| CSS, SCSS and Less `url()` and `@import`, `@use`, `@forward`, including `<style>` blocks and `style` attributes | `background: url(img/` |
| Relative module specifiers in `import`, `export … from`, `import()` and `require()` | `import { snake } from './` |
| Markdown links, images and link references | `![logo](assets/` |
| C, C++ and Objective-C `#include "…"` and `#import "…"` | `#include "utils/` |
| Dart `import`, `export` and `part`, once the path has a `/` | `import 'src/` |
| Ruby `require_relative` (inserted without `.rb`) | `require_relative "lib/` |
| Luau `require` with `./` or `../` (inserted without `.luau` or `.lua`) | `require("./` |
| Rust `include!`, `include_str!`, `include_bytes!` and `#[path = "…"]` | `include_str!("../assets/` |
| PHP `include` and `require`, including `__DIR__ . '/…'` | `require_once __DIR__ . '/inc/` |
| LaTeX `\input`, `\include` and `\subfile` (inserted without `.tex`), `\includegraphics`, `\bibliography` and `\addbibresource` | `\includegraphics{figures/` |
| Zig `@embedFile` | `@embedFile("assets/` |
| Shell `source` and `.`, Dockerfile `COPY` and `ADD` sources, Makefile `include` | `source ./lib/` |
| A string that starts with `./` or `../`, in any language except plain text, Markdown and LaTeX | `open("./data/` |
| An unquoted `./` or `../` value in shell scripts, YAML, INI, properties, Dockerfiles, Makefiles, CMake and PowerShell | `build: ./services/` |

- **Resolving paths.** A path resolves against the folder of the open file. A path that starts with `/` resolves against the project root. There are three exceptions:
  - After PHP's `__DIR__ .`, a leading `/` means the folder of the open file.
  - In a Dockerfile, `COPY` and `ADD` sources resolve against the Dockerfile's folder, the usual build context. `COPY --from=…` gets no suggestions.
  - In files under `.github/`, a `./` value resolves against the project root, as GitHub Actions does.
- **What is not a path.** These get no suggestions:
  - paths outside the project
  - URLs and anchors
  - template expressions
  - values built at run time, such as `$dir/`, `~/`, `{name}/` or a glob with `*`
  - text in comments

  When no entry matches what you typed, the usual suggestions appear instead.
- **Picking an entry.** Picking a folder adds `/` and shows its contents. Picking an entry replaces the rest of the value after the caret, as in VS Code.
- **What is listed.** The folder list leaves out the open file. Hidden entries such as `.github/` appear once the typed name starts with a dot. In an unquoted value, names with spaces are left out, except in shell scripts, where spaces and shell characters are escaped with a backslash. Files that fit the element come first. For example, `<link rel="stylesheet">` lists style sheets first, `<script src>` lists scripts first, and `<img src>` lists images first.
- **SCSS partials.** `@use` and `@import` in SCSS insert a partial such as `_vars.scss` as `vars`.
- **Module file extensions.** Module specifiers follow the style the file already uses. When the file has no relative imports yet:
  - JavaScript files and inline scripts keep the full file name, as browsers and Node.js require.
  - TypeScript, JSX, TSX, Vue and Svelte files leave out `.js`, `.jsx`, `.ts` and `.tsx`.
- **Package names.** A bare package name such as `react` or an alias such as `@/components` stays with the language server.

## MDX

Use the existing Install/Update actions in Extensions. The reviewed server is `@mdx-js/language-server` 0.6.4; publisher updates remain available. Installation resolves a compatible TypeScript SDK, locks package integrity and performs an initialize/shutdown check before activation. A failed installation does not replace a working installation.

The registered built-in route uses the SDK belonging to the selected managed MDX installation, rather than a project `node_modules` copy. It does not enable the server's general TypeScript analysis. The upstream MDX server can load project-specified remark and virtual-code plugins, so project analysis uses the existing explicit Enable/Revoke controls. Opening a file grants neither installation nor project execution permission.

## Luau

Coloring, completion and indentation for `.luau` files are part of Droide and need no download. Words that Luau treats as ordinary names, such as `new`, `data` or `type` outside a declaration, are not colored as keywords. `.lua` files share the same scanner, including long comments (`--[[ ]]`) and long strings (`[[ ]]`).

The other parts are optional and are installed only when you ask for them:

| Part | Extensions | Purpose |
| --- | --- | --- |
| [luau-lsp](https://github.com/JohnnyMorganz/luau-lsp) | **luau-lsp**, under language servers | Type checking, typed completion, hover, navigation and rename |
| [Lute](https://github.com/luau-lang/lute) | **Lute (Luau Runtime)** | Runs the open file with `lute run <file>` |
| [StyLua](https://github.com/JohnnyMorganz/StyLua) | **StyLua** | Formats Lua and Luau from the terminal |

Both downloads are the publishers' Linux ARM64 releases. The Luau project does not publish its own `luau` command for Linux ARM64, so Run uses Lute. Installing the server from Extensions also installs Node.js, which runs the start and stop check before activation.

A copy installed from the terminal works as well. Droide uses `luau-lsp` and `lute` from the Ubuntu PATH, for example:

```sh
apt-get install -y curl unzip libstdc++6
curl -fLO https://github.com/JohnnyMorganz/luau-lsp/releases/latest/download/luau-lsp-linux-arm64.zip
mkdir -p "$HOME/.local/bin"
unzip luau-lsp-linux-arm64.zip luau-lsp -d "$HOME/.local/bin"
luau-lsp --version
```

The server reads `.luaurc` from the project. Roblox globals such as `game` and `workspace` are not included yet, so the server reports them as unknown in Roblox scripts.

## Goose compiler and server

The language is [aardappel/goose](https://github.com/aardappel/goose), not an AI assistant with the same executable name. Droide deliberately invokes `goose-lang run <file>` and `goose-lang lsp`. Expose the selected compiler as `goose-lang` on the Ubuntu PATH. The compiler version is user-selected; updating it also updates the LSP server.

Only the small upstream editor grammar, icon and license are in the Droide source/APK. No Goose compiler, standard library, TinyCC payload or compiler source is bundled. The current v2026.4 release has no Linux ARM64 prebuilt. Its Linux x64 and macOS ARM64 artifacts cannot run in Droide's Linux ARM64 environment.

For Linux ARM64, use the upstream source build in Droide's Ubuntu terminal when needed. Prerequisites are Git, CMake 3.27 or newer, a C++20 toolchain and C development headers. Install missing prerequisites explicitly through Extensions or Ubuntu's package manager. Then run:

```sh
goose_version=v2026.4
goose_root="$HOME/.local/share/goose-lang/$goose_version"
git clone --depth 1 --branch "$goose_version" https://github.com/aardappel/goose.git "$goose_root"
cmake -S "$goose_root" -B "$goose_root/build" -DCMAKE_BUILD_TYPE=Release -DGOOSE_BUILTIN_LIBS=
cmake --build "$goose_root/build" --parallel 2
"$goose_root/build/goose" version
mkdir -p "$HOME/.local/bin"
ln -s "$goose_root/build/goose" "$HOME/.local/bin/goose-lang"
command -v goose-lang
```

Run each step only after the previous one succeeds. `ln -s` refuses to replace an existing destination; inspect an existing alias before changing it. Keep the source/build directory intact: the compiler uses its matching standard library and TinyCC support files. An explicit `GOOSE_STDLIB` override must point to the matching library. Optional native packages are not built by this command; a program importing them can invoke the compiler's upstream package installation behavior when explicitly run.

For an update, select a new upstream tag, build in a new version directory, verify it, then point the owned `goose-lang` alias at that build and restart the language server. Keep the previous version until the new one works. No update or source build runs during editor startup.

The integration is verified with the upstream v2026.4 Linux x64 compiler on the development host. ARM64 compilation, PRoot execution and on-device editor behavior require device validation; the catalog does not claim a verified one-click ARM64 installer.

## Extending coverage

`LanguageIntelligenceCoverageTest` checks every built-in filename/extension against an actual server registration or explicit editing support/limitations. `FileIconRegistryCoverageTest` checks file artwork for those registrations. These checks run during development, not on application startup. Custom language/server declarations remain supported, but their external tools are supplied and configured separately.
