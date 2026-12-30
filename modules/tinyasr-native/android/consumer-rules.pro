# Keep TinyASR JNI bindings, Expo module, Voice IME, and RecognitionService under R8/ProGuard
-keep class expo.modules.tinyasr.engine.TinyAsrNative { *; }
-keep class expo.modules.tinyasr.TinyAsrExpoModule { *; }
-keep class expo.modules.tinyasr.ime.TinyDictateImeService { *; }
-keep class expo.modules.tinyasr.recognition.TinyDictateRecognitionService { *; }
