package io.github.watchlink.xposed;

import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef;
import com.android.tools.smali.dexlib2.immutable.ImmutableField;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction11n;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction11x;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction22c;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction35c;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableFieldReference;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference;
import java.io.File;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Assume;
import org.junit.Test;

import static org.junit.Assert.*;

public class OHealthDeviceSymbolsTest {
    private static final String CONTROLLER = "Lcom/heytap/health/device/tab/controller/DeviceTabAdapterController;";
    private static final String INFO = "Lcom/heytap/health/devicemanager/processor/bean/UserDeviceInfo;";
    private static final String ROW = "Lfixture/DeviceRow;";
    private static final String STRING = "Ljava/lang/String;";
    private static final int SELF = 3;

    @Test public void health61304ReplacesStaleAccountAndDeviceCache() throws Exception {
        String apk = System.getenv("WATCHLINK_OHEALTH_61304_APK");
        Assume.assumeNotNull(apk);
        assertTrue("WATCHLINK_OHEALTH_61304_APK must point to the APK", new File(apk).isFile());
        var cache = new ApkSymbolCache(new ClockSymbolResolverTest.MemoryPrefs());
        String old = ApkSymbolCache.fingerprint("ohealth-ui-v26", new String[]{apk});
        // Even a complete negative cache must be invalidated after the resolver changes.
        var stale = new HashMap<String, String>();
        for (String key : OHealthSymbolResolver.REQUIRED) stale.put(key, "!unavailable");
        for (String tag : OHealthSymbolResolver.DEVICE_TAGS) {
            stale.put("DeviceMenu:" + tag, "!unavailable");
            stale.put("DeviceIcon:" + tag, "!unavailable");
        }
        cache.write(old, stale);
        var symbols = OHealthSymbolResolver.resolve(cache, apk);
        assertTrue(cache.read(old).isEmpty());
        OHealthSymbolResolverTest.verify613Symbols(symbols);
        assertEquals("com.heytap.health.device.tab.controller.DeviceTabAdapterController#J", symbols.get("DeviceRefresh"));
        assertEquals("com.heytap.health.device.tab.NewDeviceFragment#Y", symbols.get("DeviceResumeWork"));
        assertEquals("ln.c", symbols.get("DeviceWrapper"));
        assertEquals("tm.b", symbols.get("DeviceSelfEvent"));
        assertEquals("qm.g#o", symbols.get("DeviceItemShow"));
        assertEquals("qm.g#f", symbols.get("DeviceItemHide"));
        assertEquals("qm.f", symbols.get("DeviceItemMetadata"));
        assertEquals("androidx.compose.ui.platform.ComposeView#content", symbols.get("DeviceBatteryContent"));
        assertEquals("androidx.compose.ui.platform.ComposeView#shouldCreateCompositionOnAttachedToWindow",
                symbols.get("DeviceBatteryAttach"));
        assertEquals("com.heytap.health.device.tab.itemview.wearable.i", symbols.get("DeviceBatteryRenderer"));
        var menu = new HashSet<String>();
        for (String tag : OHealthSymbolResolver.DEVICE_TAGS) {
            String type = symbols.get("DeviceMenu:" + tag);
            assertNotNull(tag, type);
            assertTrue("Duplicate item for " + tag, menu.add(type));
            if (!tag.equals("DeviceInfoItem")) assertNotNull(tag, symbols.get("DeviceIcon:" + tag));
        }
        assertEquals(menu, Set.of(symbols.get("DeviceItems").split(";")));
        HealthSyncContractsTest.verifyOHealthContracts(apk, symbols, true);
    }

    private static ImmutableField field(String name, int flags) {
        return new ImmutableField(CONTROLLER, name, STRING, flags, null, List.of(), Set.of());
    }

    private static ImmutableMethod row(String name, Instruction... body) {
        var code = new ArrayList<>(List.of(body));
        code.add(new ImmutableInstruction11x(Opcode.MOVE_RESULT_OBJECT, 0));
        code.add(new ImmutableInstruction11x(Opcode.RETURN_OBJECT, 0));
        return new ImmutableMethod(CONTROLLER, name, List.of(), ROW, Modifier.PUBLIC, Set.of(), Set.of(),
                new ImmutableMethodImplementation(4, code, List.of(), List.of()));
    }

    private static ImmutableMethod selected(String name) {
        var code = List.of(new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL, 1, SELF, 0, 0, 0, 0,
                        new ImmutableMethodReference(CONTROLLER, "currentRow", List.of(), ROW)),
                new ImmutableInstruction11x(Opcode.MOVE_RESULT_OBJECT, 0),
                new ImmutableInstruction22c(Opcode.IGET_OBJECT, 0, 0, new ImmutableFieldReference(ROW, "device", INFO)),
                new ImmutableInstruction11x(Opcode.RETURN_OBJECT, 0));
        return new ImmutableMethod(CONTROLLER, name, List.of(), INFO, Modifier.PUBLIC, Set.of(), Set.of(),
                new ImmutableMethodImplementation(4, code, List.of(), List.of()));
    }

    private static Instruction read(ImmutableField field) {
        return new ImmutableInstruction22c(Opcode.IGET_OBJECT, 0, SELF, field);
    }

    private static Instruction lookup(int receiver, int argument, String result) {
        return new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL, 2, receiver, argument, 0, 0, 0,
                new ImmutableMethodReference(CONTROLLER, "lookup", List.of(STRING), result));
    }

    private static ImmutableClassDef controller(List<ImmutableField> fields, ImmutableMethod... methods) {
        return new ImmutableClassDef(CONTROLLER, Modifier.PUBLIC, "Ljava/lang/Object;", List.of(), null,
                Set.of(), fields, List.of(methods));
    }

    private static final ImmutableField ID = field("currentId", Modifier.PUBLIC);
    private static final ImmutableField OTHER = field("other", Modifier.PUBLIC);
    private static final ImmutableMethod SELECTED = selected("selected");
    private static final Instruction LOOKUP = lookup(SELF, 0, ROW);

    @Test public void followsOnlyTheRowGetterUsedByTheDeviceSelection() {
        var type = controller(List.of(ID, OTHER), SELECTED,
                row("unrelated", read(OTHER), LOOKUP),
                row("currentRow", read(OTHER), read(ID), LOOKUP));
        assertEquals("currentId", OHealthDeviceSymbols.selectedId(type));
        var wrongOwner = new ImmutableClassDef("Lfixture/OtherController;", Modifier.PUBLIC,
                "Ljava/lang/Object;", List.of(), null, Set.of(), type.getFields(), type.getMethods());
        assertNull(OHealthDeviceSymbols.selectedId(wrongOwner));
    }

    @Test public void rejectsWrongLookupReceiverArgumentOrReturnType() {
        for (var call : List.of(lookup(2, 0, ROW), lookup(SELF, 1, ROW), lookup(SELF, 0, INFO))) {
            var type = controller(List.of(ID), SELECTED, row("currentRow", read(ID), call));
            assertNull(OHealthDeviceSymbols.selectedId(type));
        }
        var overwritten = row("currentRow", read(ID), new ImmutableInstruction11n(Opcode.CONST_4, 0, 0), LOOKUP);
        assertNull(OHealthDeviceSymbols.selectedId(controller(List.of(ID), SELECTED, overwritten)));
    }

    @Test public void rejectsAmbiguousSelectionAndAmbiguousFields() {
        var twoGetters = controller(List.of(ID), SELECTED, selected("alsoSelected"),
                row("currentRow", read(ID), LOOKUP));
        assertNull(OHealthDeviceSymbols.selectedId(twoGetters));
        var twoFields = controller(List.of(ID, OTHER), SELECTED,
                row("currentRow", read(ID), LOOKUP, read(OTHER), LOOKUP));
        assertNull(OHealthDeviceSymbols.selectedId(twoFields));
    }

    @Test public void rejectsFinalStaticAndUndeclaredFields() {
        for (int access : List.of(Modifier.FINAL, Modifier.STATIC)) {
            var field = field("immutable", Modifier.PUBLIC | access);
            assertNull(OHealthDeviceSymbols.selectedId(controller(List.of(field), SELECTED,
                    row("currentRow", read(field), LOOKUP))));
        }
        assertNull(OHealthDeviceSymbols.selectedId(controller(List.of(OTHER), SELECTED,
                row("currentRow", read(ID), LOOKUP))));
    }
}
