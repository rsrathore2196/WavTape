# WavTape Ai

Open **Accounts & Connections → Configure WavTape Ai** and connect your own Google AI Studio API key. Turn on the assistant to show its Home button. Use the button to speak or type a request, or select **WavTape Ai** as the recommendation provider for Home, radio and autoplay. Access depends on the Google account, project, region and quota. [Gemini API documentation](https://ai.google.dev/gemini-api/docs) · [Gemini API terms](https://ai.google.dev/gemini-api/docs/terms)

Speech recognition and synthesis run on the device. Settings commands and listening-stat summaries also run locally. Gemini receives limited music requests, public catalogue information, and coarse music preferences. The app stores the API key in encrypted storage outside backups.

In **Configure WavTape Ai**, turn on **Hey WavTape** and grant microphone access to open the assistant with your voice while using the app, including during playback. Say “Hey WavTape,” then wait for the assistant to open before speaking your request. You can separately enable the **Volume Down shortcut** and hold Volume Down while the app has focus. [User Agreement](user-agreement.md) · [Privacy Policy](privacy-policy.md)

## Speech components

| Component | Use | Upstream source and license |
| --- | --- | --- |
| Android speech APIs | On-device recognition and installed offline voices | [SpeechRecognizer](https://developer.android.com/reference/android/speech/SpeechRecognizer) · [TextToSpeech](https://developer.android.com/reference/android/speech/tts/TextToSpeech) |
| sherpa-onnx 1.12.40 | Packaged Android runtime for the optional speech packs | [Source and release](https://github.com/k2-fsa/sherpa-onnx/releases/tag/v1.12.40) · [Apache-2.0](https://github.com/k2-fsa/sherpa-onnx/blob/v1.12.40/LICENSE) |
| Quantized English Zipformer GigaSpeech | On-device wake-word detection with a single inference thread | [Model and Apache-2.0 license](https://modelscope.cn/models/pkufool/sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01) · [Keyword-spotting docs](https://k2-fsa.github.io/sherpa/onnx/kws/pretrained_models/index.html) |
| ONNX Runtime | Model inference through sherpa-onnx | [Source and MIT license](https://github.com/microsoft/onnxruntime) |
| Whisper Tiny | Offline recognition pack | [Source and MIT license](https://github.com/openai/whisper) · [Model archive](https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models) |
| Kokoro-82M | Offline voice pack | [Model and Apache-2.0 license](https://huggingface.co/hexgrad/Kokoro-82M) · [Model archive](https://github.com/k2-fsa/sherpa-onnx/releases/tag/tts-models) |
| eSpeak NG | Phonemization for the Kokoro pack | [Source revision used by sherpa-onnx](https://github.com/csukuangfj/espeak-ng/tree/f6fed6c58b5e0998b8e68c6610125e2d07d595a7) · [GPL-3.0 project](https://github.com/espeak-ng/espeak-ng) |

Gradle verifies the runtime archive against a pinned SHA-256. WavTape checks the speech packs’ sizes and SHA-256 before extraction. To download the models, tap **Download speech packs** in **Configure WavTape Ai**.
