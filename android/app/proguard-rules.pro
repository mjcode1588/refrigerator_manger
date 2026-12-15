# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions, RuntimeVisibleAnnotations
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.fridge.manager.**$$serializer { *; }
-keepclassmembers class com.fridge.manager.** { *** Companion; }
-keepclasseswithmembers class com.fridge.manager.** { kotlinx.serialization.KSerializer serializer(...); }

# Retrofit / OkHttp
-keepattributes RuntimeVisibleParameterAnnotations, AnnotationDefault
-keep,allowobfuscation,allowshrinking interface retrofit2.Call
-keep,allowobfuscation,allowshrinking class retrofit2.Response
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation
-keepclasseswithmembers class * { @retrofit2.http.* <methods>; }
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Phase 105: 진단 보고·연결 확인 문구가 javaClass.simpleName을 쓰므로 예외 클래스 이름은 유지
-keepnames class * extends java.lang.Throwable

# Phase 121: 릴리스에서 android.util.Log v·d·i·w 호출 제거(예외 전체·내부 정보가 logcat에 남지 않게). e는 유지.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
}
