# Browser automation

The on-device browser separates bounded DOM observation/preparation from Android input dispatch. Readiness, document identity, permission and cancellation remain checked across both stages.

## Tabs and viewport

The agent starts in its own tab at 1280 × 800 CSS pixels. The Web tab and HTML preview use the device layout. The two tabs keep separate documents, history and form state within the Android WebView profile. A site can recognize the same signed-in account in both tabs.

Use `browser(operation="viewport", mode="mobile")` for a 390 × 844 viewport, or supply integer `width` and `height` for a custom size. The preview scales the complete page viewport to fit the pane. Reads and screenshots report its measured width and height in CSS pixels. Screenshots wait for a rendered frame after resizing.

When viewing the agent’s desktop tab, pinch anywhere in the preview to zoom and drag to pan. Double-tap to enlarge a point or return to fit. The agent keeps its desktop viewport and can continue working while you look around. For single-touch zoom controls, open **Browser actions**. Choose **Interact with page** to send touches to the site, then **Return to preview** to resume viewing.

Changing size keeps the current document and form entries. A site that chooses its layout on the server receives the selected browser identity on the next navigation. If the viewport result returns `reload_for_site_version`, open the intended URL again when it is safe to leave the current page. WebView providers that support User-Agent Client Hints also receive the selected platform and mobile flag.

To use a page that the user already opened, request `request_user_tab` only when asked. After the user approves, pass `tab="user"` for those calls. Ordinary calls still target the agent tab. The user can switch previews and end the handoff in the existing Browser actions menu. Stopping or changing the chat also ends access.

## Supported interaction

### External CLI chat over ACP

Local Ubuntu CLI adapters that use the MCP servers supplied by ACP can call `droide_browser` on Droide's existing IDE server. Open or reconnect the CLI chat so the adapter loads its tool catalog. Ask it to open a page in Droide, read the visible DOM, find a control and interact with its returned reference. For example, in Build mode ask it to “open my local preview, enter Sample in the search field and tell me which results are visible.” Use `start_line`, `element_start` and the returned offsets for long pages.

The default target is the agent tab. If you ask to use your Web tab, the CLI must request the handoff in Droide. Site approvals and input checks use the built-in controls. Plan mode permits observation. Form input needs Build mode. The CLI can call the browser only while it is answering a prompt. Choosing **Allow for session** lets the same chat continue on that site in your next prompt. Stopping the chat, switching conversations, changing the confirmed CLI mode or disconnecting the adapter ends its grants and tab handoff. **End access** in Browser actions lets you take back your Web tab at any time.

The ACP tool returns text and DOM element references. `screenshot` returns the current visible browser viewport as an MCP image, from the agent tab or, after the handoff, from your Web tab (`tab="user"`). Droide applies its browser output consent checks, brings the tab into view if needed and waits for its rendered frame. The image is a JPEG scaled to fit one MCP response of at most 64,000 bytes, so small text can be less sharp than the built-in agent's PNG. Full-page captures and console output use the built-in agent. The separate-device ADB transport and commands typed directly in a terminal use their existing tool catalogs.

### DOM actions

- Click, check, key, hover, swipe and drag validate a visible, enabled, unobstructed target. Pointer targets must settle before dispatch; small SVG controls use prepared coordinates rather than relying on an HTML-only click method.
- Reads report each returned control’s pointer state in the current viewport. For covered targets, actions try reachable points and can center a target under a sticky header. A blocking dialog or fixed banner can return a short list of reachable controls. A full-screen layer can be handled without scrolling the page behind it. The agent can use these references to handle the dialog when authorized.
- Input is dispatched once. Cancellation ends a partial gesture with CANCEL; an uncertain action is not replayed. Below-slop swipes/drags are rejected to prevent accidental clicks.
- `type` validates field kind, readonly/disabled state, limits, normalization, options and the retained value, including after focus. With `target` it replaces the whole value; empty text clears a field. `submit=true` dispatches Enter; it does not establish website acceptance.
- To change part of a field, pass the exact current text in `select` and its replacement in `text`, as in a file edit. Empty text deletes the selection. Text that occurs more than once is refused until you include more of its surroundings. `at` places new text at the `start`, `end` or `caret` instead.
- `type` and `key` without a target continue in the focused field with real key events, including a field inside a frame. Text outside the basic keyboard, several lines or more than 200 characters is entered in one step. Typing never presses a focused button.
- Rich editors receive the selection, the text and their own input events in that order, so editors that keep a separate document stay in step. If an editor keeps its old text, the result is a failure with the current text.
- `key` accepts navigation keys, single characters and combinations, with `repeat` for up to 100 presses. A field that was not in use starts with the caret at its end.
- `click`, `double_click`, `hold`, `type` and `key` report the focused field: its length, the caret and up to 200 characters on each side. Password, payment and one-time-code fields are reported as private without their text.
- Pointer actions and `scroll` accept `x` and `y` in CSS pixels of the visible viewport when no element fits, for example on a canvas or map. When an element is also given, the point must be on it. Screenshots report that size as `visible_css_width` and `visible_css_height`.
- `swipe` and `scroll` accept `delta_x` and `delta_y`. An exact swipe rests before the finger lifts, so the page does not keep gliding, and the result reports how far the pane scrolled. `drag` accepts `hold_ms` for lists that reorder after a long press. `hold` lasts up to 10 seconds.
- `check` requests a state without toggling an already-correct control. Scroll supports containers and both axes. `wait_for` has a bounded timeout.
- Snapshot references belong to actual nodes and a document namespace. Replaced nodes or documents invalidate old references. Snapshots omit text/password/file input values and declare frame/closed-shadow coverage limits. `type` refuses password and file inputs; files go through `upload`.

### File uploads

When you tap a page's upload control, such as **Select files**, Droide opens Android's file picker in that tab. The picker follows the page's accepted file types when Android recognizes them. A single-file input receives one file. Folder pickers are not supported. Picker apps must return shared content; a `file://` path into Droide's private storage is refused.

The agent sends files with `browser(operation="upload", target=…, files=[…])`. `target` is the visible control that opens the page's file picker. `files` holds up to 10 workspace-relative paths, or a chat attachment path from the current conversation, each at most 4 GiB. Upload requires Build mode. Every upload asks you first and names each file, its size and the site; it has no session allowance. After approval, Droide taps the control once and answers the picker it opens with those files. The page receives a private read-only grant, never a workspace path. Secrets, internal state such as `.git` and `.droide`, dependency folders and symbolic links cannot be uploaded. If a file changes after you approve it, the upload is refused. A click from any other action that opens a file picker is cancelled, and the result suggests `upload`. External CLIs use the same operation through `droide_browser`.

A pending JavaScript dialog is reported before waiting for page presentation. Actions that need coordinates still require the current visible, laid-out view. Navigation callbacks update the address model without overwriting an address the user is editing.

## Permission ownership

Allow once covers one action. Site-session consent is held in memory and bound to the agent session, permission scope, exact scheme/host/port and capture contract. A new origin needs its own grant. Concrete Deny rules remain authoritative before dispatch and publication; ordinary web fetches do not inherit browser grants.

Screenshots/console output retain document-bound publication consent. Dialog authority follows the requesting origin. Revocation applies to the original grant object; a later grant cannot revive an in-flight operation that lost authority. Stop, session replacement and owner retirement remove their stored grants.

## Video feeds and downloads

Enter a hostname or a full HTTPS address in the Web tab. Android follows site redirects and loads the page independently of agent DOM reads. The agent observes the resulting document in its selected tab. A read identifies video and audio elements and reports playback readiness, paused state and media errors. On a vertical feed, scroll down without a target to move the scrollable panel under the middle of the viewport. Check the returned offset. For a gesture-driven player, use a swipe on a visible target.

A download link opens a native confirmation in the originating tab. The filename, source host and available size identify the file. **Download** saves it to Android Downloads. A cancelled or interrupted transfer discards its partial file. Public HTTPS downloads follow validated redirects. Same-origin downloads can use the signed-in WebView session. The destination CDN receives its signed URL. Inline data and same-origin generated blob files can also be saved when the WebView offers them. The agent can report `download_waiting_for_user` and direct the user to that tab.

## Source map

| Owner | Responsibility |
| --- | --- |
| `AgentBrowserDom`, `AgentBrowserSnapshot` | Bounded discovery, references and coverage |
| `AgentBrowserInteraction`, `AgentBrowserActions` | Validation, preparation and single dispatch |
| `AgentBrowserText` | Caret, selection, text entry and field reports |
| `AgentBrowserNativeInput` | Android pointer/key transport with caller guards |
| `BrowserActionOptions` | Invocation-local options |
| `BrowserSiteSession`, `ApprovalManager`, `AgentTools` | Grants, revocation and policy/publication checks |
| `BrowserFileChooser`, `BrowserUploadFiles` | Page file pickers, upload review and read-only file grants |
| `BrowserScreenshotPreview`, `AcpBrowserScreenshot` | MCP image results for ACP screenshots |

`tools/verify_browser_actions.py` executes production DOM generators in local Chromium fixtures. `tools/verify_agent_web_browser.py` checks bounded DOM/privacy behavior with mocked geometry. Neither proves Android WebView input/IME behavior. Keep physical-device checks for zoom/density, tiny controls, nested scrolling, renderer loss and Exit during gestures.

Frame/closed-shadow control, uploads without your approval and approval of device downloads must not be assumed from built-in browser availability.
