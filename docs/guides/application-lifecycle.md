# Startup, recovery and Exit

[DroideApplication](../../app/src/main/java/com/baystudio/droide/DroideApplication.kt) owns the retained workspace and shutdown sequence. Activities and Compose observers present that state; they do not independently own a replacement runtime.

## Startup

Startup admission, environment readiness, editor restoration and visible workspace readiness are separate observations. Deferring Ubuntu installation keeps editing available. A completed environment is reused; initialization must not reinstall packages on every launch.

Abnormal prior exits can defer automatic editor reopening while preserving recovery data. File loading must reject binary/NUL-bearing input before native text adoption, preserve the prior document on rejection, and ignore stale completions after the document/workspace changes. Platform callback guards cannot catch native process aborts, memory kills or every ANR.

When investigating a startup failure, record the exact APK/version, Android version, last visible stage and affected file type. Distinguish Java exceptions, native tombstones, ANRs and OS memory kills before changing editor dependencies. Do not delete recovery data as a diagnostic shortcut.

## Ubuntu setup errors

Before a new download, Droide runs one short Android shell command under PRoot that starts a second process, with a 10-second limit. Only when it freezes does a command without a second process follow. If that one runs, the kernel is at fault and the installation stops with an explanation; any other result continues. Existing environments and later launches skip this probe.

Some 4.14 kernels took the cgroup v2 freezer backport without its follow-up, Linux commit `05b289263772`: `ptrace_stop()` then never leaves the frozen state and `clone()` restarts forever. Other 4.14 kernels clear the ptrace event message and freeze the same way. The version number does not identify either defect, so Droide tests the behavior.

When the health check fails, its error names the exit code or the time without an answer, the last step and the kernel. Without a step, Ubuntu stopped before its first check:

| Error | Meaning |
|---|---|
| `no answer after 30.0 s` | Ubuntu froze; Droide ended its processes |
| `exit code 182` without a step | PRoot could not map the first Ubuntu program |
| `exit code 1, step dpkg` | That check ran and did not pass |

## Explicit Exit

Exit closes new-work admission, starts independent shutdown owners, waits for admitted saves, checkpoints editor/chat drafts, then stops owned runtimes, transfers, notifications and CPU leases. A verified checkpoint can be reused when its exact content/version still matches; new native edits require another durable checkpoint. Recovery that has not loaded must remain preserved.

Successful shutdown immediately finishes/removes the task and terminates the Droide process. There is no mandatory wait or animation delay. [ApplicationExitDeadline](../../app/src/main/java/com/baystudio/droide/core/ApplicationExitDeadline.kt) independently enforces a **5-second** limit, including when Main or a cleanup owner stalls. At 2.5 seconds, a pending stage reports its progress and continues running. Retry joins the pending operation and keeps the original deadline. Android task/service closure is requested separately so blocked IPC cannot prevent the process deadline.

Forced termination is not a successful-save receipt. If the deadline wins, only already persisted work is guaranteed available; a late in-memory edit may not have reached recovery storage. Startup recovery must retain and inspect existing data rather than report unfinished shutdown as complete. Tests cover the deadline independently from successful preservation and owned-process cleanup.

## Control scopes

| Control | Scope |
| --- | --- |
| Navigate or collapse a panel | Change presentation; retain the session |
| Interrupt terminal foreground work | Send the supported interrupt to that owned session |
| Stop agent/task | Cancel and settle that task's owned operations |
| Close terminal tab | Retire the selected terminal owner; preserve/report uncertain cleanup |
| Stop detached job | Stop the explicitly selected background owner |
| Exit | Close application admission and all captured application owners |

Never infer cleanup from an empty screen, a missing prompt, an elapsed timer or a reused PID. Keep exact ownership and cleanup receipts. A timed-out operation must not be blindly replayed on restart.

See [testing](../TESTING.md) for host/device boundaries and [workbench actions](workbench-actions.md) for shared command admission.
