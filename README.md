# TS Proxy

**Tailscale without VPN.** TS Proxy joins your tailnet using Tailscale's
[userspace networking](https://tailscale.com/kb/1112/userspace-networking)
mode and exposes it to other apps on the phone as a local proxy plus TCP
port forwards.

No `VpnService`, no VPN icon, no root — and it does not occupy Android's
single VPN slot, so it can run alongside the official Tailscale app (as a
second node) or any other VPN.

## Features

- **Local proxy** on `127.0.0.1:1055`
  - SOCKS5: `socks5h://127.0.0.1:1055` (use socks5**h** so MagicDNS names
    resolve inside the tailnet)
  - HTTP CONNECT: `http://127.0.0.1:1055`
- **Device picker**: your tailnet devices are listed automatically (online
  first, with OS, MagicDNS name, and IP). Tap a device, enter its port
  (22 = SSH, 21 = FTP, ...), and the app creates a forward on a free local
  port and shows you the `127.0.0.1:<port>` to connect to (copied to
  clipboard).
- **Port forwards** for apps with no proxy support: map a local port to any
  tailnet host and port, e.g. `127.0.0.1:2222 -> my-server:22`, then point
  your SSH app at `127.0.0.1:2222`. Any TCP port works (SSH, FTP, HTTP,
  databases, game servers, ...). Forwards are persisted and live-reloaded.
- **Web login**: tap *Login with browser* and sign in with Google, Microsoft,
  GitHub, or email on Tailscale's official sign-in page. An auth key field is
  available as an alternative.
- **Always running**: foreground service with persistent notification,
  `START_STICKY`, boot auto-start, a daemon watchdog, and a periodic health
  check. Includes a battery-optimization exemption shortcut and OEM autostart
  guidance (Tecno HiOS, Redmi MIUI/HyperOS, ...).
- **Automatic update check** (GitHub build): checks GitHub Releases, and on
  your tap downloads and installs the newer APK. See the Play Store note
  below.
- **Hermes setup helper** (v0.10, improved in v0.11): tap the device running
  Hermes Agent, enter its SSH username/password once (the server's SSH login,
  used one time to read the token file and never stored), and TS Proxy creates
  the SSH forward
  (preferring local port 20000) and fetches the Hermes dashboard session
  token (`HERMES_DASHBOARD_SESSION_TOKEN` from `~/.hermes/.env`) over SSH
  through your tailnet, then shows the exact Hermes app fields with
  copy buttons. v0.11 shows step-by-step fetch status in the card, puts the
  token in a dedicated copyable token field (auto-copied on success), surfaces
  the exact failure reason instead of failing silently, supports
  keyboard-interactive (PAM) SSH login, and connects to the device's tailnet
  IP. The Log card renders the buffered log when opened (daemon, forward
  and Hermes fetch events, timestamped, no secrets).
- **Log** (fixed in v0.12, crash-on-open fixed in v0.13): visible by default with Hide/Copy/Clear, renders
  the last 60 lines (rendering the whole buffer in one TextView could draw
  blank), persists to an app-private file across process death/updates, and
  records every forward connection (accept, connect time, close with
  duration and bytes up/down) plus daemon and app events. The password is used for that one fetch and never stored;
  the SSH host key fingerprint is shown for confirmation on first use and
  remembered (a changed key warns again). Optionally creates the token on
  the server if missing, and warns if `hermes serve` is not listening on
  the gateway port. SSH is provided by the
  [JSch](https://github.com/mwiede/jsch) library (Revised BSD, pinned and
  SHA256-verified at build time by `fetch-jsch.sh`).
- **Link-change resilience (v0.15)**: on cellular, Android can churn the
  data interface (IPv6 prefix/address rotation, PDN re-establish) even
  with Wi-Fi off; the embedded Linux `tailscaled` sees each churn via
  netlink as a "link change", rebinds, and reconnects DERP/control.
  Forwards now survive that window: the upstream SOCKS dial retries with
  backoff (client bytes stay buffered, so the client app just sees a
  slower connect), TCP keepalive is on, a forward listener that dies
  restarts itself, the service holds a `NetworkRequest` so Android does
  not release the data connection while idle, and the daemon runs with
  portmapper/UPnP/portlist disabled. An already-established TCP session
  still cannot survive the phone's IP actually changing - the client app
  must reconnect, but new connections succeed without manual restart.
- **Tabs (v0.14)**: Proxy (connection/login/start-stop), Forwards (device
  picker + forwards), Hermes (setup helper with its own device list), and
  More (always-running, updates, log). The selected tab is remembered.
- **Start/Stop per forward (v0.14)**: every forward card has a Start/Stop
  toggle. Stop keeps the forward saved (enabled state persisted, survives
  restart, live connections closed, other forwards untouched); Start runs
  it again in place - and starts the proxy service too if it was off. No
  more delete + recreate to restart a stopped forward.
- Modern dark/light UI with adaptive icon. Default state is empty — no
  preloaded hosts, forwards, or keys.
- v0.9: forward items redesigned as full-width cards (address, status
  chip, target, tap-to-copy row, aligned Delete button).
- v0.8: battery/background status now refreshes live (on return from the
  system popup and while the screen is open) instead of being read once at
  startup; tidier "Always running" section with clearer guidance when a
  phone maker's separate background setting applies.
- v0.7 audit pass: forwards fully close on Stop/Logout, connection cap,
  calmer status polling (60 s) and log rendering, wake lock off by
  default, per-forward Delete button, stripped binaries in CI
  (~49 MB APK instead of ~71 MB).

## How it works

The app embeds the official Tailscale static binaries (arm64) and runs
`tailscaled` with `--tun=userspace-networking`, `--socks5-server`, and
`--outbound-http-proxy-listen` on loopback. Port forwards are small TCP
listeners in the app that dial through that SOCKS5 proxy using the target
hostname, so MagicDNS resolution happens inside the tailnet.

## Limitations (honest list)

- Only apps that can be pointed at a proxy, or at a forwarded local port,
  benefit. Android has no system-wide SOCKS5 setting; routing arbitrary apps
  still requires a VPN or root.
- TCP only in practice (no UDP through SOCKS5 here).
- Inbound connections from the tailnet can only reach services inside this
  app, not other apps on the phone.
- The loopback proxy currently has **no authentication**: any app on the
  phone can use `127.0.0.1:1055` while TS Proxy is running.
- **FTP passive mode**: the control-port forward works, but passive data
  ports are chosen by the server and the client then connects directly,
  which fails. Workaround: set the FTP server's passive IP to `127.0.0.1`
  with a small passive range (e.g. 50000-50010) and forward that range too —
  or use SFTP/SCP over an SSH forward (recommended).
- Android 12+ and OEM battery managers can still kill background apps.
  Battery exemption + autostart enabled is what makes it reliable; no app
  can guarantee it is never killed.

## Privacy

- No analytics, no tracking, no third-party servers. Traffic goes only to
  Tailscale's coordination/DERP infrastructure and your own tailnet, exactly
  as with the official client.
- Auth keys are passed to `tailscaled` for enrolment and are not stored by
  the app; node state lives in app-private storage.
- The update check contacts `api.github.com` only when you tap it.

## Build

Requirements: JDK 17+, Android SDK with build-tools and
`platforms/android-36`, `curl`, `zip`, `python3`. No Gradle.

```sh
./fetch-tailscale.sh   # pinned Tailscale version, sha256-verified
./build.sh             # signed APK -> ./TSProxy.apk
SIGN=0 ./build.sh      # unsigned APK (what CI builds without secrets)
```

The first signed local build creates a keystore at
`~/.tsproxy/tsproxy-release.keystore` (override with `KEYSTORE` /
`KEYSTORE_PASS_FILE`). **Never commit the keystore or its password.**

### CI and releases

GitHub Actions builds the APK on every push and pull request
(`.github/workflows/build.yml`). Pushing a tag like `v0.7` runs
`.github/workflows/release.yml`, which builds and publishes a GitHub Release
with the APK attached.

CI signing is optional: if the repository secrets `KEYSTORE_BASE64` and
`KEYSTORE_PASSWORD` are set, CI signs with that keystore; otherwise it
publishes an unsigned APK. For installable updates, release APKs must be
signed with the same key as the installed app.

### Play Store note

Self-update via GitHub is for the sideload/GitHub build. A Play Store build
must use Play's update mechanism instead, and will also need a foreground
service declaration, a privacy policy URL, and a Data Safety form. The
`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` permission is restricted on Play and
may need to be removed for that build.

## License

BSD 3-Clause, see [LICENSE](LICENSE). Bundled Tailscale binaries are
Copyright (c) Tailscale Inc., also BSD 3-Clause. TS Proxy is an independent
project, not affiliated with or endorsed by Tailscale Inc.
