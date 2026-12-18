# Release builds are minified with R8. Rules for libraries that ship consumer rules
# (Room, Hilt, WorkManager, Material, coroutines) are picked up automatically.

# --- TDLib -------------------------------------------------------------------
# TDLib's native library (JNI) builds and reads TdApi objects by class and field name, so R8 must
# not rename or strip anything here, even though the Kotlin code uses the typed classes directly.
-keep class org.drinkless.** { *; }
-dontwarn org.drinkless.**

# --- Workers -----------------------------------------------------------------
# Created by WorkManager from the class name stored in the work spec.
-keep class com.example.telegramstorage.backup.AutoBackupWorker { <init>(...); }
-keep class com.example.telegramstorage.upload.UploadWorker { <init>(...); }
-keep class com.example.telegramstorage.release.ReleaseMaintenanceWorker { <init>(...); }
-keep class com.example.telegramstorage.ocr.PhotoTextWorker { <init>(...); }
-keep class com.example.telegramstorage.share.SafeShareExpiryWorker { <init>(...); }

# --- Readable crash reports --------------------------------------------------
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod
-renamesourcefileattribute SourceFile

# --- Rust Cryptography Core (libvault_crypto.so JNI boundary) ----------------
# JNI binds native entry points by exact class/method name and throws typed Kotlin exceptions
# directly from Rust; R8 must keep these classes, methods, and constructors intact.
-keep,includedescriptorclasses class com.example.telegramstorage.vault.nativecore.NativeVaultCore { *; }
-keep class com.example.telegramstorage.vault.nativecore.VaultJniBridge { *; }
-keep interface com.example.telegramstorage.vault.nativecore.NativeVaultBackend { *; }
-keep class com.example.telegramstorage.vault.VaultTamperException { *; }
-keep class com.example.telegramstorage.vault.VaultLockedException { *; }

# --- SQLCipher (encrypted Room database) -------------------------------------
# The native library calls back into these classes by name through JNI.
-keep,includedescriptorclasses class net.zetetic.database.** { *; }
-keep,includedescriptorclasses interface net.zetetic.database.** { *; }

# --- ONNX Runtime (JNI) -------------------------------------------------------
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
