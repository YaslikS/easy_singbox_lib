# Android sing-box module

`libs/libbox.aar` is built from [sing-box v1.15.0-beta.1](https://github.com/SagerNet/sing-box/tree/v1.15.0-beta.1) for `arm64-v8a`. The app packages the AAR directly; this module compiles against it.

To reproduce the AAR, check out sing-box `v1.15.0-beta.1` and [SagerNet gomobile v0.1.13](https://github.com/SagerNet/gomobile/tree/v0.1.13) in sibling `sing-box` and `gomobile` directories. Apply `gomobile-v0.1.13.patch` to the gomobile checkout. It separates the Java/JNI bridge and AAR manifest namespace from Hiddify.

Use Go 1.26.11, OpenJDK 17, and Android SDK with NDK r28. Set `JAVA_HOME` and `ANDROID_HOME` and put `$JAVA_HOME/bin` on `PATH`. Use an isolated `GOPATH`, with `GOBIN="$GOPATH/bin"` and `$GOBIN` first on `PATH`. Then run from the parent directory:

```sh
(cd gomobile && go install ./cmd/gomobile ./cmd/gobind)
cd sing-box
go mod edit -replace github.com/sagernet/gomobile=../gomobile
go run ./cmd/internal/build_libbox -target android -platform android/arm64
```

Replace `libs/libbox.aar` with the resulting `libbox.aar`. The service stays in `:singbox` because loading both native Go cores in the same process was order-dependent on the test device.
