# Mmeslay for Android

Kabyle speech to text, entirely on the phone. It uses the models from
[Mmeslay-streaming](https://github.com/G1ya777/Mmeslay-streaming) and runs them with
[sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx). Android 6.0 or newer, 32- and 64-bit ARM.

## Get the APK

Every push to `main` builds the app on GitHub (see the **Actions** tab) and publishes the APK
under **Releases**. The build downloads the models and sherpa-onnx and checks their SHA-256.

To build on a computer with JDK 17 and the Android SDK: `./gradlew assembleRelease`.

## How it works

| | Streaming | Causal and audio files |
|---|---|---|
| Model | chunk 32, left context 128 | chunk 64, left context 256 |
| New text every | 0.64 s | 1.28 s, shown at the end for recordings |

| Speed | Search | Language model |
|---|---|---|
| Accurate (default) | beam, 4 paths | yes, scale 0.2 |
| Balanced | beam, 2 paths | yes, scale 0.2 |
| Fast | greedy | no |

- The microphone writes a WAV file and a second thread transcribes that file as it grows. A slow
  phone falls behind and catches up; it never drops audio.
- Audio files are decoded, mixed to mono and resampled to 16 kHz, then take the same path.
- A pause of 2 s (or 1 s after 20 s of speech) resets the search. If the model was in the middle of
  a word, the two halves are joined again.
- The models are copied out of the APK on first use. Do not change this to load from the assets:
  sherpa-onnx 1.13.6 then ignores the language model without a warning.

| File | What it does |
|---|---|
| `Core.kt` | Resampler, WAV file, transcript, transcription loop. No Android code; unit tested |
| `Engine.kt` | Model settings and speed levels |
| `Job.kt`, `AudioImport.kt` | Recording, decoding of audio files |
| `RecorderService.kt` | Keeps working with the screen off |
| `Store.kt` | Notes and history |
| `MainActivity.kt`, `RecordPane.kt`, `NotesPane.kt`, `Ui.kt` | Screens |

To use new models, change the addresses and checksums in `app/build.gradle.kts`.

## Signing

`app/signing.p12` and its password are in this repository so that each build installs over the last
one. Anyone who can see the repository can sign with it. Use a private key before publishing on a
store.

## Credits

Coded with Claude (Anthropic). Models: see the Mmeslay-streaming README for data and licences
(Common Voice, Tatoeba CC BY 2.0 FR, MUSAN, LibriSpeech). sherpa-onnx, ONNX Runtime and the
Material icons are under Apache 2.0 or MIT licences.
