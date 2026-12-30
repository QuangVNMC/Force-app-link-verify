# Xposed module entry point: keep class + overridden libXposed callbacks (invoked by the framework).
-keep,allowoptimization public class * extends io.github.libxposed.api.XposedModule {
    public <init>();
    public *;
}

# AndroidManifest components are instantiated by the framework by name.
-keep,allowoptimization public class io.github.quangvnmc.applinkverify.SettingsActivity { *; }
-keep,allowoptimization public class io.github.quangvnmc.applinkverify.ConfigProvider { *; }

-dontwarn io.github.libxposed.annotation.**
