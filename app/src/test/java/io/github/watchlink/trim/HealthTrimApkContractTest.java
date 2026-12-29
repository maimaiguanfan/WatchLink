package io.github.watchlink.trim;

import static org.junit.Assert.*;

import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import java.io.BufferedInputStream;
import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipFile;
import org.junit.Assume;
import org.junit.Test;

/** Verify obfuscated UI entry points offline without bundling the Health APK. */
public class HealthTrimApkContractTest {
    @Test public void unknownBuildNeverGuessesAmbiguousMethods() {
        assertNull(HealthTrimModule.symbols(-1));
        assertNull(HealthTrimModule.symbols(1700011301L));
    }

    @Test public void health17010330() throws Exception {
        check(1700010330L, "WATCHLINK_HUAWEI_17010330_APK", "/tmp/watchlink-apks/health.apk", "/tmp/watchlink-health.apk");
    }

    @Test public void health17011300() throws Exception {
        check(1700011300L, "WATCHLINK_HUAWEI_17011300_APK", "../Health.apk", "Health.apk");
    }

    private static void check(long version, String variable, String fallback, String alternate) throws Exception {
        String path = System.getenv(variable);
        File apk = new File(path == null ? fallback : path);
        if (path == null && !apk.isFile()) apk = new File(alternate);
        if (path == null) Assume.assumeTrue("Provide " + variable, apk.isFile());
        assertTrue(variable, apk.isFile());

        var symbols = HealthTrimModule.symbols(version);
        assertNotNull(symbols);
        String nav = descriptor(HealthTrimModule.NAVIGATION);
        String sport = descriptor(HealthTrimModule.SPORT);
        String bean = descriptor(symbols.tabClass());
        String marketing = descriptor(symbols.marketingCallback());
        Map<String, String> methods = readMethods(apk, Set.of(nav, sport, bean, marketing));
        String badge = methods.get(nav + "->" + symbols.badge() + "(IZ)V");
        assertNotNull(badge);
        assertTrue(badge.contains("->setHasMessage(Z)V"));
        assertFalse(badge.contains("->setEnabled(Z)V"));
        assertTrue(methods.get(nav + "->setSelectItemEnabled(IZ)V").contains("->setEnabled(Z)V"));

        String tabs = methods.get(sport + "->b(Ljava/util/ArrayList;)V");
        assertTrue(tabs.contains("onChanged fragmentSubTabPagerBeans"));
        assertTrue(tabs.contains(sport + "->" + symbols.currentTab() + ":I"));
        String order = sport + "->e(Ljava/util/List;)V";
        assertTrue(tabs.contains(order));
        assertTrue(methods.get(order).contains(sport + "->w:Ljava/util/ArrayList;"));
        assertTrue(methods.get(sport + "->" + symbols.jump() + "(Landroid/content/Context;I)V")
                .contains("gotoExactTabFromHealthModel"));
        String fragment = "Landroidx/fragment/app/Fragment;";
        assertTrue(methods.containsKey(bean + "->" + symbols.tabFragment() + "()" + fragment));
        assertTrue(methods.containsKey(bean + "->" + symbols.tabId() + "()I"));
        assertTrue(methods.get(bean + "-><init>(" + fragment + "Ljava/lang/String;I)V")
                .contains(bean + "->" + symbols.tabTitle() + ":Ljava/lang/String;"));

        String result = methods.get(marketing + "->" + symbols.marketingResult() + "(Ljava/util/Map;)V");
        assertTrue(result.contains("->filterMarketingRules(Ljava/util/Map;)Ljava/util/Map;"));
        assertTrue(result.contains("#9013"));
    }

    private static String descriptor(String owner) {
        return "L" + owner.replace('.', '/') + ";";
    }

    private static Map<String, String> readMethods(File apk, Set<String> owners) throws Exception {
        Map<String, String> methods = new HashMap<>();
        try (var zip = new ZipFile(apk)) {
            for (var entry : zip.stream().filter(e -> e.getName().matches("classes[0-9]*\\.dex")).toList()) {
                try (var input = new BufferedInputStream(zip.getInputStream(entry))) {
                    for (var type : DexBackedDexFile.fromInputStream(null, input).getClasses()) {
                        if (!owners.contains(type.getType())) continue;
                        for (var method : type.getMethods()) {
                            var body = method.getImplementation();
                            if (body == null) continue;
                            StringBuilder evidence = new StringBuilder();
                            for (var operation : body.getInstructions()) {
                                if (operation instanceof ReferenceInstruction ref) evidence.append(ref.getReference());
                                if (operation instanceof NarrowLiteralInstruction lit) evidence.append('#').append(lit.getNarrowLiteral());
                                evidence.append('\n');
                            }
                            methods.put(method.toString(), evidence.toString());
                        }
                    }
                }
            }
        }
        return methods;
    }
}
