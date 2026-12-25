# Notices and third-party components

miladub combines the following open components and model files. Model files are not part of the
repository or APK; the app downloads them from their public release locations.

| Component | License / terms | Link |
|---|---|---|
| sherpa-onnx v1.13.5 (runtime, Amharic/Whisper/VAD/Piper TTS support) | Apache-2.0 | https://github.com/k2-fsa/sherpa-onnx |
| ONNX Runtime 1.27.0 (Android) | MIT | https://github.com/microsoft/onnxruntime |
| Whisper tiny multilingual (OpenAI), sherpa-onnx ONNX export, int8 | MIT (model weights) | https://github.com/openai/whisper , https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models |
| Whisper tiny model files in `sherpa-onnx-whisper-tiny.tar.bz2` | MIT (OpenAI Whisper) | https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models |
| Silero VAD | MIT | https://github.com/snakers4/silero-vad |
| Piper voice `fa_IR-gyro-medium` (int8) + espeak-ng data | Model card: dataset https://github.com/gyroing ; check the dataset/voice terms before redistribution. Piper is MIT. | https://github.com/rhasspy/piper , https://github.com/k2-fsa/sherpa-onnx/releases/tag/tts-models |
| eSpeak NG data (inside the Piper voice package) | GPL-3.0 (data/tool) — included only inside the downloaded voice archive, not linked into the app | https://github.com/espeak-ng/espeak-ng |
| `omid1989ahmadi/marian-en-fa` int8 ONNX (encoder, decoder, decoder-with-past, tokenizers) | MIT (model card); trained on OPUS OpenSubtitles | https://huggingface.co/omid1989ahmadi/marian-en-fa |
| Apache Commons Compress 1.26.2 | Apache-2.0 | https://commons.apache.org/proper/commons-compress/ |
| AndroidX Core, AppCompat, Activity, Lifecycle; Kotlin coroutines | Apache-2.0 | https://developer.android.com/jetpack/androidx |
| `benchmark_en.wav` (in `app/src/main/assets`) | LibriSpeech test-clean sample, CC BY 4.0 (Panayotov et al., 2015) | https://www.openslr.org/12 |

`benchmark_en.wav` is the 6.62 s sample `0.wav` from the sherpa-onnx Whisper tiny test set
(“After early nightfall, the yellow lamps would light up here and there the squalid quarter of
the brothels.”). It is used only for local benchmarking inside the app.
