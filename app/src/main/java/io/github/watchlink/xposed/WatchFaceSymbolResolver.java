package io.github.watchlink.xposed;

import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.reference.StringReference;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Modifier;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Resolves Huawei Health watch-face trial and file-puller symbols.
 * Fast path is verified against 17.0.11.300 (the fixed HookUtils mappings for
 * DrmGcmUtils_getDecryptFile and HwWatchFaceTryOutManager are built in here);
 * on a future host update it scans the APK DEX structurally and caches the result.
 */
final class WatchFaceSymbolResolver {
    static final String SCHEMA = "watchface-v1";
    private static final String D_TRYOUT_BEAN = "Lcom/huawei/watchface/mvp/model/datatype/TryoutBean;";
    private static final String D_FILE = "Ljava/io/File;";
    private static final String D_STRING = "Ljava/lang/String;";
    private static final String D_BYTES = "[B";
    private static final String D_VOID = "V";
    private static final String D_BOOLEAN = "Z";
    private static final Pattern DEX = Pattern.compile("classes(?:[2-9]|[1-9][0-9]+)?\\.dex");

    record Symbols(String tryOutClass, String startMethod, String paidMethod, String supportMethod,
                   String btManagerClass, String btSupportMethod,
                   String filePullerClass, String deleteFileMethod,
                   String decryptClass, String decryptMethod, String source) {
        boolean complete() {
            return notEmpty(tryOutClass) && notEmpty(startMethod) && notEmpty(paidMethod)
                    && notEmpty(supportMethod) && notEmpty(btManagerClass) && notEmpty(btSupportMethod)
                    && notEmpty(filePullerClass) && notEmpty(deleteFileMethod)
                    && notEmpty(decryptClass) && notEmpty(decryptMethod);
        }

        Map<String, String> toMap() {
            Map<String, String> map = new HashMap<>();
            map.put("tryOutClass", empty(tryOutClass));
            map.put("startMethod", empty(startMethod));
            map.put("paidMethod", empty(paidMethod));
            map.put("supportMethod", empty(supportMethod));
            map.put("btManagerClass", empty(btManagerClass));
            map.put("btSupportMethod", empty(btSupportMethod));
            map.put("filePullerClass", empty(filePullerClass));
            map.put("deleteFileMethod", empty(deleteFileMethod));
            map.put("decryptClass", empty(decryptClass));
            map.put("decryptMethod", empty(decryptMethod));
            return map;
        }

        static Symbols fromCache(Map<String, String> map) {
            if (map == null || map.isEmpty()) return null;
            Symbols symbols = new Symbols(map.getOrDefault("tryOutClass", ""),
                    map.getOrDefault("startMethod", ""), map.getOrDefault("paidMethod", ""),
                    map.getOrDefault("supportMethod", ""), map.getOrDefault("btManagerClass", ""),
                    map.getOrDefault("btSupportMethod", ""), map.getOrDefault("filePullerClass", ""),
                    map.getOrDefault("deleteFileMethod", ""), map.getOrDefault("decryptClass", ""),
                    map.getOrDefault("decryptMethod", ""), "CACHE");
            return symbols.complete() ? symbols : null;
        }

        private static boolean notEmpty(String value) {
            return value != null && !value.isEmpty();
        }

        private static String empty(String value) {
            return value == null ? "" : value;
        }
    }

    static Symbols resolve(ClassLoader loader, ApkSymbolCache cache, String[] sources) {
        String fingerprint = cache == null ? null : ApkSymbolCache.fingerprint(SCHEMA, sources);
        if (cache != null) {
            Symbols cached = Symbols.fromCache(cache.read(fingerprint));
            if (cached != null) return cached;
        }
        Symbols fast = fastPath(loader);
        if (fast != null && fast.complete()) {
            if (cache != null) cache.write(fingerprint, fast.toMap());
            return fast;
        }
        Symbols scanned = scanApk(sources);
        Symbols result = scanned != null && fast != null ? merge(scanned, fast) : scanned != null ? scanned : fast;
        if (result != null && result.complete() && cache != null) cache.write(fingerprint, result.toMap());
        return result;
    }

    private static Symbols fastPath(ClassLoader loader) {
        try {
            Class<?> tryOut = Class.forName("com.huawei.watchface.l2", false, loader);
            Class<?> bean = Class.forName("com.huawei.watchface.mvp.model.datatype.TryoutBean", false, loader);
            Class<?> bt = Class.forName("com.huawei.watchface.api.HwWatchFaceBtManager", false, loader);
            Class<?> puller = Class.forName("com.huawei.watchface.mvp.model.filedownload.FilePuller", false, loader);
            Class<?> drm = Class.forName("com.huawei.watchface.o0", false, loader);
            if (tryOut.getClassLoader() != loader || bean.getClassLoader() != loader
                    || bt.getClassLoader() != loader || puller.getClassLoader() != loader
                    || drm.getClassLoader() != loader) return null;
            java.lang.reflect.Method start = tryOut.getDeclaredMethod("f", bean);
            java.lang.reflect.Method paid = tryOut.getDeclaredMethod("e", String.class, String.class);
            java.lang.reflect.Method support = tryOut.getDeclaredMethod("m");
            java.lang.reflect.Method btSupport = bt.getDeclaredMethod("isSupportTryOut");
            java.lang.reflect.Method delete = puller.getDeclaredMethod("deleteFile", String.class);
            java.lang.reflect.Method decrypt = drm.getDeclaredMethod("a", File.class);
            if (start.getReturnType() != void.class || paid.getReturnType() != void.class
                    || support.getReturnType() != boolean.class || btSupport.getReturnType() != boolean.class
                    || delete.getReturnType() != void.class || decrypt.getReturnType() != byte[].class
                    || !Modifier.isStatic(decrypt.getModifiers())) return null;
            return new Symbols(tryOut.getName(), start.getName(), paid.getName(), support.getName(),
                    bt.getName(), btSupport.getName(), puller.getName(), delete.getName(),
                    drm.getName(), decrypt.getName(), "FAST_PATH");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError miss) {
            return null;
        }
    }

    private static Symbols scanApk(String[] sources) {
        if (sources == null || sources.length == 0) return null;
        Set<String> tryOutClasses = new HashSet<>();
        Set<String> startMethods = new HashSet<>();
        Set<String> paidMethods = new HashSet<>();
        Set<String> supportMethods = new HashSet<>();
        Set<String> pullerClasses = new HashSet<>();
        Set<String> deleteMethods = new HashSet<>();
        Set<String> decryptClasses = new HashSet<>();
        Set<String> decryptMethods = new HashSet<>();
        try {
            for (String source : sources) {
                if (source == null) continue;
                try (ZipFile archive = new ZipFile(source)) {
                    Enumeration<? extends ZipEntry> entries = archive.entries();
                    while (entries.hasMoreElements()) {
                        ZipEntry entry = entries.nextElement();
                        if (!DEX.matcher(entry.getName()).matches()) continue;
                        try (BufferedInputStream in = new BufferedInputStream(archive.getInputStream(entry))) {
                            DexBackedDexFile dex = DexBackedDexFile.fromInputStream(null, in);
                            for (ClassDef type : dex.getClasses()) {
                                String className = toClassName(type.getType());
                                for (Method method : type.getMethods()) {
                                    if (method.getImplementation() == null) continue;
                                    boolean startMarker = false;
                                    boolean paidMarker = false;
                                    boolean supportMarker = false;
                                    boolean pullerMarker = false;
                                    boolean decryptMarker = false;
                                    boolean drmTag = false;
                                    for (Instruction insn : method.getImplementation().getInstructions()) {
                                        if (!(insn instanceof ReferenceInstruction ref)
                                                || !(ref.getReference() instanceof StringReference text)) continue;
                                        String value = text.getString();
                                        if ("startTryOutService -- enter".equals(value)) startMarker = true;
                                        else if ("dealTryoutWatchPaidSuccess -- enter.hitopId:".equals(value)) paidMarker = true;
                                        else if ("isSystemParamsSupportTryOut -- supportTryOutJson:".equals(value)) supportMarker = true;
                                        else if ("deleteFile pathName is empty".equals(value)) pullerMarker = true;
                                        else if ("getDecryptFile() --encryptFile do not exists".equals(value)) decryptMarker = true;
                                        else if ("DrmGcmUtils".equals(value)) drmTag = true;
                                    }
                                    if (startMarker && D_VOID.equals(method.getReturnType())
                                            && method.getParameterTypes().size() == 1
                                            && D_TRYOUT_BEAN.contentEquals(method.getParameterTypes().get(0))) {
                                        tryOutClasses.add(className);
                                        startMethods.add(method.getName());
                                    }
                                    if (paidMarker && D_VOID.equals(method.getReturnType())
                                            && method.getParameterTypes().size() == 2
                                            && D_STRING.contentEquals(method.getParameterTypes().get(0))
                                            && D_STRING.contentEquals(method.getParameterTypes().get(1))) {
                                        tryOutClasses.add(className);
                                        paidMethods.add(method.getName());
                                    }
                                    if (supportMarker && D_BOOLEAN.equals(method.getReturnType())
                                            && method.getParameterTypes().isEmpty()) {
                                        tryOutClasses.add(className);
                                        supportMethods.add(method.getName());
                                    }
                                    if (pullerMarker && D_VOID.equals(method.getReturnType())
                                            && method.getParameterTypes().size() == 1
                                            && D_STRING.contentEquals(method.getParameterTypes().get(0))) {
                                        pullerClasses.add(className);
                                        deleteMethods.add(method.getName());
                                    }
                                    if (decryptMarker && drmTag && D_BYTES.equals(method.getReturnType())
                                            && method.getParameterTypes().size() == 1
                                            && D_FILE.contentEquals(method.getParameterTypes().get(0))) {
                                        decryptClasses.add(className);
                                        decryptMethods.add(method.getName());
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException | LinkageError unreadable) {
            return null;
        }
        return new Symbols(unique(tryOutClasses), unique(startMethods), unique(paidMethods),
                unique(supportMethods), "com.huawei.watchface.api.HwWatchFaceBtManager", "isSupportTryOut",
                unique(pullerClasses), unique(deleteMethods), unique(decryptClasses),
                unique(decryptMethods), "DEX_SCAN");
    }

    private static Symbols merge(Symbols primary, Symbols fallback) {
        return new Symbols(pick(primary.tryOutClass(), fallback.tryOutClass()),
                pick(primary.startMethod(), fallback.startMethod()),
                pick(primary.paidMethod(), fallback.paidMethod()),
                pick(primary.supportMethod(), fallback.supportMethod()),
                pick(primary.btManagerClass(), fallback.btManagerClass()),
                pick(primary.btSupportMethod(), fallback.btSupportMethod()),
                pick(primary.filePullerClass(), fallback.filePullerClass()),
                pick(primary.deleteFileMethod(), fallback.deleteFileMethod()),
                pick(primary.decryptClass(), fallback.decryptClass()),
                pick(primary.decryptMethod(), fallback.decryptMethod()),
                primary.source());
    }

    private static String pick(String primary, String fallback) {
        return primary == null || primary.isEmpty() ? fallback : primary;
    }

    private static String unique(Set<String> items) {
        return items.size() == 1 ? items.iterator().next() : "";
    }

    private static String toClassName(String descriptor) {
        return descriptor.substring(1, descriptor.length() - 1).replace('/', '.');
    }

    private WatchFaceSymbolResolver() {}
}
