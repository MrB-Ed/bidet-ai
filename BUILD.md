# Build notes

This repository is a **curated extract** of the Bidet AI Android app —
the Gemma-4-specific Kotlin, published so the on-device implementation
can be read directly. It is **not a standalone buildable module**: the
files reference UI, storage, download and branding classes that live in
the full forked tree and are intentionally not vendored here.

The notes below describe how the **full app** is built, so the extracted
files can be understood in context.

## Full-app toolchain

- Temurin JDK 21.
- Android SDK 35 (compile + target).
- Gradle wrapper committed; `./gradlew` drives the build.
- Two Gradle product flavors with distinct applicationIds, installable
  side-by-side for A/B comparison.

```bash
# in the full project tree:
./gradlew :app:test            # pure-JVM unit tests (the tests in this repo)
./gradlew :app:assembleDebug   # debug APK
```

## How Gemma 4 is loaded

- The Gemma 4 model (LiteRT-LM format, multi-GB) is **NOT** bundled in
  the APK. The full app downloads it on first launch — after an in-app
  Gemma Terms of Use consent gate — into the app's external files
  directory. The download is resumable (HTTP-Range) and pulled from a
  public Hugging Face repo with no authentication required.
- After download, the app is fully offline. There is no telemetry and
  no cloud-LLM path.
- Inference uses the `com.google.ai.edge.litertlm` API. See
  `BidetSharedLiteRtEngineProvider.kt` for engine construction
  (`EngineConfig`, NPU-then-CPU backend selection, audio backend) and
  `LiteRtBidetGemmaClient.kt` / `GemmaAudioEngine.kt` for the
  `Conversation` / `SamplerConfig` / `MessageCallback` call shape.

## Running just the tests in this repo

The unit tests under `android/src/test/` are pure-JVM (no Android
runtime, no LiteRT-LM weights). They exercise the engine state machine,
the NPU→CPU fallback decision, the init gate, and the chunk-sizing math
using fakes/string stand-ins. They are included so the engine logic is
independently verifiable. They depend on the engine classes in this
repo plus JUnit and kotlinx-coroutines-test; wiring them into a Gradle
module requires the same dependency set as the full app's `:app` module.

## Releases / signing (full app)

The full app's CI builds a debug APK and runs unit tests on every push.
A `v*` tag additionally builds a release-signed APK from a keystore
supplied via GitHub Secrets (only secret *names* are referenced in CI
config; no keystore, password, or key material is in this repository or
the full repository). If the signing secrets are unset, the release
build falls back to debug signing so day-to-day development needs no
production keystore.
