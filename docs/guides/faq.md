# Before installing Droide

## Does Droide need root?

Droide runs on an unrooted Android device. Its optional Ubuntu environment runs through PRoot under the app's Android user ID. [Droide architecture](../ARCHITECTURE.md#application-and-workbench)

## Which Android versions and devices are supported?

Droide requires Android 10 or newer and supports phone and tablet layouts. Running Ubuntu requires an ARM64 Android process. [Getting started](../../README.md#get-started) · [Linux execution and toolchains](../ARCHITECTURE.md#linux-execution-and-toolchains)

## Do I need an AI provider?

Editing, the terminal, and Git work without an AI provider. If you choose to use AI features, the provider or external agent may require an account or API key. [Getting started](../../README.md#get-started) · [External CLI integration](external-agents.md)

## What gets downloaded?

First, download the APK from an official release channel. When you approve Ubuntu setup, Droide downloads about 30 MB from Canonical. Language servers and toolchains are installed separately on demand. [Getting started](../../README.md#get-started) · [Language support and optional tools](language-support.md)

## How is Droide licensed?

Droide's own source code and original project material are licensed under LGPL-3.0-only unless a file or directory specifies otherwise. Bundled components have their own licenses and attribution. [License scope](../../LICENSE_SCOPE.md) · [Third-party notices](../../app/src/main/assets/legal/THIRD_PARTY_NOTICES.md)

## Is Droide available on F-Droid?

F-Droid packaging has been requested and depends on the F-Droid project's review. Download the official APK from GitHub Releases in the meantime. [F-Droid packaging request](https://gitlab.com/fdroid/rfp/-/work_items/4776) · [Official APK releases](https://github.com/baystudio-dev/Droide/releases/latest)
