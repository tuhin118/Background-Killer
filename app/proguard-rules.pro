# Add project-specific ProGuard/R8 keep rules here.
# These are applied on top of the bundled defaults (proguard-android-optimize.txt) when the
# build type has minifyEnabled = true.

# Keep Shizuku UserService and AIDL interface for remote privileged process instantiation
-keep class com.example.backgroundkiller.ShizukuShellService {
    public <init>(...);
    *;
}
-keep interface com.example.backgroundkiller.IShizukuShellService { *; }
-keep class com.example.backgroundkiller.IShizukuShellService$Stub { *; }
-keep class com.example.backgroundkiller.IShizukuShellService$Stub$Proxy { *; }

# Keep Shizuku API & Provider binder classes
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
