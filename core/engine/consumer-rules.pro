# native/jni 가 이름으로 찾는 것들.
-keep class app.malgyeol.core.engine.jni.NativeEngineException { <init>(int, java.lang.String); }
-keep interface app.malgyeol.core.engine.jni.PieceSink { *; }
-keep class app.malgyeol.core.engine.jni.*Native { native <methods>; }
