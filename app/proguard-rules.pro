# sherpa-onnx and ONNX Runtime use JNI. Keep their classes.
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class ai.onnxruntime.** { *; }
-dontwarn org.apache.commons.**
