# Visual themes and file icons

## Try Aurora in a workspace

1. In **Settings → Appearance**, choose **Import theme** and select the Aurora ZIP. A color theme can also be imported as a Droide JSON file. Include the artwork alongside its JSON in a ZIP.
2. Once the workspace list opens, select **Aurora** for the color theme. Look for a subtle sky image behind the editor and different Run and Save icons.
3. Under **File icons**, select **Aurora**. Expand a folder and open a CSS file. Files without an association keep their usual icons.
4. Select **Droide Dark** and **Droide defaults** to restore the original appearance. Color and file icon selections are independent.

To prepare the [example](../examples/aurora/extension), ZIP `Aurora.json`, `Aurora.icons.json` and the entire `art/` directory together. The importer also recognizes ZIPs containing these files under `.droide/themes/`. The theme and its artwork publish together in the active project. Select the imported theme when you want to apply it.

The choices live in `.droide/theme.json` under `current` and the optional `iconTheme`. Older selections with just `current` still work. If an extension is temporarily unavailable, choosing icons preserves the saved color theme. The default icons are used while a pack is missing. Select **Droide defaults** to clear that saved pack. The example assets stay in the documentation tree, outside the app.

## Authoring

The local color file contains `name`, optional `dark` (base background) and `light` (base foreground), and the existing `colors` map. Keep local color files within 32,000 bytes. Put the following optional keys under `droide` in the same file. See [Aurora.json](../examples/aurora/extension/Aurora.json) for a working example.

| Key | Values and defaults |
| --- | --- |
| `background.image` | Relative path to PNG, JPEG, WebP or GIF. Up to 2 MiB and 4096 pixels per side. |
| `background.panels` | Defaults to `editor`, `explorer`, `chat`. Also accepts `header` and `terminalTabs`. The terminal text surface stays opaque. |
| `background.opacity` and `background.fit` | Default 0.12, capped at 0.24. Choose `cover` or `contain`. |
| `background.animation` and `background.durationMs` | `none`, `fade`, `zoom`, `slide`, or `play`. The entrance lasts 100–800 ms, default 320 ms. |
| `buttons.background`, `foreground`, `border`, `pressed` | Optional overrides for `button.background`, `button.foreground`, `button.border`, `button.hoverBackground` in `colors`. Use six-digit hex for opaque colors. Button overrides also support CSS alpha last. |
| `buttons.radius` and `buttons.pressScale` | Corner radius 0–24 dp. Icon button press scale 0.88–1.0. Touch bounds stay fixed. |
| `buttons.icons` | A map of existing action names to relative icon paths. The app owns all click actions, labels, focus, disabled states and layout. |

Available action names are `menu`, `settings`, `more`, `run`, `save`, `device`, `agent`, `build`, `debug`, `tools`, `search`, `files`, `editor`, `terminal`, `git`, `web` and `extensions`. Availability depends on the panel and screen width. Navigation uses the custom glyph while retaining its own selection indicator. Permission decisions, close buttons and destructive actions keep the app's symbols.

The status bar, navigation bar and camera cutout take the color of the panel beside them: the header, the bottom navigation, the activity rail, or the panel along the bottom edge in landscape. With `header` in `background.panels`, the image continues under the status bar where it extends past the header. Status bar and navigation icons turn dark when the theme's color there is light.

For animated WebP or GIF, use `play` and list the target panel first. Only that panel plays the image, once per appearance for up to four seconds. Other panels share the still frame. Keep animated assets within 512 KiB and 1024 pixels per side. The first visible target loads the image. Low-RAM devices use a still frame of at most 512 pixels per side. Reduced motion and power saving disable theme animations, including button scaling. Leaving the active workspace stops playback.

## File icons and VS Code packages

Use `<name>.icons.json` for a local icon pack. The filename supplies its display name. Define `iconDefinitions` with local `iconPath` values. Matching checks `fileNames`, the longest matching `fileExtensions` entry, `languageIds`, then `file`. Folder icons use `folderNames` and `folderNamesExpanded` before the general `folder` and `folderExpanded` rules. A `light` block can override individual associations on light backgrounds. See [Aurora.icons.json](../examples/aurora/extension/Aurora.icons.json).

Use raster images or a simple SVG with a `viewBox` and filled `path` elements. Supported commands are M, L, H, V, C, S, Q, T and Z, including lowercase forms. Use `currentColor` for a single tinted glyph or hex fills for colored artwork. Keep each icon within 128 KiB and its JSON map within 1 MiB. Missing, unreadable and fully transparent icons fall back to the app's icons. Local packs need at least one valid association pointing to an existing image. Store the JSON files in `.droide/themes/` and the images there or under that directory. Do not use symlinks. Local discovery is bounded to 100 color themes and 16 icon packs.

For a declarative VSIX, declare `contributes.themes` and/or `contributes.iconThemes` in [package.json](../examples/aurora/extension/package.json). Paths resolve relative to each declaring JSON file, including inherited themes. Assets must stay inside the extension and pass the installed resource hashes. The importer allows up to 512 resources with an 8 MiB budget for artwork. Reinstall packages previously imported with only their color definitions so the importer can extract referenced images.

The reference implementation in VS Code revision `772b7877` separates [theme contributions](https://github.com/microsoft/vscode/blob/772b7877/src/vs/workbench/services/themes/common/themeExtensionPoints.ts), [file icons](https://github.com/microsoft/vscode/blob/772b7877/src/vs/workbench/services/themes/browser/fileIconThemeData.ts) and [font-based product icons](https://github.com/microsoft/vscode/blob/772b7877/src/vs/workbench/services/themes/browser/productIconThemeData.ts). Wallpaper, motion and action customization use Droide's optional fields. This importer does not execute extension code, fetch remote art, inject CSS, load icon fonts or implement the full SVG specification.

## Device checks before releasing

- Switch themes with unsaved text, an active terminal and a chat draft. Confirm the editor keeps the cursor and edits, the terminal keeps its session and the chat keeps the draft.
- Switch icon packs independently, reopen the workspace, then remove the pack and verify fallback. Check both orientations.
- Try reduced motion, power saving, a large Explorer directory and a corrupt image. Compare scrolling and memory with the default theme on a low-RAM phone.
