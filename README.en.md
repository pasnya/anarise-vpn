# ANARISE VPN

[Русский](README.md) · **English** · [فارسی](README.fa.md)

ANARISE VPN is a free, open-source VPN client for Android, Windows and macOS. It supports VLESS, VMess, Hysteria2, NaiveProxy and Mieru.

[Download the latest release](https://github.com/pasnya/anarise-vpn/releases/latest) · [App updates](docs/IN_APP_UPDATES.md)

## Connect to a server · Open Server list. For a single server, copy its link and choose Paste link (Paste on Android). For a subscription URL, open Subscriptions. If you enable automatic updates, the app refreshes the subscription every six hours while running.

You can also choose a public server on the External tab. Third parties operate these servers. A successful test tells you that traffic went through the server. It tells you nothing about how the operator handles your data.

Select a server card to connect. If you have several saved servers, choose Auto on the home screen. The app checks up to nine servers from your history and takes latency and past failures into account.

## Compare servers

Disconnect the VPN and choose Test on a server card to measure latency or download speed. Each speed test uses about 2 MB of data. Sort by the results and star servers to save them to Favorites.

[How Auto works](docs/SMART_CONNECTION.md) · [Subscriptions, speed tests and history cleanup](docs/SUBSCRIPTIONS_AND_SPEED.md)

On first launch, the Windows and macOS clients download networking components and check their SHA-256 hashes. You can enable authentication for local SOCKS5 and HTTP proxies in Settings. [Routing rules](docs/GEO_ROUTING.md)

## [Android](android)

Install the arm64 APK. On Android you can scan a QR code to add a server and choose which apps bypass the VPN.

The client uses Kotlin and Jetpack Compose. Install the Android SDK and Java 17, then [configure release signing](docs/ANDROID_RELEASE_SIGNING.md). Keep the signing key outside the repository.

### Build

Set the signing variables `ANARISE_STORE_FILE`, `ANARISE_STORE_PASSWORD`, `ANARISE_KEY_ALIAS`, `ANARISE_KEY_PASSWORD`.

~~~bash
cd android
./gradlew assembleRelease
~~~

`app/build/outputs/apk/release/app-release.apk`

## Windows and macOS settings

Open Server list. For a single server, copy its link and choose Paste link (Paste on Android). For a subscription URL, open Subscriptions. If you enable automatic updates, the app refreshes the subscription every six hours while running

## [Windows](windows)

Extract the x64 ZIP and run `Anarise.exe`. Windows prompts for administrator privileges. You can enable startup at login and minimize the app to the system tray.

System proxy mode routes traffic from apps that use Windows proxy settings. Use TUN for other apps. The kill switch uses Windows Firewall to restrict outbound connections if the tunnel drops.

The client uses WPF and WebView2. Building it requires the .NET 8 SDK.

### Build

~~~powershell
cd windows
dotnet publish -c Release -r win-x64 --self-contained false
~~~

`bin/Release/net8.0-windows/win-x64/publish/`

## [macOS](macos)

Choose the arm64 DMG for Apple Silicon or x64 for Intel. Open the disk image and drag `Anarise.app` into Applications. The app includes the .NET runtime.

The app has no Apple Developer ID signature. If macOS blocks the first launch, check the source of the download. If you trust the app, choose Open Anyway in System Settings under Privacy & Security.

The client uses `networksetup` to switch the system proxy and `pfctl` for the TUN kill switch. The macOS Keychain stores the key used to encrypt settings.

To build on a Mac, install the .NET 8 SDK and run the command for your processor.

### Build

~~~bash
cd macos
# Apple Silicon
./build-macos.sh osx-arm64

# Intel
./build-macos.sh osx-x64
~~~

`macos/Anarise.app` · `macos/AnariseVPN-macOS-<arch>.dmg`
