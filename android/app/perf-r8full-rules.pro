-keepclassmembers @kotlinx.serialization.Serializable class com.designprototype.workshop.** {
    *** Companion;
    *** INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.designprototype.workshop.**$$serializer { *; }
-keepclasseswithmembers class com.designprototype.workshop.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,allowobfuscation interface com.designprototype.workshop.data.WorkshopRepositoryApi { *; }
-keep,allowobfuscation interface com.designprototype.workshop.ui.SttProviderApi { *; }
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    <init>();
}
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keepclasseswithmembernames class com.k2fsa.sherpa.onnx.** {
    native <methods>;
}
-keep class com.google.ai.edge.litertlm.** { *; }
-keepclasseswithmembernames class com.google.ai.edge.litertlm.** {
    native <methods>;
}
-keepattributes Signature,*Annotation*
-dontwarn com.google.ai.edge.litertlm.**
-if class androidx.credentials.CredentialManager
-keep class androidx.credentials.playservices.** { *; }
-keep class com.google.android.libraries.identity.googleid.** { *; }
-keeppackagenames com.anyascii
-keep class com.anyascii.** { *; }
-keep class ai.onnxruntime.** { *; }
