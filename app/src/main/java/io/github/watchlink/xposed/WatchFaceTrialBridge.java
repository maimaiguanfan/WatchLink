package io.github.watchlink.xposed;

import android.app.Application;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.net.Uri;
import android.os.Environment;
import android.provider.DocumentsContract;
import io.github.watchlink.alarm.probe.ProbeLog;
import io.github.watchlink.setup.WatchLinkPrefs;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * Merges HookUtils' watch-face trial helpers into WatchLink for Health main process:
 * 1. force-enables the trial entry (HwWatchFaceTryOutManager support + BtManager support)
 *    and turns the start-trial click into dealTryoutWatchPaidSuccess;
 * 2. saves the decrypted .hwt before FilePuller deletes the downloaded temporary file.
 * No version warning or "ID is 0" dialog is installed.
 */
final class WatchFaceTrialBridge implements AutoCloseable {
    private final HealthPurificationBridge host;
    private final Application application;
    private final SharedPreferences remote;
    private final SharedPreferences.OnSharedPreferenceChangeListener listener;
    private final String[] sources;
    private volatile boolean closed;
    private volatile boolean forceTrialEnabled;
    private volatile boolean dumpEnabled;
    private volatile String dumpDirUri = "";

    WatchFaceTrialBridge(HealthPurificationBridge host, Application app, SharedPreferences remote) {
        this.host = host;
        this.application = app;
        this.remote = remote;
        this.sources = extractSources(app.getApplicationInfo());
        this.listener = (prefs, key) -> {
            if (closed) return;
            if (key == null
                    || WatchLinkPrefs.KEY_WATCHFACE_FORCE_TRIAL_ENABLED.equals(key)
                    || WatchLinkPrefs.KEY_WATCHFACE_DUMP_ENABLED.equals(key)
                    || WatchLinkPrefs.KEY_WATCHFACE_DUMP_DIR.equals(key)) {
                refresh();
            }
        };
        refresh();
    }

    void install() {
        synchronized (this) {
            if (closed) return;
            if (remote != null) {
                try { remote.registerOnSharedPreferenceChangeListener(listener); }
                catch (RuntimeException error) { host.failure("WATCHFACE_PREFS_LISTENER", error); }
            }
        }
        refresh();
        if (closed) return;
        try {
            ApkSymbolCache cache = new ApkSymbolCache(application, "watchface");
            WatchFaceSymbolResolver.Symbols symbols =
                    WatchFaceSymbolResolver.resolve(host.loader, cache, sources);
            if (symbols == null) {
                host.failure("WATCHFACE_SYMBOLS", new NoSuchMethodException("WatchFace symbols unavailable"));
                return;
            }
            ProbeLog.info("HEALTH_PURIFY_WATCHFACE_SYMBOLS source=" + symbols.source());
            if (closed) return;
            host.attempt("WATCHFACE_FORCE_TRIAL_START", () -> installForceTrial(symbols));
            host.attempt("WATCHFACE_FORCE_TRIAL_SUPPORT", () -> installForceSupport(symbols));
            host.attempt("WATCHFACE_DUMP", () -> installDump(symbols));
        } catch (RuntimeException | LinkageError error) {
            host.failure("WATCHFACE_RESOLVE", error);
        }
    }

    private void installForceTrial(WatchFaceSymbolResolver.Symbols symbols) throws ReflectiveOperationException {
        if (empty(symbols.tryOutClass()) || empty(symbols.startMethod()) || empty(symbols.paidMethod()))
            throw new NoSuchMethodException("Watchface force-trial symbols unavailable");
        Class<?> beanType = host.type("com.huawei.watchface.mvp.model.datatype.TryoutBean");
        Method start = host.method(symbols.tryOutClass(), symbols.startMethod(), void.class, beanType);
        Method paid = host.method(symbols.tryOutClass(), symbols.paidMethod(), void.class,
                String.class, String.class);
        Method getId = host.method("com.huawei.watchface.mvp.model.datatype.TryoutBean",
                "getTryOutHiTopId", String.class);
        Method getVersion = host.method("com.huawei.watchface.mvp.model.datatype.TryoutBean",
                "getVersion", String.class);
        host.add(start, "watchface.force_trial.start", chain -> {
            if (closed || !forceTrialEnabled) return chain.proceed();
            Object bean = chain.getArg(0);
            try {
                Object id = getId.invoke(bean);
                Object version = getVersion.invoke(bean);
                if (!(id instanceof String) || !(version instanceof String)) return chain.proceed();
                paid.invoke(chain.getThisObject(), id, version);
                host.hit("watchface_force_trial");
                return null;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                host.failure("WATCHFACE_FORCE_TRIAL_CALL", error);
                return chain.proceed();
            }
        }, true);
    }

    private void installForceSupport(WatchFaceSymbolResolver.Symbols symbols) throws ReflectiveOperationException {
        if (empty(symbols.tryOutClass()) || empty(symbols.supportMethod())
                || empty(symbols.btManagerClass()) || empty(symbols.btSupportMethod()))
            throw new NoSuchMethodException("Watchface try-out support symbols unavailable");
        Method systemSupport = host.method(symbols.tryOutClass(), symbols.supportMethod(), boolean.class);
        Method btSupport = host.method(symbols.btManagerClass(), symbols.btSupportMethod(), boolean.class);
        host.add(systemSupport, "watchface.force_trial.system_support", chain -> {
            if (closed || !forceTrialEnabled) return chain.proceed();
            host.hit("watchface_trial_system_support");
            return Boolean.TRUE;
        }, true);
        host.add(btSupport, "watchface.force_trial.bt_support", chain -> {
            if (closed || !forceTrialEnabled) return chain.proceed();
            host.hit("watchface_trial_bt_support");
            return Boolean.TRUE;
        }, true);
    }

    private void installDump(WatchFaceSymbolResolver.Symbols symbols) throws ReflectiveOperationException {
        if (empty(symbols.filePullerClass()) || empty(symbols.deleteFileMethod())
                || empty(symbols.decryptClass()) || empty(symbols.decryptMethod()))
            throw new NoSuchMethodException("Watchface dump symbols unavailable");
        Method delete = host.method(symbols.filePullerClass(), symbols.deleteFileMethod(),
                void.class, String.class);
        Method decrypt = host.method(symbols.decryptClass(), symbols.decryptMethod(),
                byte[].class, File.class);
        if (!Modifier.isStatic(decrypt.getModifiers()))
            throw new NoSuchMethodException("Watchface decrypt method is not static");
        host.add(delete, "watchface.dump.delete", chain -> {
            if (!closed && dumpEnabled) {
                Object arg = chain.getArg(0);
                if (arg instanceof String path) {
                    try {
                        dumpWatchFace(path, decrypt);
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError | IOException error) {
                        host.failure("WATCHFACE_DUMP", error);
                    }
                }
            }
            return chain.proceed();
        }, true);
    }

    private void dumpWatchFace(String path, Method decrypt)
            throws ReflectiveOperationException, IOException {
        if (path == null || path.isEmpty()) return;
        File source = new File(path);
        if (!source.isFile() || source.length() <= 0) return;
        String name = source.getName();
        if (name.isEmpty()) return;
        String outputName;
        if (name.endsWith(".tmp") && name.length() > 4) {
            outputName = name.substring(0, name.length() - 4) + ".hwt";
        } else if (name.endsWith(".hwt")) {
            outputName = name;
        } else {
            outputName = name + ".hwt";
        }
        File directory = resolveTreeDirectory(dumpDirUri);
        if (directory == null) {
            host.event("WATCHFACE_DUMP_UNSUPPORTED_DIR");
            return;
        }
        if (!directory.exists() && !directory.mkdirs()) {
            host.event("WATCHFACE_DUMP_MKDIR_FAILED");
            return;
        }
        byte[] bytes = (byte[]) decrypt.invoke(null, source);
        if (bytes == null || bytes.length == 0) {
            host.event("WATCHFACE_DUMP_EMPTY");
            return;
        }
        File temp = new File(directory, outputName + ".part");
        try (FileOutputStream out = new FileOutputStream(temp)) {
            out.write(bytes);
        }
        File target = new File(directory, outputName);
        if (target.exists() && !target.delete()) {
            temp.delete();
            host.event("WATCHFACE_DUMP_REPLACE_FAILED");
            return;
        }
        if (!temp.renameTo(target)) {
            temp.delete();
            host.event("WATCHFACE_DUMP_RENAME_FAILED");
            return;
        }
        host.event("WATCHFACE_DUMP_OK file=" + outputName);
    }

    private void refresh() {
        if (closed) return;
        boolean forceTrial = false;
        boolean dump = false;
        String directory = "";
        if (remote != null) {
            try {
                forceTrial = remote.getBoolean(WatchLinkPrefs.KEY_WATCHFACE_FORCE_TRIAL_ENABLED, false);
                dump = remote.getBoolean(WatchLinkPrefs.KEY_WATCHFACE_DUMP_ENABLED, false);
                String value = remote.getString(WatchLinkPrefs.KEY_WATCHFACE_DUMP_DIR, "");
                directory = value == null ? "" : value.trim();
            } catch (RuntimeException ignored) { /* Keep defaults if remote prefs are temporarily unavailable. */ }
        }
        forceTrialEnabled = forceTrial;
        dumpEnabled = dump;
        dumpDirUri = directory;
    }

    static File resolveTreeDirectory(String treeUri) {
        if (treeUri == null || treeUri.isEmpty()) return null;
        try {
            Uri uri = Uri.parse(treeUri);
            if (!"content".equals(uri.getScheme())) return null;
            String authority = uri.getAuthority();
            if ("com.android.externalstorage.documents".equals(authority)) {
                String docId = DocumentsContract.getTreeDocumentId(uri);
                if (docId == null || docId.isEmpty()) return null;
                int colon = docId.indexOf(':');
                if (colon <= 0) return null;
                String volume = docId.substring(0, colon);
                String relative = docId.substring(colon + 1);
                File root = "primary".equalsIgnoreCase(volume)
                        ? Environment.getExternalStorageDirectory()
                        : new File("/storage", volume);
                File directory = relative.isEmpty() ? root : new File(root, relative);
                return canonicalWithin(root, directory);
            }
            if ("com.android.providers.downloads.documents".equals(authority)) {
                String docId = DocumentsContract.getTreeDocumentId(uri);
                if (docId == null) return null;
                if ("downloads".equals(docId)) {
                    return Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                }
                if (docId.startsWith("raw:")) {
                    return canonicalWithin(Environment.getExternalStorageDirectory(),
                            new File(docId.substring(4)));
                }
            }
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
        return null;
    }

    private static File canonicalWithin(File root, File candidate) {
        try {
            String rootPath = root.getCanonicalPath();
            String candidatePath = candidate.getCanonicalPath();
            if (!candidatePath.equals(rootPath)
                    && !candidatePath.startsWith(rootPath + File.separator)) return null;
            return new File(candidatePath);
        } catch (IOException error) {
            return null;
        }
    }

    private static String[] extractSources(ApplicationInfo info) {
        if (info == null || info.sourceDir == null) return new String[0];
        String[] splits = info.splitSourceDirs;
        String[] out = new String[1 + (splits == null ? 0 : splits.length)];
        out[0] = info.sourceDir;
        if (splits != null) System.arraycopy(splits, 0, out, 1, splits.length);
        return out;
    }

    private static boolean empty(String value) {
        return value == null || value.isEmpty();
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        if (remote != null) {
            try { remote.unregisterOnSharedPreferenceChangeListener(listener); }
            catch (RuntimeException ignored) {}
        }
    }
}
