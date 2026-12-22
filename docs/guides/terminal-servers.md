# Ports & servers in Ubuntu

Open **Terminal > Commands > Ports & servers**. In Indonesian, open **Terminal > Perintah > Port & server**. The entry is part of the existing Ubuntu command dialog. The regular terminal header and input area keep their size.

## Check connectivity first

Connect the phone and a second device to the same trusted Wi-Fi. Select **Test Wi-Fi connection** on the phone and scan the QR on the other device. Keep the test open. A successful request displays `Droide OK` on the client. The phone confirms receipt of a request from another address. This verifies a path to that test listener at that moment. It does not authenticate the client or prove that a different port will be reachable.

The test lasts up to two minutes and uses a random path on a temporary TCP port. It only answers the exact test GET with a constant response. It reads no project files. Returning from the test, dismissing the dialog, or losing the network cancels the listener and its clients.

| Observation | Action |
| --- | --- |
| The other phone refused `127.0.0.1` | Each device has its own loopback. Use the host phone's Wi-Fi address and the service port. |
| `Errno 99` or `EADDRNOTAVAIL` | The requested address was unavailable for binding. Check the address displayed on the host. An example IP, the router address or the public IP is usually wrong. |
| Port already occupied | Use a different port or stop your own server at its source. |
| Both devices share a public IP but cannot connect | Check the subnet, guest mode, client isolation, VPN, firewall and Android local network permissions. |
| The panel has no Wi-Fi address | The default network needs a single private Wi-Fi IPv4 address. A cellular connection, VPN, ambiguous link, IPv6-only LAN or tethering interface on the hotspot host is outside this version's sharing policy. |
| The phone can connect but a browser rejects the app | Check HTTP vs HTTPS, allowed hosts, authentication, certificate names and the server's own origin rules. |

## Existing server

The panel reads up to 16,384 characters of already-retained output on demand. It suggests up to six recent port numbers. Tap one or enter a port to run a short TCP check of this phone. Hints carry no process authority. Droide discards URL paths, credentials, queries and shell arguments. It never scans the LAN or consults the system process table.

If a listener already answers on the Wi-Fi address, use **Copy** or **QR code** and confirm from a second device. TCP success alone cannot identify the program. A service bound to all interfaces may already be reachable on other networks. Stop it in its original terminal to end that exposure. An existing loopback-only service can be restarted under the managed launcher with the appropriate host and port options. Droide will not signal an unknown PID, inject a command into the shell or forward an arbitrary loopback port.

## Managed server

1. Save your changes. Choose **Start managed server**. Check the displayed workspace folder. A fresh Ubuntu process starts there with the workspace toolchain and its own environment. Interactive shell exports and later `cd` changes are separate. From `.bashrc` and the login profile, only `PATH` and toolchain variables such as `JAVA_HOME` or `VIRTUAL_ENV` are loaded. Set other variables in the command, for example `set -a; . ./.env; set +a; exec node server.js`. Shared phone storage such as `/sdcard` is available as in the terminal, under the same **Access shared files** setting.
2. Select or type a trusted command. Use the supplied `$HOST` and `$PORT` variables. A server that binds to `0.0.0.0`, or to no host at all, is refused on this port and the panel says so. See [Bind to the managed address](#bind-to-the-managed-address). Keep the command in the foreground. Use a separate Ubuntu tab for each server.
3. Set the port between 1024 and 65535. The HTTPS checkbox describes the link scheme. Configure TLS in the application itself. Click **Start** and check the local URL. Slow builds can be checked again manually. Input stays open, so watch modes that end on a closed stdin keep running.
4. To share, select **Share on Wi-Fi**, review the displayed address, then confirm. Any peer on that subnet can reach the service subject to network and application controls. The TCP relay adds no authentication or encryption. The server sees every Wi-Fi visitor as `127.0.0.1`. Review admin pages, debug consoles and rate limits that trust localhost before sharing. Open the Wi-Fi link on another device. On the host phone use the local URL. A server that briefly refuses connections while reloading drops those clients and stays shared.
5. **Stop sharing** closes the relay and existing streams. **Stop** closes the managed process as well. It sends Ctrl+C first and waits up to five seconds, so a server can save its data. Whatever is still running after that is ended. **Restart** and closing the tab do the same. **Exit** has a five-second limit for the whole app and ends servers at once, so stop a server that needs to save first. **Restart** starts a fresh local instance after cleanup. Sharing requires a new confirmation. **Server log** provides an on-demand snapshot of recent output. Avoid putting secrets in commands or logs.

### Bind to the managed address

A command that works in the terminal may need its address changed here. The terminal itself has no such limit: a server typed there can bind to any address, including `0.0.0.0`.

| Server | Managed command |
| --- | --- |
| Vite | `npm run dev -- --host "$HOST" --port "$PORT" --strictPort` |
| Next.js | `npm run dev -- -H "$HOST" -p "$PORT"` |
| Django | `python3 manage.py runserver "$HOST:$PORT"`, with `os.environ.get("HOST")` in `ALLOWED_HOSTS` |
| Flask | `python3 -m flask run -h "$HOST" -p "$PORT"` |
| Uvicorn | `python3 -m uvicorn main:app --host "$HOST" --port "$PORT"` |
| PHP | `php -S "$HOST:$PORT"` |
| Redis | `redis-server --bind "$HOST" --port "$PORT"` |
| Express | In the code, `app.listen(process.env.PORT, process.env.HOST)`. Without a host, Node opens every address. |

The command runs without a terminal. There are no colors, no key shortcuts such as `r` or `q`, and no prompt to answer. `PYTHONUNBUFFERED=1` is set so that Python `print()` output reaches the server log immediately.

A running managed server does not block folder export, file export, saving, Git or shared storage. As with a command typed in the terminal, pause writes to the exported folder during capture. Starting a managed server while a folder export is running is refused; start it again once the export finishes.

For a simple Python test, create a `public` folder in the displayed workspace and put a test `index.html` inside it. Choose **Python** and start. Python and PHP presets require a real `public` directory. Check for symlinks and private files inside it. Python's simple HTTP server can list directories and follow symlinks. Keep project metadata, keys, backups, configuration files and user data outside served directories. Use a production server for production workloads.

For Vite and Next.js the example expects an existing project with a matching `npm run dev` script. The FastAPI example expects `main:app` and Uvicorn. Other servers can consume the same environment variables. Presets are editable and never install packages automatically.

## Manage servers with an agent

Use the bundled [skill](agent-skills.md) from the chat composer. For a first test with a saved, reviewed static site, try this prompt.

> @skill/droide-server Jalankan isi folder public di port 8889, periksa halaman utamanya di HP ini, lalu minta izin untuk berbagi lewat Wi-Fi. Jangan buka akses internet.

The built-in agent discovers `server` through `tool_search`. External agents connected to the Droide IDE bridge use `droide_server` and `droide_skill`. Reconnect an older client if it cached the previous tool list. Inside a Droide Ubuntu terminal, the same calls work with the workspace CLI even without MCP configuration.

```sh
droide ide call droide_skill '{"operation":"load","name":"droide-server"}'
droide ide call droide_server '{"operation":"list"}'
droide ide call droide_server '{"operation":"start","port":8889,"command":"test ! -L public && cd -- public && exec python3 -I -u -m http.server \"$PORT\" --bind \"$HOST\""}'
```

Use the exact `server_id` from the response for subsequent requests. Start returns a new identity, even when reusing the same tab and port. Check the saved project first. CLI working copies and unsaved buffers may differ from the files the server reads.

| Operation | Arguments and result |
| --- | --- |
| `list` | Returns the open Ubuntu tabs of this project with their IDs, selection and managed server state. It starts no processes. |
| `start` | Supply `command` and a port from 1024 through 65535. Choose an idle `tab_id` or use the selected tab. Set `https` only for an origin already serving TLS. |
| `status` | Returns the latest known state for `server_id`. A starting server may still fail. |
| `check` | Use `server_id` to refresh TCP readiness or `port` alone to check a manual listener on this phone. Verify the application response separately. |
| `logs` | Requires one-time approval. Sends up to 4,096 recent characters. Common secrets are masked, but arbitrary program output may still contain sensitive data. |
| `restart`, `stop` | Restart runs the reviewed command again, with a new ID and loopback address. Stop closes the managed origin and LAN clients. Neither acts on an arbitrary PID. |
| `share`, `unshare` | Share asks once for the current Wi-Fi address and service. Unshare closes relay connections and keeps the local server running. |
| `tunnel` | Returns a Cloudflare command. To request an SSH command instead, pass both `ssh_destination` and `remote_port`. This action runs neither command. |

Use Build mode in native chat and Edit mode in ACP for execution, checks and sharing. Plan and review modes can inspect state. Normal workspace read and shell rules apply. Start and restart follow the same shell, external path and dynamic command rules as `run_command`, combined in one approval. `$HOST` and `$PORT` add no approval of their own. Unsaved agent edits must be saved first, as for `run_command`. Confirm Wi-Fi sharing and log access separately for every request. A stopped chat cancels pending approvals. An already launched server belongs to its terminal tab and can continue after the agent finishes. To stop it, use `stop` or the terminal panel. After an interrupted call, use `list` before retrying. An independently launched tunnel has its own process and must be stopped separately.

## Optional tunnels

Open **Public tunnel** on a running managed server. The recipes use the local origin. Wi-Fi sharing can stay off. The panel never downloads, installs, authenticates or starts a tunnel on its own. Review the command and run it in another Ubuntu tab. End that tunnel with Ctrl+C in that tab before stopping or restarting the origin. Update the command after each restart.

- **Cloudflare** supplies [Linux ARM64 packages](https://developers.cloudflare.com/tunnel/downloads/). A [Quick Tunnel](https://developers.cloudflare.com/tunnel/get-started/quick-tunnels/) returns a temporary public URL. Anyone with that URL can reach its origin. Use a named tunnel, authentication and appropriate access rules for durable deployment. Quick Tunnels have service limits, including no server-sent events support.
- **SSH** can be installed with `droide pkg install cli.ssh`. Supply a VPS account and DNS hostname or IPv4 address. Verify the server fingerprint. The command requests remote loopback using [ssh -R](https://man.openbsd.org/ssh#R) with `ExitOnForwardFailure`. Check the actual bind on the VPS and [GatewayPorts](https://man.openbsd.org/sshd_config#GatewayPorts). A server policy can force a wildcard bind. Use a secured reverse proxy on the VPS for public HTTPS. The local app cannot revoke a tunnel run independently in a shell.

## Implementation boundaries

| Component | Responsibility and lifetime |
| --- | --- |
| `TerminalPortsDialog`, `TerminalPorts` | Read a bounded terminal snapshot only while requested. TCP checks dial literal addresses with a short timeout and no proxy. The existing `droide process port` loopback bind check keeps its own semantics. |
| `ServerAccess`, `ServerToolOperations` | Bind to a live Ubuntu tab of this workspace and the exact managed run. Native, ACP and CLI requests use one controller, live policy checks and the same in-app approval queue. |
| `TerminalServers` | Lazily owned by the Ubuntu tab. A foreground session acknowledgement precedes launch. The existing `LocalLinuxProcessHost` supervises the process, workspace identity, writer admission and Exit cleanup. A blocking process wait and bounded startup checks avoid periodic process scans. At most 8,192 log characters stay in memory. |
| `ServerWifi` | Observe Android's default network during panel use or sharing. Bind consent to network handle, interface, IPv4 address and prefix. Drop access on loss, blocking, VPN or network change. No SSID, location or internet validation is required. |
| `LanForwarder` | One selector per listener, up to 32 connections, bounded 8 KiB buffers per direction, four-second handshake and five-minute stream inactivity bounds. Forward TCP in both directions with backpressure and half-close handling. A port change, domain rewrite, TLS termination or UDP relay is outside this mode. |
| `LanQr`, `ServerTunnel` | Local QR generation for short links and user-reviewed command text. No cloud QR API, project upload, secret storage, shell injection from terminal output or bundled tunnel dependency. |

The launcher uses a fresh IPv4 loopback alias for each start. A non-listening socket on a different alias discourages accidental wildcard binds on the chosen port. Internal OAuth and debugger listeners on `127.0.0.1` are never relay targets. This is an accident-prevention measure. A user-run program can open other addresses or ports independently. Run only trusted programs.

Closing the panel or switching tabs leaves a managed command active. Closing its tab, disposing its workspace, losing the foreground session or using Exit requests cleanup. The foreground lease uses no new automatic wake lock. Android [Doze and App Standby](https://developer.android.com/training/monitoring-device-state/doze-standby), OEM policies and process death can interrupt a server. There is no boot receiver, automatic restart, public URL persistence or uptime guarantee.

The Android build targets API 36. Check [local network protections](https://developer.android.com/privacy-and-security/local-network-permission) again before targeting API 37. The network logic follows [NetworkCallback](https://developer.android.com/reference/android/net/ConnectivityManager.NetworkCallback). The separation of candidate ports and explicitly opened shares follows the [VS Code Ports workflow](https://code.visualstudio.com/docs/debugtest/port-forwarding) and its `tunnelModel.ts`. Static serving guidance follows the [Python HTTP server security notes](https://docs.python.org/3/library/http.server.html#security-considerations).

## Verification before distribution

Run `TerminalPortsTest`, `ServerWifiTest`, `ServerAccessTest`, `ServerToolOperationsTest`, `LanForwarderTest`, `TerminalServersTest` and `TerminalPortsUiTest` with the host test lane in [Testing](../TESTING.md). The release regression script includes them. Verify on two physical devices with a trusted Wi-Fi network. Repeat with client isolation, network change, screen off, occupied port, an existing CLI server, an active agent session, terminal tab closure, restart and Exit. Confirm actual reachability from the peer after each operation. Smoke-test tunnel tools only with an authorized account, a disposable origin and explicit publication approval.
