# Agent skills

Droide uses one `SKILL.md` catalog for the built-in agent, the chat composer,
Settings, and external CLI agents connected to the Droide IDE MCP bridge. Existing
project/plugin skills remain supported. No migration or startup scan is required.

## User workflow

Open **Settings → Skills**, or enter `/skills` in chat. The existing User/Workspace
selector chooses the destination. User skills are private to this installation and
available across projects; workspace skills are saved in
`.droide/skills/<name>/SKILL.md`. A workspace skill overrides a personal skill with
the same name. Each scope in Settings can still manage its own copy.

Create a skill using the editable Markdown form, or import `SKILL.md` / a ZIP (also
named `.skill`) with one or more skill folders. Every folder with a `SKILL.md` becomes
one skill including everything below it: references, scripts, templates and other
assets keep their relative paths. Files outside such folders and packaging leftovers
(`.git`, `node_modules`, `__MACOSX`, `.DS_Store`) are ignored. One invalid skill is
named without blocking the others. Imports do not execute scripts.

When a skill name is already taken, Droide asks before replacing it. Replacing swaps
the whole folder and deletes the previous files; if publication fails, the installed
version is put back. Existing skills open for inspection with a list of their files;
managed skills can be edited or removed. Removing a skill deletes its whole folder after
a confirmation that names the number of files. Plugin skills and skills in other project conventions are read-only
in this form: edit the owning source or create a separately named copy.

```markdown
---
name: review-code
description: Review changes for correctness and maintainability
user-invocable: true
disable-model-invocation: false
---
Read the changed files and relevant callers. Identify reproducible issues.
Read references/checklist.md when reviewing a database migration.
```

New names contain 1–64 lowercase letters/digits with single hyphens. A description
and nonempty body are required. Legacy case/underscore names remain readable, with a 256-character discovery limit. Unknown
frontmatter does not grant permissions. `user-invocable: false` omits the skill from
composer suggestions. `disable-model-invocation: true` omits it from automatic model
discovery; an explicit user selection can still load it. These are discovery controls,
not filesystem access controls.

Typing `/` or `@` offers named skills alongside existing shortcuts. Selecting a
skill inserts `/skill/review-code` or `@skill/review-code`, leaves the draft editable,
and does not send it. Plugin skill identifiers include the plugin namespace, for
example `@skill/reviewer:review-code`. `/skills` itself is local navigation; commands
with attachments continue through the normal chat flow. The selected identifier
instructs the agent to load the skill before using it; it does not insert every skill
body into the conversation or grant tool permissions.

## Catalog and loading

The precedence is `.droide/skills`, `.agents/skills`, `.github/skills`,
`.copilot/skills`, `.agent/skills`, `.claude/skills`, `.opencode/skills`, personal
skills, then integrity-checked enabled plugin contributions. Plugin names are
namespaced. Personal storage is `filesDir/agent-skills`, outside each project.

Discovery reads frontmatter on demand. It opens no MCP processes and performs no
network requests or recursive workspace search. Standard roots inspect at most 512
immediate entries and accept up to 100 skill directories; the effective catalog is
limited to 160 unique skills. Tool descriptions expose at most 40 summaries, and
`operation=list` searches/pages that bounded catalog. Composer suggestions are loaded
once when entering a completion query, not for every keystroke. Settings loads only
when opened or refreshed. The legacy 200 KB reader limit remains; newly written
frontmatter is limited to 8 KiB. Full bodies/resources are read only when selected.

## Agent tool contract

Built-in agents use `skill`; connected external agents use `droide_skill`:

| Operation | Purpose |
| --- | --- |
| `list` | Search `query`; page metadata with `offset` |
| `load` | Read `name`; returns source, bounded instructions, current SHA-256 |
| `list_resources` | Page all supporting paths inside the selected skill folder |
| `read_resource` | Read a relative UTF-8 resource on demand |
| `copy_resource` | Copy a file or whole folder to a new `destination`; nothing is overwritten |
| `save` | Save full Markdown `content` to `scope=workspace` or `user` |
| `remove` | Delete a personal or workspace skill with all its files, when the user asks for it |
| `import` | Add every skill in a folder, ZIP/`.skill` file or chat attachment at `path`; `replace=true` swaps installed ones |

Reads use the effective combined catalog by default. Explicit `scope=user` or
`scope=workspace` selects that library, including when another scope overrides its
name. This lets an agent read and update the correct personal copy.

Load/resource text pages use UTF-16 offsets without splitting surrogate pairs. A
continuation requires `expected_sha256` from the first page so changed text cannot be
silently combined. Updating a skill also requires its current full-document SHA-256;
creating without one refuses to overwrite an existing entry. Built-in mutations require
Build mode. Both bridges apply the normal skill/read/edit permission gates; no skill
metadata changes those gates. External CLI operation modes remain owned by the CLI;
Droide's bridge separately checks workspace permissions and its live owner.

The shared bridge works in external chat and in Droide terminals configured with
Droide MCP. It does not change each vendor's global configuration or assume native
support for Droide tags. MCP initialization/tool descriptions explain selected skill
identifiers and the shared catalog. Native project directories remain usable by CLIs
that support the corresponding convention. Clients outside Droide, or clients without
this MCP connection, do not automatically see the personal library.

A user can ask any connected agent to add a skill. The built-in agent imports a
project path or an attachment of the current conversation. An external CLI in chat
writes the skill folder in its own working directory (or saves the attachment there)
and imports that path in the same turn: `import` looks in the CLI working copy before
the project, and `copy_resource` writes into that copy, where the usual review at the
end of the turn applies. `droide ide call droide_skill` does the same when the CLI runs
it from its working directory. A CLI in a Droide terminal works directly in the project.
Several skills in one import need one approval; a deny rule for any of them still
refuses the request.

The existing bridge retains its **4096 UTF-8 byte request limit**. Inline external
saves allow up to 2000 characters within that total; larger skills use `import`. No larger native socket payload,
background synchronization scan, or silent credential/configuration copy was added.
For an older live CLI connection, reconnect if its cached tool catalog lacks
`droide_skill`. A protocol/tool test is not proof of every publisher client's UI.

## Storage and failure handling

Workspace writes reuse `FileRepository` mutation admission, guarded publication,
existing dirty-document protection, and synchronization hooks. Personal writes use
that repository mechanism under app-private storage. Compare-and-write checks prevent
stale forms/tool updates from replacing a newer file. Failed saves retain the open
form. Imports stage outside discovery, then publish the entire directory using the
existing move transaction. Staging is removed afterwards. If the process dies, it stays
outside the catalog; it must never be advertised as an installed skill.

One import accepts 4,000 entries and 32 MB, with at most 1,000 files per skill and
10 MB per file. The contents are held in memory while they are checked. Imports reject
traversal, absolute archive paths, duplicate file paths, invalid UTF-8 Markdown and
oversized entries. Folder imports leave symbolic links out and name them. ZIP data is materialized only as ordinary, non-executable files. Directory
imports/resource reads reject symlinks and special files, observe parent/file identities,
and recheck them before returning bytes. Private repository state and retained publication
stages are excluded from resource listing and cannot be read/imported as resources. Legacy in-project SKILL.md aliases remain
readable, but cannot expand their resource root to the whole project or become editable
managed entries. Copying a resource refuses an existing destination.

## Capability boundaries

Skills are discovered locally or contributed by installed plugins. Discovery does not install remote repositories or duplicate external-agent configuration.

## Verification

Focused host tests cover legacy discovery, plugin integrity, scoped storage, guarded
writes, resource confinement, archive rejection/cancellation, invocation flags,
version-bound continuation, built-in agent tool loading, and real MCP/CLI dispatch.
Compose workflow tests exercise narrow-screen Settings creation/conflict handling and
slash/mention selection without accidental submission. See the checkpoint validation
record for actual test results. These checks do not replace an APK build and device /
authenticated external-provider acceptance testing.


## Bundled skills

Droide ships read-only `documents`, `audio`, `image-generation`, `droide-theme-creator`,
`cinematic-realistic-video` and `remotion-motion-video` skills. They
appear in Settings, model discovery and `/skill/` or `@skill/` completion without
creating files or installing a runtime. They cannot be changed or deleted; `remove`
refuses them. Their instruction bodies load only on demand.
Project/personal/plugin sources retain precedence, including invocation flags; local
same-name overrides never fall through to a builtin to bypass a disabled flag. Deleting
an override makes the builtin available again. Builtins update with Droide.

The two video skills carry references, scripts and Remotion templates. They live as
ordinary files in `app/src/main/resources/droide/skills`, listed in `index.txt`, and are
read from the app when `load`, `read_resource` or `copy_resource` asks for them. A
`package.json` is stored as `package.json.txt` because F-Droid refuses one without a lock
file; agents see and copy the original name. Update `index.txt` when files change. Tools
such as Remotion and Chromium are not included; the skills ask before installing them. See [media tools](media-authoring.md)
for supported operations, optional runtime dependencies and provider limitations.
