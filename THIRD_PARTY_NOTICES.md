# Third-party notices

TinyDictate's own code is under the [MIT License](LICENSE). It builds on:

| Project | Used for | License |
| --- | --- | --- |
| [TinyASR](https://github.com/dkaraush/tinyasr) and its [models](https://huggingface.co/TelegramMessenger/TinyASR) | Speech recognition, language detection, paragraphs | Apache 2.0 |
| [Sherpa-ONNX](https://github.com/k2-fsa/sherpa-onnx) and [ONNX Runtime](https://github.com/microsoft/onnxruntime) | Optional on-device ASR models (Parakeet, SenseVoice, Moonshine, Canary, GigaAM, Whisper) | Apache 2.0 / MIT |
| [Silero VAD](https://github.com/snakers4/silero-vad) | Detecting speech and pauses | MIT |
| [Expo](https://github.com/expo/expo) and [React Native](https://github.com/facebook/react-native) | App framework | MIT |
| [Material Icons](https://github.com/google/material-design-icons) | Keyboard icons | Apache 2.0 |
| [Ionicons](https://github.com/ionic-team/ionicons) | App icons | MIT |

`tinyasr.h` and `tinylid.h` in `modules/tinyasr-native/android/src/main/cpp/include/` are copied
from TinyASR. The models are downloaded by the app and are not part of this repository.
