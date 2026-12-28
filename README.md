# Android sing-box module

## SDK API

Use the SDK from the host application's main process:

```kotlin
val singBox = SingBox.getInstance(context = context)

if (SingBox.isSupported) {
    val permissionIntent = singBox.prepareVpnPermission()
    // If permissionIntent is non-null, launch it with an Activity Result
    // launcher and wait for RESULT_OK before requesting the connection.
}
```

Once Android grants permission, call `singBox.startVpn(profile = profile)` with
a VLESS, Trojan, Shadowsocks, or Hysteria2 (`hysteria2://` or `hy2://`) share link. VLESS and Trojan
support TCP, WebSocket, gRPC, and HTTP Upgrade. Shadowsocks accepts SIP002
and legacy links without plugins. Raw JSON profiles, certificate verification
opt-outs, and Hysteria2 port hopping are not supported.
`REQUESTED` means Android accepted the start
request. Collect `singBox.state` (`StateFlow<SingBoxState>`) to observe when
the tunnel connects, stops, or fails. Call `singBox.stopVpn()` to disconnect.
You can optionally pass either `allowedPackages` or `disallowedPackages`.
Android routes all apps when both lists are empty. Packages removed after
selection are skipped. A nonempty allowlist with no remaining packages fails
instead of routing all apps. On Android 11 and later, hosts must make
allowlisted packages visible to the app through Android package visibility.
Customize the TUN MTU with `SingBoxTunOptions`. The SDK uses the native TUN
stack of sing-box 1.15.
Set `ipMode` to choose IPv4-only, IPv6-only, or dual-stack TUN. The SDK
enforces a minimum MTU of 1280 bytes when IPv6 is enabled. In dual-stack
mode, the IP preference sets the DNS default unless a remote DNS strategy
has been explicitly configured.

`SingBoxDnsOptions` accepts UDP, TCP, HTTPS, and `local` DNS endpoints. The
remote resolver's network requests go through the proxy unless `local` is
selected explicitly. The direct resolver bootstraps hostnames of the proxy
and remote resolver. A hostname in the direct resolver itself is bootstrapped
using Android DNS on the underlying network.
Set `fakeIp` to enable synthetic answers for the address families routed
through TUN.

`SingBoxRoutingOptions` accepts ordered domain, domain suffix, IP prefix,
and HTTPS rule-set rules with direct, proxy, or reject actions. The first
matching rule wins and unmatched traffic goes through the proxy. The SDK
downloads `.srs` and `.json` rule sets through the proxy and keeps a local
cache. `resolveDestination` can resolve destinations before matching rules
using the real remote DNS transport, even when FakeIP is enabled.

`singBox.traffic` exposes session totals in bytes and current transfer rates in
bytes per second. It emits `null` until statistics are available and resets when
the VPN stops. The statistics subscription does not control the VPN lifecycle.

`singBox.logs` exposes the last 200 in-memory diagnostics for the most recent
connection attempt, including VPN lifecycle messages and core warnings and
errors. Logs remain available after disconnection and are replaced at the
next start.

The host owns the permission UI and starts the VPN from a context where Android
allows starting a foreground service. The SDK owns the service, native core,
Android TUN, and service notification. `CONNECTED` means the tunnel is up;
remote server reachability depends on the traffic subsequently sent through it.
The host can pass `notificationTitle` to display the active server name. On
Android 13 or later, the host requests notification permission. On Android 16
or later, the SDK requests a promoted ongoing notification for Live Updates;
the system decides whether to promote it.

The `SingBox` facade exposes the SDK API. Connection options and telemetry
models live in `com.yasliks.singbox.model`. The `internal` packages separate
profile and configuration assembly, the Android platform bridges, the VPN
service and IPC, native telemetry, and notification rendering.

`measureLatency()` and `measureLatencyBatch()` measure HTTPS through the
specified profiles without establishing or changing the VPN. The batch API
reports one result per input and accepts up to `MAX_LATENCY_BATCH_SIZE`
profiles. Probes run in `:singbox_probe` with sockets bound to Android's
physical network. Hosts that also embed another native core must not
initialize it in either `:singbox` or `:singbox_probe`.

Pass `SingBoxProxyOptions` to `startVpn()` to enable mixed HTTP/SOCKS5
listeners. The local listener binds to `127.0.0.1`; the IPv4 LAN listener
requires credentials. With `proxyOnly = true`, the SDK starts the proxy
without opening TUN or requesting VPN consent. On Android 17, hosts
targeting API 37 must request local network access for LAN clients.

`SingBoxOutboundOptions` enables h2mux for compatible profiles and native
TLS fragmentation for TLS over TCP, excluding REALITY. TLS links also accept
`min_version`, `max_version` (`1.2` or `1.3`), and `cipher_suites`.
`SingBoxTunOptions.strictRoute` uses default routes for enabled address
families without route exclusions; Android app selection still applies.

You can paste a native sing-box JSON document into the server configuration
field. VPN mode requires exactly one TUN inbound. Proxy-only mode requires
an HTTP, SOCKS or mixed inbound and disallows TUN. The document controls
its own listeners, DNS and routing; Android app selection still comes
from the host. Native JSON profiles are not included in share-link probes
or subscription auto-selection.

## Build and consume the SDK

The `easy_singbox_lib` repository is a standalone Gradle project. Use JDK 17 or newer,
Android SDK 37 (set `ANDROID_HOME` or `sdk.dir` in `local.properties`), and
fetch `libs/libbox.aar` via Git LFS before building.

```sh
./gradlew publishReleasePublicationToSdkRepository
```

The Maven repository is generated at `build/maven-repository`. Add it to the
consumer's repositories, alongside Google Maven and Maven Central, and add:

```kotlin
implementation("com.yasliks:easy-singbox:0.1.0")
```

Use `./gradlew publishReleasePublicationToMavenLocal` to publish to Maven Local
instead. Publication coordinates accept `-Pgroup=...` and `-Pversion=...`.
For source integration, include `:easy_singbox_lib` as an Android library module
and depend on `project(":easy_singbox_lib")`; the host build must resolve AGP 9.3.1.
The SDK provides the relocated Java bridge, ARM64 native core, manifest, and
R8 consumer rules in both forms.

## Rebuild the native core

`libs/libbox.aar` is built from [sing-box v1.15.0-beta.1](https://github.com/SagerNet/sing-box/tree/v1.15.0-beta.1) for `armeabi-v7a` and `arm64-v8a`.

To reproduce the AAR, check out sing-box `v1.15.0-beta.1` and [SagerNet gomobile v0.1.13](https://github.com/SagerNet/gomobile/tree/v0.1.13) in sibling `sing-box` and `gomobile` directories. Apply `gomobile-v0.1.13.patch` to the gomobile checkout. It separates the Java/JNI bridge and AAR manifest namespace from Hiddify.

Copy `native/balancer.go` into `sing-box/protocol/group/easyvpn_balancer.go`
and apply `native/sing-box-v1.15.0-beta.1.patch` to the sing-box checkout to
register the SDK's subscription balancer. Pass a `SingBoxBalancerStrategy`
with alternative profiles when starting a session. Round-robin rotates new
connections, consistent hashing uses the destination host, and sticky sessions
use the client identity and destination host. HTTPS health checks prioritize
reachable members. Existing connections are not redistributed.

For automatic selection with failover, `activeProfileIndex` reports the
selected TCP profile. Index zero is the primary profile; subsequent indices
refer to the original alternative list. Pass `fallbackNotificationTitles`
in the same order to update the ongoing notification when the selection changes.

`SingBoxProbeOptions` configures the HTTPS URL for latency probes and the URL
and interval for automatic subscription checks during a session. Pass the
same `SingBoxOutboundOptions` to session start and latency probes when
using custom multiplexing or TLS settings.

Use Go 1.26.11, OpenJDK 17, and Android SDK with NDK r28. Set `JAVA_HOME` and `ANDROID_HOME` and put `$JAVA_HOME/bin` on `PATH`. Use an isolated `GOPATH`, with `GOBIN="$GOPATH/bin"` and `$GOBIN` first on `PATH`. Then run from the parent directory:

```sh
(cd gomobile && go install ./cmd/gomobile ./cmd/gobind)
cd sing-box
go mod edit -replace github.com/sagernet/gomobile=../gomobile
go run ./cmd/internal/build_libbox -target android -platform android/arm,android/arm64
```

Replace `libs/libbox.aar` with the resulting `libbox.aar`. The service stays in `:singbox` because loading both native Go cores in the same process was order-dependent on the test device.
