package io.github.watchlink.xposed;

import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.reference.MethodReference;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.reference.FieldReference;
import com.android.tools.smali.dexlib2.iface.reference.StringReference;
import java.util.*;

/** OHealth 6.11.11 ECG presentation anchors, independent of short R8 names. */
final class OHealthEcgSymbols {
    static final Set<String> KEYS=Set.of("EcgHomeCard","EcgRecordRow","EcgRecordsHeader","EcgExpertHeader","EcgServiceBind");
    static void collect(ClassDef cls,Map<String,Set<String>> candidates) {
        if(!cls.getType().startsWith("Lcom/heytap/health/operation/ecg/")&&!cls.getType().startsWith("Lcom/heytap/health/main/card/"))return;
        String name=cls.getType().substring(1,cls.getType().length()-1).replace('/','.');
        Set<String> strings=new HashSet<>(),fields=new HashSet<>();
        for(var f:cls.getFields())if((f.getAccessFlags()&8)==0)fields.add(f.getType());
        for(var m:cls.getMethods())if(m.getImplementation()!=null){
            Set<String> literals=new HashSet<>(),layouts=new HashSet<>();
            for(var ins:m.getImplementation().getInstructions())if(ins instanceof ReferenceInstruction ref){
                if(ref.getReference() instanceof StringReference s)literals.add(s.getString());
                if(ref.getReference() instanceof FieldReference f&&f.getDefiningClass().equals("Lcom/heytap/health/operation/R$layout;"))layouts.add(f.getName());
            }
            strings.addAll(literals);
            if(cls.getType().startsWith("Lcom/heytap/health/operation/ecg/data/")&&m.getName().equals("bindLayout")&&m.getReturnType().equals("I")&&m.getParameterTypes().isEmpty()){
                for(var entry:Map.of("item_ecg_record_simp_msg","EcgRecordRow","item_ecg_records_head","EcgRecordsHeader","item_ecg_expert_head_layout","EcgExpertHeader").entrySet())
                    if(layouts.contains(entry.getKey()))candidates.get(entry.getValue()).add(name);
            }
            if(cls.getType().equals("Lcom/heytap/health/operation/ecg/weiget/EcgServiceLayout;")&&(m.getAccessFlags()&8)==0&&m.getReturnType().equals("V")
                    &&m.getParameterTypes().equals(List.of("Lcom/heytap/databaseengine/model/ECGRecord;"))&&literals.contains("EcgServiceLayout > bindEcgRecord"))
                candidates.get("EcgServiceBind").add(name+"#"+m.getName());
        }
        if(cls.getType().startsWith("Lcom/heytap/health/main/card/")&&strings.contains("ECGCard")
                &&fields.contains("Lcom/heytap/health/healthecg/viewModel/ECGCardViewModel;")&&fields.contains("Lcom/heytap/databaseengine/model/ECGRecord;"))
            candidates.get("EcgHomeCard").add(name);
    }
    /** 6.11 writes the offset flag inline, 6.13 calls its public setter. Either dex can load first. */
    static final class Preview {
        private static final String CHART = "Lcom/heytap/health/core/widget/charts/EcgLineChart;";
        private final Set<String> styles = new HashSet<>();
        private final Set<String> flags = new HashSet<>();
        private final Set<String> setterFlags = new HashSet<>();
        private boolean usesSetter;

        void collect(ClassDef cls) {
            boolean chart = cls.getType().equals(CHART);
            if (!chart && !cls.getType().equals("Lcom/heytap/health/export/HealthServiceImpl;")) return;
            for (var m : cls.getMethods()) {
                if (m.getImplementation() == null || (m.getAccessFlags() & 8) != 0 || !m.getReturnType().equals("V")) continue;
                if (chart ? !offsetSetter(m) : !m.getParameterTypes().equals(List.of(CHART))) continue;
                boolean axis = false, drag = false, setter = false;
                Set<String> writes = new HashSet<>();
                for (var ins : m.getImplementation().getInstructions()) if (ins instanceof ReferenceInstruction ref) {
                    if (ins.getOpcode() == Opcode.IPUT_BOOLEAN && ref.getReference() instanceof FieldReference field
                            && field.getDefiningClass().equals(CHART) && field.getType().equals("Z")) writes.add(field.getName());
                    if (ref.getReference() instanceof MethodReference call) {
                        axis |= call.getName().equals("setYAxisMinimum") && call.getParameterTypes().equals(List.of("F"));
                        drag |= call.getName().equals("setDragEnabled") && call.getParameterTypes().equals(List.of("Z"));
                        setter |= offsetSetter(call);
                    }
                }
                if (chart) setterFlags.addAll(writes);
                else if (axis && drag) {
                    styles.add("com.heytap.health.export.HealthServiceImpl#" + m.getName());
                    flags.addAll(writes);
                    usesSetter |= setter;
                }
            }
        }

        private static boolean offsetSetter(MethodReference method) {
            return method.getDefiningClass().equals(CHART) && method.getName().equals("IsNeedOffsets")
                    && method.getParameterTypes().equals(List.of("Z")) && method.getReturnType().equals("V");
        }

        void finish(Map<String,Set<String>> candidates) {
            if (usesSetter) {
                if (setterFlags.size() != 1) return;
                flags.addAll(setterFlags);
            }
            if (styles.size() != 1 || flags.size() != 1) return;
            candidates.get("EcgPreviewStyle").addAll(styles);
            candidates.get("EcgPreviewBorder").addAll(flags);
        }
    }

    private OHealthEcgSymbols(){}
}
