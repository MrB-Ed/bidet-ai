# Bidet AI — on-device Gemma 4 brain-dump cleanup for Android

**Talk a messy thought out loud. Get back a clean transcript and an
organized writeup — generated entirely on the phone. No cloud. No
telemetry. Nothing leaves the device.**

This repository is a **curated, public extract** of the Gemma-4-specific
implementation from the Bidet AI Android app. It is published so the
on-device Gemma 4 integration can be read and understood directly,
without an account or paywall.

> **What this repo is:** the real, shipped Kotlin that runs Google's
> **Gemma 4** locally on a 3-year-old phone via **LiteRT-LM** — the
> shared-engine provider, the inference client, the Gemma audio path,
> the on-device cleaning/generation service, and the unit tests that
> pin that logic.
>
> **What this repo is not:** the entire app. The full Android project
> is a fork of [google-ai-edge/gallery](https://github.com/google-ai-edge/gallery)
> (Apache 2.0) with UI, storage, download, branding and asset code that
> is not needed to see *how Gemma 4 runs on-device*. Those files were
> deliberately left out to keep this extract focused and reviewable.
> File paths below point to where each class lives in the full tree.

---

## The one-paragraph version

Bidet AI is a solo project. It records single-speaker speech on an
Android phone, transcribes it on-device with a small dedicated speech
model (**Moonshine-Tiny** via sherpa-onnx), and then uses **Gemma 4
running locally via LiteRT-LM** to restructure the raw transcript into
readable, organized output. The shipped build runs the **E2B** Gemma 4
variant — that is the variant verified on the target 3-year-old Pixel 8
Pro (the larger E4B variant exceeded that device's memory budget, so
E2B is what ships; E4B is the architecture target for newer hardware).
Everything — the speech-to-text and the language-model cleanup —
happens on the phone's own silicon. The only network access the full
app needs is a one-time model download; after that it works fully
offline. The author built it for first-person use: brains that move
faster than fingers, where the keyboard is the bottleneck and the
thinking is fine.

## How Gemma 4 runs on-device

```
Pixel 8 Pro (Tensor G3) — all inference is local
────────────────────────────────────────────────────────────────────
 microphone ──► AudioCaptureEngine (16 kHz mono, 30-sec chunks)
                     │
                     ▼
              live ASR (sherpa-onnx Moonshine, ~70 MB, on-device)
                     │
                     ▼  RAW transcript (streamed as you talk)
                     │
   ┌─────────────────┴───────────────────────────────────────────┐
   │  Gemma 4 (E2B shipped)  via  LiteRT-LM  (local, on-device)  │
   │                                                              │
   │  BidetSharedLiteRtEngineProvider                             │
   │    • ONE com.google.ai.edge.litertlm.Engine for the process  │
   │    • tries Backend.NPU on Tensor G3, falls back to CPU       │
   │    • shared by the cleaning client AND the Gemma audio path  │
   │    • app-launch state machine: Idle → Loading → Ready        │
   │                                                              │
   │  LiteRtBidetGemmaClient  (text generation)                   │
   │    • fresh Conversation per call (no KV-cache cross-talk)    │
   │    • systemInstruction wired via ConversationConfig          │
   │    • streaming via MessageCallback                           │
   │                                                              │
   │  GemmaAudioEngine  (Gemma 4's built-in audio encoder)        │
   │    • Content.AudioBytes (WAV) + "Transcribe verbatim."      │
   │    • 30-sec-per-turn cap, fresh Conversation per chunk       │
   └──────────────────────────────────────────────────────────────┘
                     │
                     ▼
   CLEAN / ANALYSIS / longer-form structured writeup
   (on-tap, on-device Gemma 4 generation; chunked for the
    Tensor G3 decode budget)
```

The shipped model is **Gemma 4 E2B** (the `gemma-4-E2B-it` LiteRT-LM
build, ~2.4 GB), downloaded from a public Hugging Face repo. E2B is
what the live build downloads and runs; the larger E4B variant was
tried earlier but exceeded the Pixel 8 Pro's memory budget and was
replaced by E2B — E4B remains the architecture target for
newer/larger-memory hardware. The on-device speech model is
**Moonshine-Tiny v2** (English, ~27M parameters, MIT license) run via
**sherpa-onnx** — it replaced an earlier whisper.cpp prototype because
it is smaller, faster, and more accurate at that size. Inference is
done with the `com.google.ai.edge.litertlm` API (`Engine`,
`Conversation`, `ConversationConfig`, `SamplerConfig`,
`MessageCallback`). There is no server call anywhere in the generation
path — the only network use in the full app is the first-run model
download (no auth required), after which the app is fully offline. The
in-tree code comments still say "E4B" in places; those are stale
historical notes — the authoritative model identifier is the
`gemma-4-E2B-it` constant in the full app's `BidetModelProvider`.

## Where to read the Gemma 4 code (start here)

| File | What it shows |
| --- | --- |
| [`BidetSharedLiteRtEngineProvider.kt`](android/src/main/java/com/google/ai/edge/gallery/bidet/llm/BidetSharedLiteRtEngineProvider.kt) | The single shared LiteRT-LM `Engine`. NPU-then-CPU backend selection on Tensor G3, audio-vs-text-first acquisition, the Idle→Loading→Ready state machine, why one process holds exactly one engine against a multi-GB model. |
| [`LiteRtBidetGemmaClient.kt`](android/src/main/java/com/google/ai/edge/gallery/bidet/ui/LiteRtBidetGemmaClient.kt) | The actual Gemma 4 text-inference call: fresh `Conversation` per request, `systemInstruction`, sampler config, streaming callback, the on-device context-budget tuning notes. |
| [`BidetGemmaClient.kt`](android/src/main/java/com/google/ai/edge/gallery/bidet/ui/BidetGemmaClient.kt) | The thin one-shot interface the UI talks to. |
| [`GemmaAudioEngine.kt`](android/src/main/java/com/google/ai/edge/gallery/bidet/transcription/GemmaAudioEngine.kt) | Gemma 4's *built-in audio encoder* used directly via LiteRT-LM: PCM→WAV wrapping, per-chunk Conversation, cancellation that frees the native run. (The shipped live-STT path uses Moonshine; this is the integrated single-model path, kept exercise-able.) |
| [`TranscriptionEngine.kt`](android/src/main/java/com/google/ai/edge/gallery/bidet/transcription/TranscriptionEngine.kt) | The engine interface + why the shipped build routes live STT to a small dedicated model and reserves Gemma for the language work. |
| [`CleanGenerationService.kt`](android/src/main/java/com/google/ai/edge/gallery/bidet/service/CleanGenerationService.kt) | The foreground service that runs the on-device Gemma generation pass after recording. |
| [`ChunkCleaner.kt`](android/src/main/java/com/google/ai/edge/gallery/bidet/cleaning/ChunkCleaner.kt) / [`RawChunker.kt`](android/src/main/java/com/google/ai/edge/gallery/bidet/cleaning/RawChunker.kt) | How long transcripts are chunked to fit the on-device decode budget. |
| [`GalleryApplication.kt`](android/src/main/java/com/google/ai/edge/gallery/GalleryApplication.kt) | App wiring: zero telemetry (Firebase removed), lazy Gemma load. |
| [`android/src/test/...`](android/src/test/java/com/google/ai/edge/gallery/bidet) | Pure-JVM unit tests pinning the engine state machine, NPU→CPU fallback, init-gate, and chunk-sizing math. |

## On-device, honestly stated

- **All LLM inference runs locally** on the phone. The transcript and
  the cleaned output are produced by Gemma 4 on the device's own CPU
  (with an NPU attempt first on Tensor G3).
- **Microphone audio never leaves the phone.** There is no telemetry,
  no analytics, no phone-home, no cloud-LLM fallback. Firebase is
  removed from the full app (see `GalleryApplication.kt`).
- **Target device is a 3-year-old phone** — a Pixel 8 Pro (Tensor G3).
  The code comments document the real engineering this required:
  CPU-backend fallback because that chip has no usable OpenCL path, a
  conservative context budget because a bigger KV cache was
  *memory-bandwidth-slower* on this hardware, one shared engine
  because two copies of a multi-GB model OOM the process.
- **Cleaning takes a few minutes on-device.** That latency is real and
  accepted — it's the honest cost of running a real LLM on a phone with
  nothing in the cloud. Live ASR is near-instant; the Gemma pass is the
  slow part and runs lazily after recording.

## Status of the per-speaker fine-tune (not shipped)

Bidet AI uses an off-the-shelf small ASR model as its shipped default.
A separate, **experimental, in-progress** effort is exploring a
per-speaker LoRA adapter to reduce word-error-rate for voices that an
average web-trained model handles poorly. **This is not part of the
shipped app and is not a finished result.** It is mentioned here only
so the README is complete; nothing in this repository depends on it and
no fine-tuned model is claimed as working or included.

## Build

This extract is for **reading the Gemma 4 implementation**, not for a
one-command build — the curated files reference classes (UI, storage,
download, branding) that live in the full forked tree and are
intentionally not vendored here. See [`BUILD.md`](BUILD.md) for how the
full app is assembled (Gradle product flavors, LiteRT-LM dependency,
model download) and how these files fit into it. Every file keeps its
original package path (`com.google.ai.edge.gallery.bidet.*`) so it maps
1:1 onto the full project.

## License & attribution

Released under the **Apache License, Version 2.0** — see
[`LICENSE`](LICENSE) and [`NOTICE`](NOTICE). The full app forks
[google-ai-edge/gallery](https://github.com/google-ai-edge/gallery)
(Apache 2.0); see [`UPSTREAM_GALLERY_SHA.md`](UPSTREAM_GALLERY_SHA.md).

The **Gemma 4** model is provided under and subject to the Gemma Terms
of Use at [ai.google.dev/gemma/terms](https://ai.google.dev/gemma/terms)
— see [`GEMMA_TERMS.md`](GEMMA_TERMS.md). The full app shows a first-run
consent gate enforcing this in-app.
