<p align="center">
  <a href="https://droide.rekacipta.biz.id">
    <img src="docs/branding/droide-logo.svg" alt="Droide logo" width="176" height="176">
  </a>
</p>

<h1 align="center">Droide</h1>

<p align="center">
  <strong>An Android IDE for phones and tablets.</strong><br>
  Code editor · Linux terminal · Git · AI tools
</p>

<p align="center">
  <a href="https://github.com/baystudio-dev/Droide/releases/latest"><img src="https://img.shields.io/github/v/release/baystudio-dev/Droide?style=flat-square&amp;label=release&amp;color=076BFD" alt="Latest release"></a>
  <a href="https://github.com/baystudio-dev/Droide/releases"><img src="https://img.shields.io/github/downloads/baystudio-dev/Droide/total?style=flat-square&amp;label=downloads&amp;color=076BFD" alt="Total GitHub release downloads"></a>
  <a href="#get-started"><img src="https://img.shields.io/badge/Android-10%2B-3DDC84?style=flat-square" alt="Android 10 or newer"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-LGPL--3.0--only-555555?style=flat-square" alt="License: LGPL-3.0-only"></a>
  <a href="https://github.com/baystudio-dev/Droide/stargazers"><img src="https://img.shields.io/github/stars/baystudio-dev/Droide?style=flat-square&amp;label=stars&amp;color=076BFD" alt="GitHub stars"></a>
</p>

<p align="center">
  <a href="https://droide.rekacipta.biz.id/"><strong>Official website &amp; download</strong></a> ·
  <a href="https://github.com/baystudio-dev/Droide/releases/latest">Latest release</a> ·
  <a href="docs/README.md">Documentation</a> ·
  <a href="https://github.com/baystudio-dev/Droide/discussions">Discussions</a> ·
  <a href="https://github.com/baystudio-dev/Droide/issues">Report a bug</a>
</p>

<p align="center">
  <a href="fastlane/metadata/android/en-US/images/phoneScreenshots/02-landscape.jpg">
    <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/02-landscape.jpg" alt="Droide landscape workspace with Explorer, editor tabs and terminal panels" width="100%">
  </a><br>
  <sub>Landscape workspace with Explorer, editor tabs and terminal panels.</sub>
</p>

**Droide** is a native Android development environment. It combines code editing, a Linux terminal, Git, build tools, an integrated browser and optional AI agents. Portrait and landscape layouts support phones, tablets and external keyboards.

<p align="center">
  <strong>Star it if you use it.</strong> Droide is free and open source. If it helps you code on Android, a star helps more developers find it.<br>
  <a href="https://github.com/baystudio-dev/Droide/stargazers"><img src="https://img.shields.io/github/stars/baystudio-dev/Droide?style=social" alt="Star baystudio-dev/Droide on GitHub"></a>
</p>

## Features

- **Editor.** Multi-tab editing, syntax highlighting, project search, recovery drafts and on-demand language servers.
- **Terminal.** A persistent Ubuntu environment with interactive PTY sessions, SSH and command-line tools.
- **Run, build and debug.** Run the active file, build a project, inspect output and use language-specific debugging tools.
- **AI integrations.** Optional built-in and external agents, configurable providers, MCP servers, skills and document, audio and image tools.
- **File access.** Project import/export, optional Android shared-storage access for terminal and agents, and saved projects visible through Android Files.
- **Adaptive workspace.** Portrait and landscape layouts with adjustable editor, sidebar, terminal and agent panels.

## Screenshots

<p align="center">
  <a href="fastlane/metadata/android/en-US/images/phoneScreenshots/01-editor.jpg"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/01-editor.jpg" alt="Multi-tab code editor on a phone" width="31%"></a>
  <a href="fastlane/metadata/android/en-US/images/phoneScreenshots/05-agent.jpg"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/05-agent.jpg" alt="AI agent chat and development activity" width="31%"></a>
  <a href="fastlane/metadata/android/en-US/images/phoneScreenshots/06-shared-files.jpg"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/06-shared-files.jpg" alt="Ubuntu terminal accessing Android shared files" width="31%"></a><br>
  <sub>Code editor · AI workspace · Shared files</sub>
</p>

Select a screenshot to view it at full size.

<details>
<summary>Explorer and terminal screenshots</summary>

<p align="center">
  <a href="fastlane/metadata/android/en-US/images/phoneScreenshots/03-explorer.jpg"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/03-explorer.jpg" alt="Project Explorer and file management" width="45%"></a>
  <a href="fastlane/metadata/android/en-US/images/phoneScreenshots/04-terminal.jpg"><img src="fastlane/metadata/android/en-US/images/phoneScreenshots/04-terminal.jpg" alt="Interactive Ubuntu terminal" width="45%"></a>
</p>

</details>

## Get started

1. **Install Droide.** Download the latest production APK from [GitHub Releases](https://github.com/baystudio-dev/Droide/releases/latest) or the [official website](https://droide.rekacipta.biz.id/). Android 10 or newer is required; the Ubuntu environment requires ARM64.
2. **Open a project.** Create or import a project. Choose **Install environment** when you need Linux tools, or **Not now** to start editing without setup.
3. **Configure development tools.** Install language services and toolchains on demand. Configure an AI provider or external agent if needed.

The first Ubuntu download is approximately 30 MB and comes from Canonical after your approval. Completed installations and installed packages are reused across launches and updates. Compiler SDKs are installed separately when needed.

For Android storage, see the [shared-file and Android Files guide](docs/releases/1.02.md#changes). Shared-file access requires Android 11 or newer and an explicit permission grant. Android 10 supports the file picker and export workflows.

Install the latest official APK over your existing GitHub build to keep your projects and app data. The release page includes the signing certificate and APK checksum. [1.03.22 release notes](https://github.com/baystudio-dev/Droide/releases/tag/v1.03.22) · [Upgrade guidance](docs/releases/1.03.22.md#download-and-upgrade)

F-Droid packaging has been [requested](https://gitlab.com/fdroid/rfp/-/work_items/4776); the request is still open. Availability depends on F-Droid's independent build and review process.

## Documentation and development

| Guide | Contents |
| --- | --- |
| [Documentation](docs/README.md) | Workbench guides, integrations and project structure |
| [Build from source](docs/distribution/fdroid.md) | Required tools, source export and the release build procedure |
| [Architecture](docs/ARCHITECTURE.md) | Application structure and ownership boundaries |
| [Testing](docs/TESTING.md) | Regression tests, dependency checks and verification scope |
| [Droide 1.03.22 release notes](https://github.com/baystudio-dev/Droide/releases/tag/v1.03.22) | Changes, APK download and verification for the current release |
| [Droide 1.03.21 release notes](docs/releases/1.03.21.md) | Questions from CLI agents, large files in chat and theme code colors |
| [Droide 1.03.20 release notes](docs/releases/1.03.20.md) | Code colors, agent typing in web pages and CLI folders |
| [Droide 1.03.19 release notes](docs/releases/1.03.19.md) | Agent tools, Luau, editor colors and deleted folders |
| [Droide 1.03.18 release notes](docs/releases/1.03.18.md) | Ubuntu setup on Android 11, safer hard links and a better built-in agent |
| [Droide 1.03.17 release notes](docs/releases/1.03.17.md) | OpenRouter Free and browser screenshots for ACP |
| [Droide 1.03.16 release notes](docs/releases/1.03.16.md) | Ubuntu DNS recovery and more room in portrait |
| [Droide 1.03.15 release notes](docs/releases/1.03.15.md) | Workspace upgrades, path suggestions, @ mentions and agent-managed themes |
| [Droide 1.03.14 release notes](docs/releases/1.03.14.md) | Browser uploads, ACP screenshots and theme import |
| [Droide 1.03.13 release notes](docs/releases/1.03.13.md) | Visual themes, file icons and CSS highlighting |
| [Droide 1.03.12 release notes](docs/releases/1.03.12.md) | Agent chat, Indonesian interface and desktop browser control |
| [Droide 1.03.11 release notes](docs/releases/1.03.11.md) | Android documents, project changes and live sessions |
| [Droide 1.03.10 release notes](docs/releases/1.03.10.md) | Screen capture and the coding keyboard |
| [Droide 1.03.9 release notes](docs/releases/1.03.9.md) | Terminal text composition and coding keyboard preferences |
| [Droide 1.03.8 release notes](docs/releases/1.03.8.md) | Terminal layout, project storage and ACP chat |
| [Droide 1.03.7 release notes](docs/releases/1.03.7.md) | Browser access for external CLI chat and Explorer refresh |
| [Droide 1.03.6 release notes](docs/releases/1.03.6.md) | Workspace synchronization and upgrade guidance |
| [Droide 1.03.5 release notes](docs/releases/1.03.5.md) | 9Router LAN, donations and upgrade guidance |
| [Droide 1.03.4 release notes](docs/releases/1.03.4.md) | Changes and upgrade guidance for version 1.03.4 |
| [Droide 1.03.3 release notes](docs/releases/1.03.3.md) | Changes and upgrade guidance for version 1.03.3 |

This repository contains the complete source distribution for the GitHub release and the [F-Droid packaging recipe](tools/fdroid/com.baystudio.droide.yml). Application and native components build from corresponding source with locked, checksum-verified dependencies. Version metadata is defined in `app/build.gradle.kts`.

Follow the source build procedure using `tools/build_fdroid_candidate.py` with `--device-storage` to retain the release's shared-file capability. This export excludes prebuilt runtime libraries, compiler bundles, root filesystem images, Gradle wrapper binaries and private signing material. The regular binary-backed build instructions do not apply to this source distribution.

## Contributing and feedback

See [CONTRIBUTING.md](CONTRIBUTING.md) for the development workflow and review guidance. Include relevant tests with code changes, and retain dependency verification and original license notices.

Use the [issue tracker](https://github.com/baystudio-dev/Droide/issues) for bugs and feature requests. Include your Droide version, Android version and steps to reproduce the problem. Remove credentials and private project content from attachments. New contributors can start with [good first issues](https://github.com/baystudio-dev/Droide/labels/good%20first%20issue).

## Community

- **[GitHub Discussions](https://github.com/baystudio-dev/Droide/discussions)** for questions, ideas, show-and-tell and feedback that does not need an issue.
- **[Issues](https://github.com/baystudio-dev/Droide/issues)** for bug reports and concrete feature requests.
- **[Bluesky](https://bsky.app/profile/droideapp.bsky.social)** for release news and development updates.

## Acknowledgments

Droide's code editor is built with [Sora Editor](https://github.com/Rosemoe/sora-editor), an Android code editor library. Thanks to Rosemoe and the Sora Editor contributors.

## Buy us some pizza and coffee

Droide is free and open source. If Droide helps you code on Android, consider supporting its development and maintenance with a voluntary donation. Every contribution is appreciated!

[Support the Droide Development Fund](https://droide.rekacipta.biz.id/fund/)

## License and services

Droide-owned code is **LGPL-3.0-only**. See [LICENSE](LICENSE), [COPYING](COPYING), [COPYING.LESSER](COPYING.LESSER), [license scope](LICENSE_SCOPE.md) and [release obligations](RELEASE_AND_COMPLIANCE.md). Third-party components retain their own licenses; corresponding source, provenance and [notices](app/src/main/assets/legal/THIRD_PARTY_NOTICES.md) are included.

AI services and external executables are optional. Providers may require accounts, API keys or payment. Downloaded tools require installation approval and are outside F-Droid's review. Service integrations and third-party marks are disclosed in the packaging metadata and legal notices.

<p align="center">
  Made by <strong>BayStudio</strong> · Engineering by <strong>BayZov</strong>
</p>
