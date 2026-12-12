# R8 rules for the Design Prototype Workshop handset app.
#
# DELIBERATELY SHORT, and that is the point rather than an omission. Every library this app uses
# that is reached reflectively already SHIPS ITS OWN consumer rules inside its artifact, and R8
# applies those automatically:
#
#   kotlinx-serialization-core-jvm-1.11.0.jar META-INF/proguard/kotlinx-serialization-common.pro
#                                             META-INF/com.android.tools/{proguard,r8}/…
#   retrofit-3.0.0.jar                        META-INF/proguard/retrofit2.pro
#   okhttp-android-5.5.0.aar                  proguard.txt (-dontwarn only; OkHttp needs no keep)
#
# (verified by unzipping them, not assumed — re-read on 2026-10-09 for these versions; until then
# the list named kotlinx-serialization 1.7.3, retrofit 2.11.0 and okhttp 4.12.0, which shipped the
# same rules). Compose's rules come with AGP. Copying those rules in here would create a SECOND copy
# that silently goes stale the next time a dependency is upgraded, which is the failure this file
# exists to avoid rather than cause.
#
# What remains below is only what is specific to THIS application — and one global switch.

# ── R8 optimisation stays OFF, as it always has been here ──────────────────────────────────────
#
# Until 2026-10-09 the release build named AGP's `proguard-android.txt`, which is AGP's common rules
# plus this one line. AGP 9 refuses that file outright and its own error message prescribes the
# replacement: name `proguard-android-optimize.txt` (the same common rules plus
# `-allowaccessmodification`) and put `-dontoptimize` in the app's own file. So R8 still shrinks and
# obfuscates and does not optimise, as before; what the optimize baseline adds is leave to widen
# member access where that lets R8 move a class while it renames. Deleting this line is the
# decision to optimise, and it belongs with a release build run on a handset — see the
# `proguardFiles` comment in `build.gradle.kts`.
-dontoptimize

# ── Our own serialized wire types ───────────────────────────────────────────────────────────────
#
# kotlinx's own rules keep the `$$serializer` machinery generically, and in a correct build that is
# enough. This is the belt to that braces, and it is here because of what the failure looks like: a
# stripped serializer does not fail at build time or at start-up — it throws
# `SerializationException` the first time a designer syncs, in a village, with a stage full of a
# day's fieldwork behind it, on a build that installed and ran fine on a desk. The cost of keeping
# 12 data-holder classes is a few kilobytes; the cost of being wrong is a day's work that cannot be
# sent.
-keepclassmembers @kotlinx.serialization.Serializable class com.designprototype.workshop.** {
    *** Companion;
    *** INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.designprototype.workshop.**$$serializer { *; }
-keepclasseswithmembers class com.designprototype.workshop.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# ── Retrofit service interfaces ─────────────────────────────────────────────────────────────────
#
# Reached through `Retrofit.create(WorkshopRepositoryApi::class.java)` (`ApiClient.create`) and
# `.create(SttProviderApi::class.java)` (TranscriptionProviders.kt:168) — a dynamic proxy, so
# nothing statically calls these methods and R8 cannot see that they are used. Retrofit's own rules
# cover the annotations and the generic signatures; this covers two of OUR interfaces by name.
#
# THERE ARE SEVEN, NOT TWO (counted 2026-10-09): UsageApi, DwReportHistoryApi, DwAsrModelEndpointApi,
# DwJoinCardApi and DwWorkshopJoinApi are created the same way and named nowhere here. What keeps
# them is Retrofit 3.0.0's own `-if interface * { @retrofit2.http.* <methods>; }
# -keep,allowobfuscation interface <1>`, and the R8 release build of that day was read for all seven,
# methods included, before it was launched on the API 37 emulator (android-emulator.yml's temporary
# release-smoke job, docs/CI.md §1.5). The two lines below are belt and braces, not the only brace.
-keep,allowobfuscation interface com.designprototype.workshop.data.WorkshopRepositoryApi { *; }
-keep,allowobfuscation interface com.designprototype.workshop.ui.SttProviderApi { *; }

# ── ML Kit's own components, which are found by NAME out of the merged manifest ─────────────────
#
# THE ONE RULE IN THIS FILE THAT COVERS SOMEBODY ELSE'S LIBRARY, and it is here because ML Kit does
# not ship it and R8 cannot possibly infer it. ML Kit boots by reading `<meta-data>` entries off its
# own `MlKitComponentDiscoveryService` and calling `Class.forName` on the class names spelled inside
# the meta-data KEY. Three of them are pulled in by `com.google.mlkit:text-recognition`:
#
#   com.google.mlkit.common.internal.CommonComponentRegistrar        (com.google.mlkit:common)
#   com.google.mlkit.vision.common.internal.VisionCommonRegistrar    (com.google.mlkit:vision-common)
#   com.google.mlkit.vision.text.internal.TextRegistrar              (play-services-mlkit-text-recognition-common)
#
# Nothing in this application, or in ML Kit, references any of them from code. AGP keeps the SERVICE
# — it is an `android:name` on a manifest component — but a class name that appears only inside a
# meta-data attribute is a string, and R8 does not read strings.
#
# BELT AND BRACES, NOT THE ONLY BRACE — and the earlier version of this comment was wrong about that.
# It claimed that "every proguard.txt in the resolved ML Kit graph was read ... none of them keeps a
# ComponentRegistrar". One does. `com.google.firebase:firebase-components:16.1.0` sits squarely
# inside this graph — `play-services-mlkit-text-recognition-common`, `com.google.mlkit:common` and
# `com.google.mlkit:vision-common` each depend on it (`:app:dependencies --configuration
# releaseRuntimeClasspath`) — and its consumer `proguard.txt` is three lines, of which the third is:
#
#     -keep class * implements com.google.firebase.components.ComponentRegistrar
#
# Read out of the release build's OWN merged configuration rather than from the cache alone:
# `app/build/outputs/mapping/release/configuration.txt` carries it under the
# `firebase-components-16.1.0/proguard.txt` banner. So the registrars would have survived R8 without
# anything in this file, and the claim that they would not was not checked as thoroughly as it said
# it was.
#
# THE RULE STAYS, for the one thing the library rule does not say. `-keep class *` with no member
# specification keeps the class; ML Kit reaches these through `Class.forName(name).newInstance()`,
# which needs the NO-ARG CONSTRUCTOR as well, and that is what the body below adds. Keeping a
# constructor that would probably have survived anyway costs nothing measurable; discovering in a
# courtyard that it did not would cost the whole feature. What it must not do is claim to be the
# only thing standing between this build and a crash.
#
# Confirmed in the release build's own output, not asserted: `r8-kept.txt` (`-printseeds`) lists all
# three classes AND their no-arg constructors, `mapping.txt` maps each to ITSELF (so `Class.forName`
# still finds them by name), and `r8-removed.txt` shows only a synthetic `int zza` trimmed from each.
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    <init>();
}

# ── The sherpa-onnx speech engine, kept whole, BEFORE the first release build ───────────────────
#
# THIS RULE IS THE ONE `docs/ASR-RUNTIME-MEASUREMENT.md` §4 AND `docs/ASR-RUNTIME-DOWNLOAD-CONTRACT.md`
# §8 BOTH ORDERED TO EXIST BEFORE A RELEASE BUILD IS EVER RUN, and it is added in the same pass that
# put the AAR on the compile classpath, for the reason those documents give: R8 removed **all 123**
# `com.k2fsa.sherpa.onnx` classes WHOLE when the AAR was on the classpath with nothing calling it —
# zero kept with members trimmed, zero occurrences of `k2fsa` in `mapping.txt`. That was harmless
# while nothing called the binding. It stops being harmless the moment something does, and the
# failure it produces is the worst-shaped one this project has: a release build that fails at
# `ClassNotFoundException` or `UnsatisfiedLinkError` exactly where the debug build transcribed
# perfectly — in a courtyard, on a handset nobody can attach a debugger to.
#
# TWO SEPARATE THINGS HAVE TO BE KEPT AND R8 CAN INFER NEITHER.
#
#  1. THE CLASSES AND THEIR FIELDS. The JNI side does not call Kotlin getters — it reads the config
#     objects' FIELDS by name through `GetFieldID`, and it stores the native handle back into
#     `OfflineRecognizer.ptr` and `OfflineStream.ptr` the same way. A renamed or removed field is
#     not a link error; it is a `NoSuchFieldError` or, worse, a silently misread config. `{ *; }`
#     keeps members as well as the class, which a bare `-keep class` would not.
#  2. THE NATIVE METHODS' NAMES. `libsherpa-onnx-jni.so` resolves its entry points by the mangled
#     name `Java_com_k2fsa_sherpa_onnx_<Class>_<method>`, so the class name, the package and the
#     method name are all load-bearing STRINGS on the C++ side. `-keepclasseswithmembernames` is the
#     rule that says "you may remove this if it is unused, but you may not rename it".
#
# THE PACKAGE IS KEPT WHOLE RATHER THAN CLASS BY CLASS, deliberately. A narrower list would have to
# be revised every time this app reaches one more part of the engine — and the failure mode of
# forgetting is not a compile error but the courtyard crash above. The cost is bounded and measured:
# that same §4 reading says the whole binding is a 238,043-byte `classes.jar` which cost **160 bytes
# of dex** when R8 deleted all of it, so keeping every class of it back is worth tens of kilobytes
# against a 26 MB APK. Native code is not shrunk by R8 at all, so none of the 39.8 MB is affected.
#
# HOW TO CHECK IT WORKED, and it must be checked rather than trusted: after `assembleRelease`,
# `grep -c k2fsa app/build/outputs/mapping/release/mapping.txt` must now be non-zero — it was
# exactly zero in both of the readings the two documents record.
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keepclasseswithmembernames class com.k2fsa.sherpa.onnx.** {
    native <methods>;
}

# ── LiteRT-LM, the Tier 2 language-model runtime, kept whole for the sherpa-onnx reasons ──────────
#
# `liblitertlm_jni.so` resolves `Java_com_google_ai_edge_litertlm_*` by name and constructs/reads the
# config and message classes from native code, and the Kotlin side serialises tool and message JSON
# through gson by reflection. The AAR ships no consumer rules (0.18.0 has no `proguard.txt`), so the
# package is kept whole: it is ~0.5 MB of dex against 21.5 MB of native code R8 cannot touch anyway.
-keep class com.google.ai.edge.litertlm.** { *; }
-keepclasseswithmembernames class com.google.ai.edge.litertlm.** {
    native <methods>;
}
-keepattributes Signature,*Annotation*
-dontwarn com.google.ai.edge.litertlm.**

# ── What R8 removed, written down where a human can read it ─────────────────────────────────────
#
# Not diagnostics for their own sake: the ONLY way to check a shrunk build without a device is to
# read what was dropped and confirm nothing load-bearing is in the list. `mapping.txt` is also the
# file a future crash report has to be de-obfuscated against, and a release whose mapping was not
# kept is a stack trace nobody can read.
-printusage build/outputs/mapping/release/r8-removed.txt
-printseeds build/outputs/mapping/release/r8-kept.txt

# ─────────────────────────────────────────────────────────────────────────────────────────────────
# CREDENTIAL MANAGER — WITHOUT THIS, GOOGLE SIGN-IN FAILS ON EVERY RELEASE BUILD WITH
# "no credentials available", AND NOTHING IN THE BUILD SAYS SO.
#
# Measured on the first published release (0.0.1, 2026-08-23): R8 removed 137 classes under
# `androidx.credentials.playservices` outright, including
# `CredentialProviderPlayServicesImpl` — and a raw string search of the shipped APK found neither
# `credentials/playservices` nor that class name anywhere in it.
#
# That class is the whole failure. `CredentialManager.create(...)` does not link against its provider;
# it resolves one AT RUNTIME BY NAME. R8 cannot see that reference, so with no keep rule the provider
# is unreachable code and gets deleted. `getCredential` then finds no provider at all and throws
# `NoCredentialException`, whose message is the string the owner reported: "no credentials available".
#
# It is invisible in every check this project runs. `assembleRelease` succeeds, `lintVital` is happy,
# the JVM tests never touch Credential Manager, and the debug build works perfectly because
# `isMinifyEnabled = false` there. The comment at the top of `buildTypes.release` predicted precisely
# this class of defect — "R8's failure mode is not a compile error … verifying it requires a device"
# — and this is the first instance of it to reach a published build.
#
# These are Google's documented rules for the library, not a guess. The `-if` form keeps them
# conditional, so an app that stops using Credential Manager stops paying for them.
-if class androidx.credentials.CredentialManager
-keep class androidx.credentials.playservices.** { *; }

# The Google ID option/credential types travel as Bundle keys and are built through reflection-adjacent
# Builder chains. R8 kept the classes but stripped members from all fifteen of them; keeping them whole
# costs a few kilobytes and removes a second way for this to fail silently at a sign-in screen.
-keep class com.google.android.libraries.identity.googleid.** { *; }

# anyascii (data/Naming.kt) reads its tables as resources next to its own class: keep the class
# and its package name so the lookup still finds them after shrinking.
-keeppackagenames com.anyascii
-keep class com.anyascii.** { *; }

-keep class ai.onnxruntime.** { *; }
