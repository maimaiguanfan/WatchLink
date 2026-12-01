package io.github.watchlink.xposed;

import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod;
import java.io.BufferedInputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipFile;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class HealthIconSymbolsTest {
    private ClassDef original() throws Exception {
        File apk = new File("../com.huawei.health_17.0.8.300.apk");
        if (!apk.isFile()) apk = new File("com.huawei.health_17.0.8.300.apk");
        assumeTrue(apk.isFile());
        try (ZipFile zip = new ZipFile(apk);
             var input = new BufferedInputStream(zip.getInputStream(zip.getEntry("classes11.dex")))) {
            var dex = DexBackedDexFile.fromInputStream(null, input);
            for (ClassDef type : dex.getClasses()) if (type.getType().equals("Lnly;")) return ImmutableClassDef.of(type);
        }
        throw new AssertionError("Expected official icon class missing");
    }
    private static ClassDef copy(ClassDef base, String owner, List<Method> methods) {
        return new ImmutableClassDef(owner, base.getAccessFlags(), base.getSuperclass(),
                base.getInterfaces(), null, base.getAnnotations(), List.of(), methods);
    }

    @Test public void resolvesOfficial300AndRenamedMethodsWithoutKnownNames() throws Exception {
        ClassDef base = original();
        var symbols = HealthSymbolResolver.inspectIconClass(base);
        assertNotNull(symbols); assertEquals("nly", symbols.owner());
        assertEquals("f", symbols.cloud()); assertEquals("c", symbols.send());
        List<Method> renamed = new ArrayList<>();
        for (Method m : base.getMethods()) {
            renamed.add(new ImmutableMethod("Lfuture/Icons;", "renamed_" + m.getName(), m.getParameters(),
                    m.getReturnType().equals(base.getType()) ? "Lfuture/Icons;" : m.getReturnType(),
                    m.getAccessFlags(), m.getAnnotations(), m.getHiddenApiRestrictions(), m.getImplementation()));
        }
        var changed = HealthSymbolResolver.inspectIconClass(copy(base, "Lfuture/Icons;", renamed));
        assertNotNull(changed); assertEquals("future.Icons", changed.owner());
        assertEquals("renamed_f", changed.cloud()); assertEquals("renamed_c", changed.send());
    }

    @Test public void refusesMissingOrAmbiguousCloudMethod() throws Exception {
        ClassDef base = original();
        List<Method> methods = new ArrayList<>();
        Method cloud = null;
        for (Method m : base.getMethods()) {
            if (m.getName().equals("f") && m.getReturnType().equals("Ljava/util/Set;")) cloud = m;
            else methods.add(m);
        }
        assertNotNull(cloud);
        assertNull(HealthSymbolResolver.inspectIconClass(copy(base, base.getType(), methods)));
        methods.add(cloud);
        methods.add(new ImmutableMethod(base.getType(), "secondCloud", cloud.getParameters(), cloud.getReturnType(),
                cloud.getAccessFlags(), cloud.getAnnotations(), cloud.getHiddenApiRestrictions(), cloud.getImplementation()));
        assertNull(HealthSymbolResolver.inspectIconClass(copy(base, base.getType(), methods)));
    }
}
