# Upstream attribution

The full Bidet AI Android app forks **google-ai-edge/gallery**
(Apache License 2.0) and extends its on-device Gemma path into the
Bidet AI brain-dump pipeline (continuous chunked capture, on-device
ASR, and Gemma 4 E2B/E4B restructuring via LiteRT-LM).

| Field            | Value                                                |
| ---------------- | ---------------------------------------------------- |
| Upstream repo    | https://github.com/google-ai-edge/gallery            |
| Pinned commit    | `ad7aad854ba34bf205922ddc12cca6cc7fb4f0ae`           |
| Commit date      | 2026-05-07                                           |
| Upstream license | Apache 2.0 (see `LICENSE`, attribution in `NOTICE`)  |

All upstream files retain the original Apache 2.0 license. Modified
files in the full tree carry a
`Modifications Copyright 2026 Bidet AI contributors. Changed: ...`
line below the upstream copyright header, per Apache 2.0 §4(b).

The files in this repository are the Bidet-authored extensions (the
`com.google.ai.edge.gallery.bidet.*` packages and the modified
`GalleryApplication.kt`), published as a focused, public extract so the
on-device Gemma 4 integration can be reviewed directly.
