# 打卡提醒 Release R8 / ProGuard 保活规则

# 保留行号便于排查线上崩溃堆栈
-keepattributes SourceFile,LineNumberTable
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# ------------------------------------------------------------
# kotlinx.serialization 保活（历史记录、临时日程、在线更新清单）
# ------------------------------------------------------------
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.dakareminder.app.**$$serializer { *; }
-keepclassmembers class com.dakareminder.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.dakareminder.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class com.dakareminder.app.** { *; }

# ------------------------------------------------------------
# WorkManager / Android 组件反射构造保活
# ------------------------------------------------------------
-keep class com.dakareminder.app.service.DakaWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class com.dakareminder.app.auth.** { *; }
-keep class com.dakareminder.app.provider.** { *; }

# ------------------------------------------------------------
# OkHttp / Okio 可选平台依赖抑制告警
# ------------------------------------------------------------
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
