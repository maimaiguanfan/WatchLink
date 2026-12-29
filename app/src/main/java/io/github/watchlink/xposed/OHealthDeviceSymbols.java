package io.github.watchlink.xposed;

import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction;
import com.android.tools.smali.dexlib2.iface.reference.FieldReference;
import com.android.tools.smali.dexlib2.iface.reference.MethodReference;
import com.android.tools.smali.dexlib2.iface.reference.StringReference;

import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Stable device-page contracts verified on OPPO Health 6.11.11 and 6.13.4. */
final class OHealthDeviceSymbols {
    static final String CONTROLLER = "com.heytap.health.device.tab.controller.DeviceTabAdapterController";
    static final String INFO = "com.heytap.health.devicemanager.processor.bean.UserDeviceInfo";
    private static final String OWNER = "L" + CONTROLLER.replace('.', '/') + ";";
    private static final String INFO_TYPE = "L" + INFO.replace('.', '/') + ";";
    private static final String STRING = "Ljava/lang/String;";

    private OHealthDeviceSymbols() {}

    // The public helper moved out of wallet.utils in 6.13. Only accept the internal account route.
    static boolean isAccountGetter(Method method) {
        int flags = method.getAccessFlags();
        if (!Modifier.isPublic(flags) || !Modifier.isStatic(flags) || !method.getParameterTypes().isEmpty()
                || !method.getReturnType().startsWith("L") || method.getImplementation() == null) return false;
        boolean route = false;
        for (var ins : method.getImplementation().getInstructions()) {
            if (!(ins instanceof ReferenceInstruction ref)) continue;
            if (ref.getReference() instanceof StringReference text
                    && text.getString().equals("/account_impl/Internal")) route = true;
            if (route && ins.getOpcode() == Opcode.INVOKE_INTERFACE
                    && ref.getReference() instanceof MethodReference call
                    && call.getDefiningClass().equals("Lcom/heytap/health/account/internal/IInternal;")
                    && call.getName().equals("getAccount") && call.getParameterTypes().isEmpty()
                    && call.getReturnType().startsWith("Lcom/heytap/health/account/")) return true;
        }
        return false;
    }

    /** Follow the selected UserDeviceInfo getter to its wrapper lookup. In 6.13 four unrelated
     * mutable strings share the controller, so field type or declaration order alone is unsafe. */
    static String selectedId(ClassDef controller) {
        if (!OWNER.equals(controller.getType())) return null;
        Method info = null;
        for (var method : controller.getMethods()) {
            if (Modifier.isStatic(method.getAccessFlags()) || !method.getParameterTypes().isEmpty()
                    || !INFO_TYPE.equals(method.getReturnType()) || method.getImplementation() == null) continue;
            if (info != null) return null;
            info = method;
        }
        if (info == null) return null;
        Set<MethodReference> lookups = new HashSet<>();
        for (var ins : info.getImplementation().getInstructions()) {
            if (ins.getOpcode() == Opcode.INVOKE_VIRTUAL && ins instanceof ReferenceInstruction ref
                    && ref.getReference() instanceof MethodReference call && OWNER.equals(call.getDefiningClass())
                    && call.getParameterTypes().isEmpty() && call.getReturnType().startsWith("L")) lookups.add(call);
        }
        if (lookups.size() != 1) return null;
        Set<String> fields = new HashSet<>();
        for (var method : controller.getMethods()) {
            if (!lookups.contains(method) || Modifier.isStatic(method.getAccessFlags())
                    || method.getImplementation() == null) continue;
            Instruction previous = null;
            for (var ins : method.getImplementation().getInstructions()) {
                // Require the exact flow lookup(this, this.selectedId) with no intervening write.
                if (previous instanceof TwoRegisterInstruction read && previous.getOpcode() == Opcode.IGET_OBJECT
                        && previous instanceof ReferenceInstruction fieldRef && fieldRef.getReference() instanceof FieldReference field
                        && OWNER.equals(field.getDefiningClass()) && STRING.equals(field.getType())
                        && ins.getOpcode() == Opcode.INVOKE_VIRTUAL && ins instanceof FiveRegisterInstruction args
                        && args.getRegisterCount() == 2 && args.getRegisterC() == read.getRegisterB()
                        && args.getRegisterD() == read.getRegisterA()
                        && ins instanceof ReferenceInstruction ref && ref.getReference() instanceof MethodReference call
                        && OWNER.equals(call.getDefiningClass()) && call.getReturnType().equals(method.getReturnType())
                        && call.getParameterTypes().equals(List.of(STRING))) fields.add(field.getName());
                previous = ins;
            }
        }
        if (fields.size() != 1) return null;
        for (var field : controller.getInstanceFields()) {
            if (fields.contains(field.getName()) && STRING.equals(field.getType())
                    && !Modifier.isFinal(field.getAccessFlags())) return field.getName();
        }
        return null;
    }
}
