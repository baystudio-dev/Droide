# External CLI integrations and publisher updates

The existing Extensions catalog and Agent backend picker now include Antigravity, Muse Code, Kimi Code and DeepSeek Harness. All use the existing ACP v1 transport, structured activity renderer, permission requests, model/configuration discovery, cancellation, conversation history and workspace-review lifecycle. No new chat controls or changes to portrait/landscape geometry are needed.

| Extension | Initially verified distribution | Panel command | Terminal / login |
| --- | --- | --- | --- |
| Antigravity CLI | Google's Linux ARM64 1.5.3 archive | `agy acp --process-per-session` | `agy`; `agy acp --login` |
| Muse Code | Meta 1.4.13-R6996.1 plus community `@bex-co/muse-code-acp` 0.11.0 and official `@muse-code/sdk` 1.4.12 | `muse-code-acp` (SDK backend) | `muse`; `muse login` |
| Kimi Code CLI | Official `@moonshot-ai/kimi-code` 2.5.2 | `kimi acp` | `kimi`; `kimi login` |

| DeepSeek Harness | Official `@deepseek-ai/dsh` 0.2.2-rc.1 (public preview), Node.js >=24.9 | `dsh --profile acp` | `dsh --profile headless "task"`; provider setup with `dsh web --no-open` |

Use Extensions to install/update, authenticate in the shared Ubuntu terminal, then select the agent in chat. Each CLI owns its credentials and native session state. A built-in Meta/Google/Kimi provider connection is independent of CLI authentication. Models, effort settings and supported commands come from the agent's ACP metadata; no model list is invented.

## Reopening a CLI session

Each ordinary ACP prompt carries the current message and its selected attachments. The CLI owns conversation history. Droide sends short scope guidance on the first ordinary prompt of a connection and after a native command or an interrupted turn. A file or folder picked with `@` in the composer stays text in the prompt, such as `@src/app.ts` or `@"docs/My notes.md"`, relative to the CLI's working directory. Droide sends only the path, never the file's contents; the CLI reads it with its own tools. Advertised slash commands are delivered verbatim. Reconnecting with `session/load` or `session/resume` uses the existing native session ID.

When a CLI accepts embedded text resources, Droide sends each verified file excerpt in its typed resource and removes the matching composer preview from the outgoing text. Saved chat messages retain their original text and attachment references. A CLI using the local attachment bridge can read the original with the current turn's lease. If a stored preview differs from the file, Droide preserves both for comparison.

The CLI discovers Droide's IDE tools through MCP `tools/list` and decides how to present their schemas to its model. It can request editor buffers, project instructions, diagnostics and handbook sections as needed. For a CLI in chat, Droide's read, search and list tools use its working copy, including files it just created, together with unsaved editor text. Diagnostics and language queries use the project in the editor. [ACP context measurements](../verification/konteks-acp-cli.md)

Droide reuses the project’s CLI working copy after a clean shutdown, also when Android has given the app storage another device number after a restart or a system update. If Android interrupted a session and its process may still write files, Droide opens a separate working copy from the saved project. This applies to external agents in the chat panel. The CLI handles conversation resume through its own ACP transport.

Stopping a CLI, closing Droide or losing the process while project files are being copied does not lock the working copy. The next connection keeps the files that were copied, undoes a half-finished replacement and copies the rest. A project file that changes while it is being copied is left for the next synchronization; the other files continue. Only a path that Droide and the CLI both changed needs review under **Files**.

A file that is still being written, such as the log of a running server, no longer stops a connection or a synchronization. It waits for a later synchronization, the other files continue, and Droide names the files that are waiting.

## Files from a CLI in the chat

A CLI in chat can show a finished file to the user, such as an image, a video, a document, an archive or an APK. Droide offers the MCP tool `droide_send_file` with a `path` in the CLI's working copy to every CLI that loads MCP tools. A CLI without MCP support can run `droide send <file>` in its working folder. Both need an active prompt and put the file only in that conversation. The card has the same buttons as a file from the built-in agent.

Files up to 64 MiB are copied at once, before synchronization, and kept for seven days. Larger files are linked to the project file, so a video of several hundred MiB takes no extra space. A link opens after the changes of that reply are saved to the project, and it always uses the current file at that path. A Plan turn saves no files, so it can link only files that the project already has. One reply shows up to 16 files. The CLI's read permission applies; hidden files, credentials and files outside the project are refused.

Images that a tool of the CLI produces, such as a screenshot or a chart, appear in the chat as well, up to eight per reply. Images that a tool only reads do not. Links and images in the CLI's own message work as before.

## Questions from a CLI

A CLI can ask for a decision while it works. Droide advertises form elicitation from the Agent Client Protocol, and any CLI or adapter that sends `elicitation/create` gets the same question panel as the built-in agent. The panel shows one question at a time with its options, a field for your own answer, and the required fields of the request. **Skip** declines the request. Stopping the turn, closing the connection or a withdrawal by the CLI closes the question. Fields the CLI marks as secret are hidden while you type and are not kept in the chat. Requests that open a web address instead of a form are not advertised.

Folders follow the CLI as well. After a CLI renames, moves or deletes a folder, Droide applies the file changes and then removes the old project folder if nothing is left in it. An old folder that still holds something stays, for example `.env`, `node_modules` or a file edited in the project meanwhile. Empty folders created by the CLI appear in Explorer, and a new project file in a folder the CLI removed earlier is copied to the CLI again. When changes need approval, folders are listed in the same request as the files.

Open **Files → Earlier CLI copies** to recover unpublished work. Select a copy and choose **Save working copy as TAR** to save its contents under a new project filename. The same dialog lists file versions retained during synchronization. You can export the resulting archive from Explorer.

Droide keeps the 50 most recent replaced versions of each file in the CLI working copy. Older ones are deleted by a synchronization that changes files while no CLI process is running. To free the rest, open **Files → Retained versions → Clean up old versions**. Droide shows how much space they use and asks before it deletes them. Unresolved conflicts and versions that a CLI changed after their replacement are always kept.

## Installation and ownership

- Antigravity uses the original publisher archive. Latest resolves Google's platform manifest. SHA-512 authenticates the download; a canonical SHA-256 is recorded afterward for receipt compatibility. The independently verified 1.5.3 checksum remains a historical pin. `--process-per-session` is documented as required for client-provided HTTP MCP servers. Managed wrappers and health probes set the documented `AGY_CLI_DISABLE_AUTO_UPDATE=true` to prevent replacement of sealed bytes outside Extensions.
- Muse's official launcher normally updates its native executable. Extensions resolves the public stable channel and its ARM64 SHA-256/size manifest, then installs an exact, separate `runtime.muse-code` receipt. At this audit the channel advanced to 1.4.14-R7309.1 (371,529,960 bytes). An adapter remains bound to its selected runtime, not a mutable PATH lookup. It is downloaded on demand, not embedded in the application source or APK.
- The Muse installation plan discloses both components before execution, installs/reuses the verified runtime, then installs the adapter. The adapter receipt records an exact runtime dependency in addition to its optional managed Node dependency. Ownership verification and reuse reject missing, replaced or foreign runtimes. The adapter exports the owned guest executable path through `MUSE_CODE_EXECUTABLE`; `muse` delegates `--cli` to that same original binary. SDK mode is explicit, preserving interactive approvals and resumable sessions. No exec/yolo fallback is selected.
- Native and npm components retain the existing stage, verification, seal, activation, recovery and uninstall dependency guards. A failed adapter install can leave the reusable native receipt. As with other shared dependencies, uninstalling an adapter does not implicitly delete its runtime or login/history data.
- Kimi's current official distribution is TypeScript/Node, not the older Python `kimi-cli`. Node's complete engine constraint (`>=22.19.0`) is checked with the existing npm semver runtime gate. Kimi's postinstall migrates old global launchers; it is unnecessary for a private managed install and remains disabled. Its documented/source-defined `KIMI_CODE_NO_AUTO_UPDATE=1` preserves the managed package.
- npm installation retains registry SHA-512 locking and disables lifecycle scripts. All nine external agents accept publisher updates from Extensions. npm packages accept latest/tags/exact versions, while known historical pins still reject changed bytes. Native packages accept publisher-attested releases only: Antigravity exposes the current manifest and its historical reviewed release; an unavailable version fails explicitly. Runtime engines, owned dependencies, integrity, command health and activation checks remain enforced. No arbitrary download URL or version substitution is accepted.
- Plan and Build selection use native advertised mode IDs. Where advertised, the safe fallback is `default`; no auto/yolo/sandbox-disabling flags are added. An unsupported native sandbox or device permission remains a reported error, not a reason to silently weaken the CLI's policy.
- A CLI mode that relies on the CLI's own Linux sandbox needs user namespaces. Android kernels normally leave them out, so Antigravity reports that `auto` is unavailable with `EINVAL`. PRoot cannot add them. Its other modes keep working. For fewer questions, choose `accept-edits` and set **Tool Permission** to `always-proceed` in `/config`. Commands then run without a question and without a sandbox.

## Publisher documentation

- [Google Antigravity ACP](https://antigravity.google/docs/cli/acp/), [editor integration and process-per-session](https://antigravity.google/docs/ide/extensions/acp/), [updater troubleshooting](https://antigravity.google/docs/cli/troubleshooting/), [official repository](https://github.com/google-antigravity/antigravity-cli). The public repository contains docs/examples, not the full proprietary native implementation. Official installer, platform manifests and original native bytes were examined separately.
- [Meta Muse Code](https://dev.meta.ai/docs/muse-code), official installer/launcher and release manifest; [community adapter source at v0.11.0](https://github.com/bex-co/muse-code-acp/tree/v0.11.0), including modes, SDK launch and pinned host integration tests.
- [Kimi installation](https://www.kimi.com/code/docs/en/kimi-code-cli/guides/getting-started.html), [native ACP](https://www.kimi.com/code/docs/en/kimi-code-cli/reference/kimi-acp.html), and the original published npm package including its mode taxonomy, update gate and postinstall migration source.

## Validation boundaries

Focused Kotlin/Compose compilation and host regressions cover catalog/install identity, artifact substitution rejection, runtime reuse, availability, session bootstrap/resumption, mode safety, activity projection and isolated history for all nine agents. Original Kimi and Muse adapter npm packages install with lifecycle scripts disabled. Actual upstream binaries/adapters answer ACP `initialize` with protocol version 1; original terminal commands and Muse `--cli --version` are checked separately.

The native protocol smoke checks run on Linux x86-64 with fresh homes and no provider credentials or inference requests. Official ARM64 downloads are checksum-verified and inspected separately. This is not proof of Android/PRoot execution, authenticated model access, native sandbox support, complete browser/tool execution, or vendor licensing eligibility on every device. A new APK and device acceptance are still required. No Dropbox upload is part of this change.

## DeepSeek protocol and configuration

The official full source was downloaded from `deepseek-ai/deepseek-harness`, commit `fcc0ad462172522aaf5c93a7b2e01f6b9f0b0159`. `packages/acp/acp/src/index.ts`, its README and `packages/bundle/acp-app/cordis.patch.yml` establish the supported protocol. This is the official public preview, not a third-party DeepSeek-branded CLI.

ACP exposes structured tool activity, permission requests, model/reasoning config options and HTTP MCP. It advertises `sessionCapabilities.resume`, not `loadSession`: the shared bootstrap now negotiates `session/resume` when load is absent, retaining the selected session ID, workspace, cancellation and process ownership. It does not replay history on resume; Droide retains its own chat history. Native Plan mode is not advertised, so Build uses native defaults and unsupported Plan requests remain explicit errors. No permission-mode override is injected.

`dsh` is the only public command. `dsh web --no-open` opens the local setup UI (default http://127.0.0.1:3080) for provider configuration. `dsh --profile headless "task"` is the terminal one-task interface; an interactive TUI/login command is not invented. Settings, credentials and profiles live outside the versioned package under the CLI-owned home. Built-in Droide provider keys are not copied to it.

Updates stage and check new packages before selecting them. Configuration and history are not deleted by updates. A healthy install does not prove every future CLI version works on every Android device: incompatible engines, missing ARM64 assets, changed commands or protocol are reported; signed-in workflows and PRoot sandbox compatibility require device validation. DeepSeek's full dependency tree is large and downloaded on demand, not bundled into the APK.
