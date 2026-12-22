# Device storage

Device storage extends access to Android shared files without relocating private projects. The editor, repository, recovery records, CLI review copies, toolchains and caches keep their existing ownership and paths.

## Build and enable

The capability is explicit and independent of the distribution setting:

```
-PDROIDE_DEVICE_STORAGE=true
```

Use it with the existing current-source debug/release lanes. The source-only build helper accepts `--device-storage`. Default builds do not request `MANAGE_EXTERNAL_STORAGE`. Device-storage source debug builds preserve the existing debug metadata overlay. The minimum SDK remains 29 and the target SDK remains 36.

On Android 11 or newer, select **Settings → Files & Workspace → User → Access shared files**, then use **Android file access** to grant access. The preference and Android grant are separate. On Android 10, use the existing file picker, linked folders, import and export; no legacy-target workaround is used. Terminal **Commands** includes step-by-step guidance for both storage options.

## Ownership and launch behavior

`StorageAccessController` observes the explicit preference, Android grant and available `StorageVolume` metadata. It does not enumerate file trees, install anything, start a service or poll in the background. Generations change when observed access or volume metadata changes. During an explicit transfer, access observations are throttled to 250 ms; operating-system failures still terminate I/O immediately.

`ExternalMountPlan` adds validated PRoot arguments to new user terminal/task and external CLI launches. Primary storage uses its Android-provided path and the `/sdcard` guest alias; removable volumes retain their actual paths. It never binds `/data`, changes the shell, HOME, PATH or initial cwd, or restarts existing sessions. Restricted analysis, health and certification launch routes stay private by default. `TerminalLaunchSpec.storageAccess` and execution diagnostics retain the actual launch snapshot.

After changing access, open a new terminal or reconnect the CLI. Disabling the preference closes new admission; it cannot unmount a running process or revoke an already-open descriptor. Stop those sessions or use Android settings to revoke permission. PRoot runs under the app UID; it is not a separate kernel sandbox. Other apps' private data and Android-restricted directories remain protected by Android.

## Agent tools

The native `storage` and external `droide_storage` adapters use the same `StorageOperationService`. Legacy workspace paths remain confined to the project. Discovery returns a compact schema and status on demand, not a phone-wide file index.

| Operation | Behavior |
| --- | --- |
| status / locations | Report build support, user choice, Android grant, generation and available volumes |
| list | Sorted immediate children. Pass `next_cursor` back as `cursor` on the same directory for the next page. Optional `limit` is 1–150. |
| stat | Type, size and content version; regular-file versions stream SHA-256 |
| read | UTF-8 files up to 64 KiB; output pages up to 4,000 characters |
| write | New text file only, up to 64 KiB; never replaces an existing destination |
| mkdir | Create one directory; reports namespace durability separately |
| copy / export | Stream an exact regular file to a new shared destination, up to 4 GiB |
| import | Stream into a new project file through the existing repository and document guard |
| move | Move to a new name within the same volume using the observed version. On Android volumes that reject an exclusive rename, a regular file needs enough free space for a verified copy. |
| delete | Remove a regular file to an adjacent retained recovery name; requires its version |

The external bridge retains its 4,096-byte request limit and accepts at most 1,500 content characters. Its terminal remains available for larger writes, overwrites, directory operations and cross-volume workflows. Tool limits are not extension whitelists or restrictions on the authorized terminal.

The existing permission engine checks concrete targets before reusable volume-scoped session approval. DENY always wins. Changing storage generation invalidates reuse, and closing a bridge clears its grants. Read-only agent modes cannot mutate shared files. Arbitrary shell commands retain the existing shell and ambiguous-command permission gates; no CLI skip-approval flags are added.

In ACP chat, `droide_storage` follows the active prompt even when the browser is disabled. Plan can inspect and read. Edit can request changes. Stop cancels outstanding storage requests and approval dialogs. A session grant can carry across prompts in the same conversation and mode. Switching conversation or mode, or disconnecting, expires it. A CLI launched from the terminal has its own approval scope.

Concurrent storage-tool calls on unrelated files can proceed during a transfer. Calls that use the same file, or a path under a directory being moved, wait for the conflicting operation. A directory listing can run during child writes. Its cursor is the last name returned, so changes by an app or terminal between pages can affect subsequent results.

Shared-storage changes are direct. They do not enter project review, project Undo or an implicit SAF synchronization. Import/export explicitly uses the saved project repository. A changed linked folder remains subject to the existing conflict checks on its next synchronization.

CLI import results identify the saved editor workspace as their target. An active CLI review copy is not overwritten mid-turn; the next mirror refresh brings in imported files through the existing conflict-aware merge. Import continues to respect unsaved-document admission. Status/locations refresh after approval and refuse to complete for a closed owner.

## Transfers and failure handling

File access uses existing anchored directory descriptors and rejects symlink escapes. Where the volume supports exclusive rename, a write, copy or export streams into a sibling `.droide-transfer-*` file, flushes it and publishes it atomically. An interruption can leave staged data in that file.

On Android shared volumes that reject exclusive rename, Droide writes a small `.droide-transfer-*` receipt with the destination name and expected byte count, then creates the destination exclusively. Its name can be visible to other apps during the transfer. Droide streams the payload once, flushes it, reads it back to verify SHA-256, and removes the receipt on success. A transfer interrupted after destination creation can leave both the partial destination and its receipt. Inspect both before retrying. An existing destination is preserved. The result reports directory synchronization through `durable`, and reports the path if a receipt could not be cleaned up.

Deletion retains `.droide-removed-*` data rather than claiming that it freed space. Review that copy before explicitly purging it. Cross-volume move has no implicit copy-and-delete fallback. Read-only media, unmounted media, changed sources, lost permission and cancellation do not become empty successful results.

Move pins the observed source and checks its path identity. On a volume without exclusive rename, a regular-file move verifies the new copy and synchronizes its directory before retiring the source. Droide checks the retired source and the destination again before cleaning up. A directory move reserves a new empty destination and moves the subtree there. When a move requires review, inspect the paths reported. Other applications can still change shared files independently.

Shared Android storage does not guarantee POSIX permissions, executable files, symlinks or locking. Use the private project/workstation for native builds and install runtimes on demand as before.

## Linked folders

A project opened from an Android folder works on a private copy that Droide synchronizes with that folder. When synchronization cannot finish, because of a conflict, lost access or an unavailable provider, you can still leave the project. Changes that were not copied stay in Droide. When you open the project again and synchronization fails, Droide offers to open the saved copy without syncing. This is not offered after an interrupted exchange of the copy, because that has to be completed first. Droide never picks a side of a conflict for you.

Symbolic links, such as the ones that package managers create in `node_modules/.bin`, stay in Droide and are not copied to the linked folder. All other files keep synchronizing. If a file with the same name appears in the linked folder, Droide reports a conflict. Deleting the containing folder from the Android side also removes the links inside it.

## Android Files integration

The separate **Show project in Android Files** switch publishes one project through a read-only `DocumentsProvider`. Android grants access through its picker. Opaque document IDs are bound to persisted project directory identity; unsharing and resharing produces new IDs. No runtime, workspace restoration, foreground service or Ubuntu setup is started by provider queries.

Only saved file bytes are exposed. Internal state, sensitive paths and symlinks are excluded. There is no writable private-project descriptor. Reads use anchored inputs and reliable pipes with cancellation/error reporting; clients needing seekable files should use Explorer export. A maximum of two simultaneous reads and 2,000 entries per listing keeps requests bounded. Existing export handles larger folder transfers.

## Validation

Focused tests live in `app/src/test/java/com/baystudio/droide/core/storage`. They cover mount scope, preservation of cwd/environment, unavailable grants, path escape, publication conflicts, exact binary transfer, version checks, read-only modes, cancellation of authority, session grants and shared-document identity. Existing Run/compiler and terminal-launch regressions must continue to pass.

`SharedStorageTransferDeviceTest` exercises the mounted Downloads filesystem. Use the AndroidJUnitRunner lane (`-PDROIDE_FRONTEND_DEVICE_TESTS=true`) with device storage enabled in the build and granted in Settings on the test device. The test creates its own folders, compares binary contents after move and recoverable delete, and interrupts an export after its first chunk to exercise recovery. It skips when Downloads access is unavailable.

Device acceptance additionally requires Android all-files grant/revoke, a secondary Android user, available removable media, physical Files-app copy-out, existing versus newly opened PTY/CLI sessions, and foreground/background Exit. Host JVM tests do not establish those device results. Do not change release/signing identity or publish a build merely because these tests pass.
