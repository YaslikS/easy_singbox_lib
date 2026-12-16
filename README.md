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
a VLESS + REALITY TCP URI. `REQUESTED` means Android accepted the start
request. Collect `singBox.state` (`StateFlow<SingBoxState>`) to observe when
the tunnel connects, stops, or fails. Call `singBox.stopVpn()` to disconnect.
You can optionally pass either `allowedPackages` or `disallowedPackages`.

The host owns the permission UI and starts the VPN from a context where Android
allows starting a foreground service. The SDK owns the service, native core,
Android TUN, and service notification. `CONNECTED` means the tunnel is up;
remote server reachability depends on the traffic subsequently sent through it.

## Build and consume the SDK

The `singbox` directory is a standalone Gradle project. Use JDK 17 or newer,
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
For source integration, include `:singbox` as an Android library module and
depend on `project(":singbox")`; the host build must resolve AGP 9.3.1.
The SDK provides the relocated Java bridge, ARM64 native core, manifest, and
R8 consumer rules in both forms.

## Rebuild the native core

`libs/libbox.aar` is built from [sing-box v1.15.0-beta.1](https://github.com/SagerNet/sing-box/tree/v1.15.0-beta.1) for `arm64-v8a`.

To reproduce the AAR, check out sing-box `v1.15.0-beta.1` and [SagerNet gomobile v0.1.13](https://github.com/SagerNet/gomobile/tree/v0.1.13) in sibling `sing-box` and `gomobile` directories. Apply `gomobile-v0.1.13.patch` to the gomobile checkout. It separates the Java/JNI bridge and AAR manifest namespace from Hiddify.

Use Go 1.26.11, OpenJDK 17, and Android SDK with NDK r28. Set `JAVA_HOME` and `ANDROID_HOME` and put `$JAVA_HOME/bin` on `PATH`. Use an isolated `GOPATH`, with `GOBIN="$GOPATH/bin"` and `$GOBIN` first on `PATH`. Then run from the parent directory:

```sh
(cd gomobile && go install ./cmd/gomobile ./cmd/gobind)
cd sing-box
go mod edit -replace github.com/sagernet/gomobile=../gomobile
go run ./cmd/internal/build_libbox -target android -platform android/arm64
```

Replace `libs/libbox.aar` with the resulting `libbox.aar`. The service stays in `:singbox` because loading both native Go cores in the same process was order-dependent on the test device.
