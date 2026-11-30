package io.github.watchlink.xposed;

import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.Method;
import java.io.BufferedInputStream;
import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipFile;
import org.junit.Assume;
import org.junit.Test;
import static org.junit.Assert.*;

/** Checks the actual version-pinned OEM methods, not mock copies of the hook implementation. */
public class HealthWechatHostContractTest {
    @Test public void iconHooksAndNativeSendBoundaryMatchActualHealthApk() throws Exception {
        File apk = new File("/tmp/watchlink-health.apk");
        Assume.assumeTrue(apk.isFile());
        Map<String, ClassDef> classes = new HashMap<>();
        try (ZipFile zip = new ZipFile(apk)) {
            for (String dex : new String[]{"classes2.dex", "classes11.dex"}) {
                try (var input = new BufferedInputStream(zip.getInputStream(zip.getEntry(dex)))) {
                    for (ClassDef type : DexBackedDexFile.fromInputStream(null, input).getClasses()) {
                        classes.put(type.getType(), type);
                    }
                }
            }
        }
        require(classes, "Lmum;", "<init>", "()V", 1);
        require(classes, "Lmum;", "e", "(Ljava/lang/String;)V", 1);
        require(classes, "Lmum;", "a", "(Ljava/lang/String;)V", 1);
        require(classes, "Lmum;", "d", "(Ljava/lang/String;)V", 1);
        require(classes, "Lmum;", "b", "(I)V", 1);
        require(classes, "Locc;", "a", "()Locc;", 9);
        require(classes, "Locc;", "b", "()Z", 1);
        require(classes, "Locc;", "o", "()Z", 2);
        require(classes, "Locc;", "c", "(Ljava/util/List;)V", 2);
        require(classes, "Locc;", "q", "()V", 2);
        require(classes, "Locc;", "d", "(Lorg/json/JSONObject;)V", 1);
        require(classes, "Locc;", "d", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[B)V", 2);
        require(classes, "Loby;", "a", "(Ljava/lang/String;)Lmum;", 9);
        require(classes, "Loby;", "c", "(Ljava/lang/String;)Landroid/graphics/drawable/Drawable;", 9);
        require(classes, "Lnei;", "b", "(Ljava/lang/String;Landroid/graphics/drawable/Drawable;)[B", 9);
        require(classes, "Locr;", "b", "()Z", 9);
        require(classes, "Lcom/huawei/hwdevice/phoneprocess/receiver/IntegratedServicesReceiver;",
                "a", "(Landroid/os/Bundle;ZZ)V", 2);
    }

    private static void require(Map<String, ClassDef> classes, String owner, String name,
                                String descriptor, int access) {
        ClassDef type = classes.get(owner);
        assertNotNull(owner, type);
        for (Method method : type.getMethods()) {
            StringBuilder shape = new StringBuilder("(");
            for (CharSequence parameter : method.getParameterTypes()) shape.append(parameter);
            shape.append(')').append(method.getReturnType());
            if (name.equals(method.getName()) && descriptor.contentEquals(shape)) {
                assertEquals(owner + "." + name + descriptor, access, method.getAccessFlags() & 15);
                assertNotNull(method.getImplementation());
                return;
            }
        }
        fail(owner + "." + name + descriptor);
    }
}
