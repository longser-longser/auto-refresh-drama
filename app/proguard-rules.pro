# Keep Shizuku UserService class and both constructors for reflection instantiation
-keep class com.autorefresh.drama.shizuku.ShellUserService {
    public <init>();
    public <init>(android.content.Context);
    public *;
}

-keep class com.autorefresh.drama.shizuku.IShellService { *; }
-keep class com.autorefresh.drama.shizuku.IShellService$Stub { *; }
-keep class com.autorefresh.drama.shizuku.IShellService$Default { *; }

-keepattributes *Annotation*
-keepclassmembers class * {
    @androidx.annotation.Keep *;
}
