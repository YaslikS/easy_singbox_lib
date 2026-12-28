# 🚀 EasySingBox Lib

[![JitPack](https://jitpack.io/v/YaslikS/easy_singbox_lib.svg)](https://jitpack.io/#YaslikS/easy_singbox_lib)
[![Android Min SDK](https://img.shields.io/badge/Min%20SDK-26%2B-brightgreen.svg)](https://developer.android.com)
[![Architecture](https://img.shields.io/badge/ABI-arm64--v8a-blue.svg)](https://developer.android.com/ndk/guides/abis)

**EasySingBox Lib** is an Android SDK for integrating a VPN client based on **sing-box**. It handles profile parsing, the Android VPN service and TUN interface, split tunneling, and connection monitoring.

> **Requirements:** Android 8.0 (API 26) or newer and a 64-bit ARM device. The bundled native core currently supports **`arm64-v8a` only**; x86/x86_64 emulators and 32-bit devices are not supported. Check `SingBox.isSupported` before starting.

---

## ✨ Features

- ⚡ **Quick integration:** Start and stop a VPN through the `SingBox` facade.
- 🔒 **Protocols:** VLESS, Trojan, Shadowsocks, Hysteria2, and native sing-box JSON configurations.
- 🔀 **Split tunneling:** Include or bypass selected Android applications.
- 🌐 **DNS and routing:** Custom DNS, FakeIP, IP-family selection, domain/IP rules, and remote rule sets.
- ⚙️ **Advanced options:** TUN MTU, strict routing, local and authenticated LAN proxies, multiplexing, and TLS fragmentation.
- 📊 **Monitoring:** Observe connection state, traffic, and diagnostics with `StateFlow`.
- ⏱️ **Latency testing:** Measure HTTPS latency for one profile or a batch without starting a VPN.
- 🔁 **Alternatives:** Configure fallback profiles, automatic selection, or a balancer.

---

## 🛠 Installation

### 1. Add JitPack to `settings.gradle.kts`

```kotlin
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}
```

### 2. Add the dependency

Using a version catalog (`gradle/libs.versions.toml`):

```toml
[versions]
easySingbox = "0.1.1"

[libraries]
easy-singbox-lib = { group = "com.github.YaslikS", name = "easy_singbox_lib", version.ref = "easySingbox" }
```

```kotlin
dependencies {
    implementation(libs.easy.singbox.lib)
}
```

Or add it directly to the app module:

```kotlin
dependencies {
    implementation("com.github.YaslikS:easy_singbox_lib:0.1.1")
}
```

### 3. Android manifest and permissions

The SDK declares its VPN and latency services and required permissions in its own manifest. Android merges these into the app manifest; **do not register the services a second time**.

The host app must obtain VPN consent before starting a VPN. On Android 13 and later, request notification permission as appropriate. On Android 11 and later, packages used in an allowlist must be visible to the host app, for example:

```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <queries>
        <package android:name="com.android.chrome" />
    </queries>
    <application />
</manifest>
```

---

## 🚀 Quick Start

### 1. Initialize the SDK

Use the SDK from the application's main process:

```kotlin
import com.yasliks.singbox.SingBox

val singBox = SingBox.getInstance(context.applicationContext)
if (!SingBox.isSupported) {
    // Inform the user that this device is unsupported.
}
```

### 2. Request VPN permission and connect

Register the launcher in an `Activity` or `Fragment`. Start only after Android grants consent:

```kotlin
import android.app.Activity
import androidx.activity.result.contract.ActivityResultContracts
import com.yasliks.singbox.SingBox
import com.yasliks.singbox.SingBoxStartResult

private val singBox by lazy { SingBox.getInstance(applicationContext) }
private var pendingProfile: String? = null

private val vpnPermission = registerForActivityResult(
    ActivityResultContracts.StartActivityForResult()
) { result ->
    val profile = pendingProfile
    pendingProfile = null
    if (result.resultCode == Activity.RESULT_OK && profile != null) {
        startVpn(profile)
    }
}

fun connectVpn(profile: String) {
    if (!SingBox.isSupported) return
    val intent = singBox.prepareVpnPermission()
    if (intent == null) {
        startVpn(profile)
    } else {
        pendingProfile = profile
        vpnPermission.launch(intent)
    }
}

private fun startVpn(profile: String) {
    when (val result = singBox.startVpn(profile = profile)) {
        SingBoxStartResult.REQUESTED -> { /* Observe singBox.state. */ }
        else -> { /* Display or handle result. */ }
    }
}

fun disconnectVpn() {
    singBox.stopVpn()
}
```

Start the VPN while Android permits the app to start a foreground service. `REQUESTED` means the request was accepted, **not** that the remote server is reachable. `CONNECTED` means the TUN is established; verify actual traffic separately.

### 3. Split tunneling

```kotlin
singBox.startVpn(
    profile = profile,
    allowedPackages = listOf("com.android.chrome"),
)
```

Use `disallowedPackages` instead to bypass selected apps; do not supply both lists. Two empty lists route all apps. Uninstalled packages are skipped, but a nonempty allowlist with no usable packages fails instead of routing all apps.

---

## ⚙️ Advanced Settings

Options are passed when starting a session:

```kotlin
import com.yasliks.singbox.model.SingBoxDnsOptions
import com.yasliks.singbox.model.SingBoxTunOptions
import com.yasliks.singbox.model.SingBoxTunnelIpMode

singBox.startVpn(
    profile = profile,
    allowedPackages = emptyList(),
    disallowedPackages = emptyList(),
    notificationTitle = "My Server",
    tunOptions = SingBoxTunOptions(
        mtu = 1400,
        ipMode = SingBoxTunnelIpMode.PREFER_IPV4,
        strictRoute = true,
    ),
    dnsOptions = SingBoxDnsOptions(
        remote = "https://1.1.1.1/dns-query",
        direct = "local",
        fakeIp = false,
    ),
)
```

- **TUN:** Choose IPv4, IPv6, or dual-stack mode. When IPv6 is enabled, the effective MTU is at least 1280 bytes.
- **DNS:** Endpoints support IP addresses, `udp://`, `tcp://`, `https://`, and `local`. The remote resolver normally uses the proxy; the direct resolver bootstraps hostnames.
- **Routing:** `SingBoxRoutingOptions` supports ordered domain, domain suffix, IP prefix, and HTTPS rule-set rules with direct, proxy, or reject actions. The first matching rule wins; unmatched traffic uses the proxy.
- **Proxies:** `SingBoxProxyOptions` configures HTTP/SOCKS5 listeners. The LAN listener requires credentials. Proxy-only mode does not create a TUN or require VPN consent. On Android 17, hosts targeting API 37 must request local network access for LAN clients.
- **Outbound options:** `SingBoxOutboundOptions` supports h2mux for compatible profiles and TLS fragmentation for TLS over TCP, excluding REALITY.
- **Alternative profiles:** Supply fallback profiles for automatic selection or use `SingBoxBalancerStrategy`. `activeProfileIndex` reports the selected profile during automatic selection.

---

## 📊 State, Logs & Traffic

The SDK exposes `StateFlow` values that can be collected in Compose or coroutines:

```kotlin
@Composable
fun VpnStatus(singBox: SingBox) {
    val state by singBox.state.collectAsState()
    val traffic by singBox.traffic.collectAsState()
    val logs by singBox.logs.collectAsState()

    Column {
        Text("VPN: $state")
        traffic?.let {
            Text("Download: ${it.downloadBytesPerSecond} B/s")
            Text("Upload: ${it.uploadBytesPerSecond} B/s")
            Text("Downloaded: ${it.downloadedBytes} B")
            Text("Uploaded: ${it.uploadedBytes} B")
        }
        Text("Recent log entries: ${logs.size}")
    }
}
```

`traffic` is `null` until statistics are available and resets when the VPN stops. Logs retain up to 200 entries from the most recent attempt. The host app is responsible for adding Compose dependencies and imports for the UI example.

### Latency

Call the suspend function from a coroutine:

```kotlin
val result = singBox.measureLatency(profile)
```

The result is `SingBoxLatencyResult.Reachable`, `NoResponse`, or `Failed`. `measureLatencyBatch()` reports a result for each profile. Probes run in `:singbox_probe` without changing the VPN; do not initialize another native core in `:singbox` or `:singbox_probe`.

---

## 💡 Supported Configuration Formats

1. **VLESS** links, including TLS/REALITY, with TCP, WebSocket, gRPC, or HTTP Upgrade.
2. **Trojan** links with TCP, WebSocket, gRPC, or HTTP Upgrade.
3. **Shadowsocks** SIP002 or legacy links without plugins.
4. **Hysteria2** links (`hysteria2://` or `hy2://`); port hopping is not supported.
5. **Native sing-box JSON:** VPN mode requires exactly one TUN inbound. Proxy-only mode requires an HTTP, SOCKS, or mixed inbound and disallows TUN. JSON profiles are not used in share-link probes or automatic profile selection.

Certificate verification opt-outs are not supported. Keep server credentials and configuration links private.

---

## 🔧 Build from Source

Use JDK 17 or newer, Android SDK 37, and Git LFS:

```sh
git lfs pull
./gradlew publishReleasePublicationToSdkRepository
```

The local Maven repository is generated at `build/maven-repository`; the default local coordinates are `com.yasliks:easy-singbox:0.1.0`. Use `publishReleasePublicationToMavenLocal` for Maven Local, or include `:easy_singbox_lib` as a source module with AGP 9.3.1.

### Rebuild the native core

`libs/libbox.aar` is built from [sing-box v1.15.0-beta.1](https://github.com/SagerNet/sing-box/tree/v1.15.0-beta.1) for `armeabi-v7a` and `arm64-v8a`.

Check out sing-box and [SagerNet gomobile v0.1.13](https://github.com/SagerNet/gomobile/tree/v0.1.13) in sibling `sing-box` and `gomobile` directories. Apply `gomobile-v0.1.13.patch` to gomobile. Copy `native/balancer.go` into `sing-box/protocol/group/easyvpn_balancer.go` and apply `native/sing-box-v1.15.0-beta.1.patch` to sing-box.

Use Go 1.26.11, OpenJDK 17, Android SDK with NDK r28, and an isolated `GOPATH`. Set `JAVA_HOME`, `ANDROID_HOME`, and `GOBIN="$GOPATH/bin"`; put `$JAVA_HOME/bin` and `$GOBIN` on `PATH`. From the parent directory:

```sh
(cd gomobile && go install ./cmd/gomobile ./cmd/gobind)
cd sing-box
go mod edit -replace github.com/sagernet/gomobile=../gomobile
go run ./cmd/internal/build_libbox -target android -platform android/arm,android/arm64
```

Replace `libs/libbox.aar` with the resulting AAR. The service runs in `:singbox` to isolate the native core from other Go cores in the host app.

---

## ⚖️ License & Credits

This project is licensed under the [GNU General Public License v3.0](LICENSE.md) and includes [sing-box](https://github.com/SagerNet/sing-box). Review the applicable license obligations when distributing an application that uses this SDK.

## ⚠️ Disclaimer

This library is provided **as is**, without warranty. Users are responsible for complying with applicable laws and network policies.
