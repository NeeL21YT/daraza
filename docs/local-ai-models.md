# Daraza Local AI model downloads

Daraza does not package Gemma, Qwen, GGUF, tokenizer, or voice-model files in the APK. The core app remains usable without local AI and without an internet connection.

Settings now exposes three optional model tiers:

| Tier | Profile | Repository | Target |
|---|---|---|---|
| Lightweight | Gemma 3 270M IT GGUF | `unsloth/gemma-3-270m-it-GGUF` | 3GB+ RAM target |
| Balanced | Qwen3 0.6B GGUF | `Qwen/Qwen3-0.6B-GGUF` | 4GB+ RAM target |
| Advanced | Qwen3 1.7B GGUF | `Qwen/Qwen3-1.7B-GGUF` | 6GB+ RAM target |

The downloader queries the repository file list at download time, selects a published GGUF artifact preferring `Q4_K_M`, and stores it under the app-private `filesDir/local-models` directory. It uses a `.part` file for interrupted downloads, resumes with HTTP Range when supported, reports progress, deletes failed partial files, and verifies the repository's SHA-256 metadata when available. Users can retry, cancel, or delete installed files.

The APK contains only catalog metadata and downloader code. It does not contain model bytes. Downloading requires internet access; later inference is intended to be local-only. The native llama.cpp runtime and model loading lifecycle are deliberately not claimed as complete by this increment. The existing Gemini BYOK and Sarvam integrations remain separate and unchanged.

Users should review each model card and its applicable license/terms before downloading. Qwen's official GGUF repositories identify Apache-2.0 licensing. Gemma artifacts retain Google's Gemma terms and attribution requirements; the app does not relicense or redistribute those model files.

## Remaining local-AI work

The next increment must integrate an Android-compatible llama.cpp runtime behind a replaceable Kotlin interface, add device-memory/ABI checks, load only the selected model on demand, unload on pressure, add strict structured intent validation through the existing financial engine, and add offline sherpa-onnx/Piper voice packs as separate downloads. No model should be loaded at application startup, and no local model may write directly to Room or perform financial calculations.
