# Startup profile

Android compiles an app's code in the background, usually while the phone charges and is idle. Until then a freshly installed or updated app runs mostly interpreted. A startup profile names the code worth compiling first.

## How it reaches the phone

| Android | Path in the APK | When the code is compiled |
| --- | --- | --- |
| 15 and later | `assets/art-profile/baseline.prof` | While the APK is installed or updated |
| 10 to 14 | `assets/dexopt/baseline.prof` | Written at the first start, compiled in the background |

The Android build tools produce both formats from the same rules. The `embedStartupProfile` task only copies the newer format to the path that Android 15 reads. Android ignores a profile it cannot use and installs the app as before. `tools/verify_source_release.py` stops a release build when the profile is missing or has another format.

The embedded path is part of the [Android Runtime source](https://android.googlesource.com/platform/art/+/refs/heads/android15-release/artd/artd.cc) and is not described in the public developer guide. Test it on a device after a change to the Android build tools.

## Rules

`app/src/main/baseline-prof.txt` lists methods and classes of Droide and of libraries that bring no rules of their own. R8 translates the names during a release build. A rule whose code no longer exists has no effect, so an outdated list is slower but never wrong.

More rules are not better: every compiled method takes storage on the phone. The list therefore holds what startup, the workbench and a streamed chat answer used, and leaves out code that ran only occasionally.

## Record and measure again

Use a disposable Android 14 or later emulator with root access.

1. Build a release APK with `isMinifyEnabled` and `isShrinkResources` set to `false` in a separate copy of the source, and sign it with a test key.
2. Install it, then run `pm compile -f -m verify com.baystudio.droide`. Start it several times, open the main tabs and settings, and let a test provider stream a long answer.
3. Run `pm dump-profiles --dump-classes-and-methods com.baystudio.droide`. Take the rules marked `H` or `S` and the listed classes. Leave out code covered by library rules and generated names such as `$$ExternalSynthetic`.
4. Compare the CPU time of the same walk before and after the change, and check `dumpsys package com.baystudio.droide` for `status=speed-profile`.
