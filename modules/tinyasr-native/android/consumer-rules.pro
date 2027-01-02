# Keep TinyASR JNI bindings, Sherpa-ONNX JNI classes, Expo module, Voice IME, RecognitionService, and File Service under R8/ProGuard
-keep class expo.modules.tinyasr.engine.TinyAsrNative { *; }
-keep class expo.modules.tinyasr.TinyAsrExpoModule { *; }
-keep class expo.modules.tinyasr.ime.TinyDictateImeService { *; }
-keep class expo.modules.tinyasr.recognition.TinyDictateRecognitionService { *; }
-keep class expo.modules.tinyasr.bubble.FloatingButtonService { *; }
-keep class expo.modules.tinyasr.file.AudioTranscriptionService { *; }
-keep class com.k2fsa.sherpa.onnx.** { *; }
