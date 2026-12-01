# Modern Xposed API annotations are compile-time only.
-dontwarn io.github.libxposed.annotation.**

# LSPosed loads this class from META-INF/xposed/java_init.list, outside the
# application's call graph. Keep its name and framework callbacks unchanged;
# do not rely on R8 rewriting the Java entry resource.
-keep public class io.github.watchlink.xposed.WatchLinkModule {
    public <init>();
    public void onModuleLoaded(...);
    public void onPackageReady(...);
    public boolean onHotReloading(...);
    public void onHotReloaded(...);
}
