# ANARISE VPN — Free cross-platform VPN (Android, Windows, macOS)

[Русский](README.md) · **English** · [فارسی](README.fa.md)

## A VPN client with built-in public configurations (NaiveProxy, Hysteria2, VLESS, Mieru)

**ANARISE VPN** is a light, fast and completely free open-source VPN client for **Android**, **Windows** and **macOS**. It is built to get past DPI blocking reliably and to protect your privacy online through modern traffic-masking protocols.

---

## Keywords

The project is findable under these terms:
*   `free vpn for android`, `vpn client windows`, `vpn client macos`, `naiveproxy client`, `naiveproxy android client`, `hysteria2 vpn`, `bypass censorship`, `bypass DPI`.
*   `vless android client`, `vless macos client`, `vless windows client`, `vpn without ads`, `vpn split tunneling`, `salamander obfuscation`, `mieru client`, `mieru client windows`, `mieru android client`, `mieru macos client`.

---

## Repository layout

The repository is split across the three client platforms:

*   📂 [android](android) — the Android client (Kotlin, Jetpack Compose, Material 3, the vyom-tun-sdk written in Go/C++, Hysteria2 and Mieru cores).
*   📂 [windows](windows) — the Windows desktop client (.NET 8.0 WPF, a WebView2 HTML/CSS/JS frontend, driving the Xray-core, Hysteria2 and Mieru cores).
*   📂 [macos](macos) — the macOS desktop client (.NET 8.0, WebKit/WKWebView, system proxy through `networksetup`, kill switch through `pfctl`, DMG images that install into Applications).

Updating an installed app from its own interface is covered in the [update documentation](docs/IN_APP_UPDATES.md).

---

## Android client (/android)

The signing rules for Android releases and the pinned certificate fingerprint are described in the [signing passport](docs/ANDROID_RELEASE_SIGNING.md).

A complete and fast **free VPN for Android** with a graphical interface. It works as a **NaiveProxy Android client**, a **VLESS Android client** and a **Mieru Android client**, and gets past current DPI systems.

### Main features
*   **NaiveProxy support** — bypasses blocking by masquerading as ordinary Chrome traffic (HTTP/2).
*   **Hysteria2 & VLESS** — high speed, low latency and **Salamander** obfuscation.
*   **Mieru** — bypasses blocking over the Mieru protocol (TCP/UDP).
*   **The "External" tab** — downloads, ping-checks in parallel and filters public servers automatically.
*   **Split tunneling** — pick which apps go through the VPN.
*   **Geo routing** — GeoIP/GeoSite rules decide what goes through the VPN, what goes out directly and what is dropped; the rule format is shared with the desktop clients and is described in the [documentation](docs/GEO_ROUTING.md).
*   **Fast ping** across your whole history in one tap.

### Trusting servers

ANARISE is a VPN client, not the operator of the servers in the external lists. The availability and proxy-traffic checks show that a server answers at the moment of the check; they say nothing about who runs it or how safe its infrastructure is. Connect only to servers you trust: whoever operates a VPN server can see the outgoing IP address and the network metadata of your connections.

### Building
Requires the Android SDK and Java 17. `assembleRelease` also needs a keystore path and signing parameters (`ANARISE_STORE_FILE`, `ANARISE_STORE_PASSWORD`, `ANARISE_KEY_ALIAS`, `ANARISE_KEY_PASSWORD`); never keep the signing key in the repository.
```bash
cd android
./gradlew assembleRelease
```
The compiled APK lands at `app/build/outputs/apk/release/app-release.apk`.

---

## Windows client (/windows)

A lightweight **Windows VPN client** built on .NET 8 WPF, using WebView2 to render its interface.

### Main features
*   **System proxy mode** — switches the user's Windows proxy settings automatically (SOCKS5/HTTP on localhost). The current build still asks for administrator rights at startup, because it also supports TUN mode and firewall control.
*   **Local proxy authentication** — the SOCKS5 and HTTP ports are protected by a unique login and password; the credentials are visible in the settings and stored alongside the app settings in protected storage. Apps that use the system proxy may ask for them.
*   **Kill switch** — blocks outgoing traffic through the Windows Firewall if the tunnel drops unexpectedly, while keeping access to the server and the local network.
*   **Automatic core downloads** — on first run the app fetches stable `xray.exe`, `hysteria.exe` and `mieru.exe` builds from the official GitHub releases and verifies them by SHA-256.
*   **Live log** — core output appears in real time on the log tab.
*   **Autostart** and minimising to the system tray.
*   **External lists** with parallel verification of real HTTPS traffic and automatic sorting.
*   **Server Explorer** — search servers, filter by region and see the protection state.

### Building
Requires the .NET 8.0 SDK.
```powershell
cd windows
dotnet publish -c Release -r win-x64 --self-contained false
```
The build output goes to `bin/Release/net8.0-windows/publish/`.

---

## macOS client (/macos)

A lightweight **macOS VPN client** built on .NET 8, using native WebKit (WKWebView) for an identical interface and macOS system utilities for network control.

### Main features
*   **macOS system proxy** — switches the SOCKS5/HTTP proxy through the `networksetup` utility, detecting the active network interface (Wi-Fi/Ethernet) on its own.
*   **Local proxy authentication** — the SOCKS5 and HTTP ports each require their own random credentials; the system proxy receives the same ones, and the accounts are kept in the app's protected settings.
*   **Shared geo routing** — GeoIP/GeoSite rules apply the same way to VLESS, VMess, NaiveProxy, Hysteria2 and Mieru; the rule format is described in the [documentation](docs/GEO_ROUTING.md).
*   **TUN mode (`utun85`) and a kill switch through `pfctl`** — tunnels all system traffic and guards against leaks when the VPN connection drops, using the macOS packet filter (`pfctl`).
*   **Automatic core downloads** — on first run the app fetches `xray`, `hysteria`, `mieru` and `tun2socks` for your Mac's architecture and verifies them by SHA-256.
*   **The same features and UI** — full support for VLESS, VMess, NaiveProxy, Hysteria2 and Mieru, subscriptions, external catalogues, parallel scanning, speed measurement and encrypted storage (`AES-GCM`, with the key in the macOS Keychain).
*   **Cross-platform architecture** — self-contained builds (no .NET installation needed) for both Apple Silicon (`arm64` — M1/M2/M3/M4) and Intel (`x64`).
*   **DMG installer** — a ready disk image with an `/Applications` shortcut and a quick-install script.

### Installing and first run on macOS
1. Download the matching `.dmg` from the [Releases](https://github.com/pasnya/anarise-vpn/releases/latest) page:
   * **`AnariseVPN-macOS-arm64-...dmg`** — for Macs on **Apple Silicon (M1, M2, M3, M4)**.
   * **`AnariseVPN-macOS-x64-...dmg`** — for Macs on **Intel (Core i5, i7, i9)** processors.
2. Open the downloaded `.dmg` and drag **`Anarise.app`** into the **`Applications`** folder.
3. **Getting past the macOS Gatekeeper warning on first run** (the build is distributed free and open-source without a paid Apple Developer ID subscription, so macOS may show a verification dialog):
   * **Option 1 (through System Settings — recommended for Apple Silicon M1/M2/M3/M4):**
     1. Launch `Anarise` from the Applications folder. When the warning appears, click **Done** (or OK).
     2. Open **System Settings** -> **Privacy & Security**.
     3. Scroll down to **Security** and, next to the notice about Anarise being blocked, click **Open Anyway**, then enter your Mac password.
   * **Option 2 (through the Finder context menu — for macOS Monterey/Ventura):**
     In the Applications folder, right-click `Anarise` (or `Control`-click) -> choose **Open** -> confirm with the **Open** button.
   * **Option 3 (quickly, in Terminal):**
     Run the command that clears the quarantine flag:
     ```bash
     xattr -cr /Applications/Anarise.app && open /Applications/Anarise.app
     ```

### Building
Requires the .NET 8.0 SDK.
```bash
cd macos
# Build for Apple Silicon (M1/M2/M3/M4):
./build-macos.sh osx-arm64

# Build for Intel Macs:
./build-macos.sh osx-x64
```
The result is packaged into a ready app bundle at `macos/Anarise.app` and an installer image with an Applications shortcut: `macos/AnariseVPN-macOS-<arch>.dmg`.

---

*Built with care for a free and fast internet. Enjoy!*
