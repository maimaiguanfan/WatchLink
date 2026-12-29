package io.github.watchlink.xposed;

import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.reference.*;
import java.util.*;

/** OHealth 6.11.11 phone-only collection and promotion UI. No shared data API hooks. */
final class OHealthPhoneSymbols {
    static final Set<String> KEYS = Set.of("PhoneStepInit", "PhoneStepRegister", "PhoneStepHistory",
            "PhoneStepRetry", "PhoneStepEvent", "PhoneStepObserver", "PhoneStepCardBind", "PhoneHeartInit",
            "PhoneSleepCardBind", "PhoneDailyPermissionBind", "PhoneSportPermissionBind", "PhoneSportPermissionRender");
    static final List<String> BIND_ARGS = List.of("Lcom/heytap/health/base/view/adapter/MultiLayoutAdapter$GeneralViewHolder;", "I", "Landroid/content/Context;");
    static void collect(ClassDef cls, Map<String,Set<String>> candidates) {
        collectCards(cls,candidates);
        String type = cls.getType(), name = type.substring(1, type.length()-1).replace('/', '.');
        boolean service = type.equals("Lcom/heytap/sports/step/stepdaemon/sensor/SportService;");
        boolean sensor = cls.getInterfaces().contains("Landroid/hardware/SensorEventListener;");
        boolean observer = "Landroid/database/ContentObserver;".equals(cls.getSuperclass());
        boolean heart = type.equals("Lcom/heytap/health/heartrate/ui/HeartRateHistoryDayFragment;");
        // The history utility is obfuscated outside the feature package, so inspect its ()V methods too.
        for (var m : cls.getMethods()) {
            if (m.getImplementation() == null || !m.getReturnType().equals("V")) continue;
            if (!service && !sensor && !observer && !heart
                    && ((m.getAccessFlags() & 8) == 0 || !m.getParameterTypes().isEmpty())) continue;
            Set<String> strings = new HashSet<>(), fields = new HashSet<>();
            for (var ins : m.getImplementation().getInstructions()) if (ins instanceof ReferenceInstruction ref) {
                if (ref.getReference() instanceof StringReference s) strings.add(s.getString());
                if (ref.getReference() instanceof FieldReference f) fields.add(f.getName());
            }
            String key = null;
            if (service && (m.getAccessFlags() & 8) == 0 && m.getParameterTypes().isEmpty()) {
                if (strings.containsAll(Set.of("android.hardware.sensor.stepcounter", "has no permission ACTIVITY_RECOGNITION"))) key = "PhoneStepInit";
                if (strings.containsAll(Set.of("countSensor, registerSucc = ", "initExtendStepCounter no STEP_PROVIDER: "))) key = "PhoneStepRegister";
            }
            if (strings.containsAll(Set.of("ExtendStepCounterUtil", "getHistoryData enter "))
                    && (m.getAccessFlags() & 8) != 0 && m.getParameterTypes().isEmpty()) key = "PhoneStepHistory";
            if (sensor && strings.contains("StepCounterListener")) {
                if (m.getParameterTypes().isEmpty() && strings.contains("activateSensor")) key = "PhoneStepRetry";
                if (m.getParameterTypes().equals(List.of("Landroid/hardware/SensorEvent;"))) key = "PhoneStepEvent";
            }
            if (observer && strings.contains("StepAppProviderObserver") && m.getName().equals("onChange")
                    && m.getParameterTypes().equals(List.of("Z"))) key = "PhoneStepObserver";
            if (heart && m.getParameterTypes().equals(List.of("Landroid/view/View;"))
                    && fields.containsAll(Set.of("heart_measure_card", "cardHeartMeasureRecord"))) key = "PhoneHeartInit";
            if (key != null) candidates.get(key).add(name + "#" + m.getName());
        }
    }
    /** Card layouts and binding resource IDs survive class/method renaming. */
    private static void collectCards(ClassDef cls,Map<String,Set<String>> candidates) {
        Set<String> layouts=new HashSet<>(),strings=new HashSet<>();
        for(var method:cls.getMethods()) {
            if(method.getImplementation()==null||(method.getAccessFlags()&8)!=0)continue;
            if(method.getParameterTypes().isEmpty()&&method.getReturnType().equals("I"))
                layouts.addAll(fields(method,"/R$layout;"));
            if(method.getParameterTypes().equals(List.of("Z"))&&method.getReturnType().equals("V"))
                strings.addAll(fields(method,"/R$string;"));
        }
        if(Collections.disjoint(layouts,Set.of("step_perm_tips","health_sleep_day_measure_view","health_daily_permission_item","sports_activity_record_details_permission_tips")))return;
        for(var method:cls.getMethods()) {
            if (layouts.contains("step_perm_tips") && cls.getType().startsWith(STEP_ITEM)
                    && (method.getAccessFlags() & 8) == 0 && method.getReturnType().equals("V")
                    && method.getParameterTypes().equals(BIND_ARGS)
                    && (legacyTips(fields(method, "/R$id;")) || bindsTopTips(method)))
                candidates.get("PhoneStepCardBind").add(cls.getType().substring(1,cls.getType().length()-1).replace('/','.')+"#"+method.getName());
            if(layouts.contains("sports_activity_record_details_permission_tips")&&(method.getAccessFlags()&8)==0
                    &&method.getReturnType().equals("V")&&method.getParameterTypes().equals(List.of("Z"))
                    &&fields(method,"/R$string;").contains("sports_record_detail_permission_card_title_step_counter"))
                candidates.get("PhoneSportPermissionRender").add(cls.getType().substring(1,cls.getType().length()-1).replace('/','.')+"#"+method.getName());
            if((method.getAccessFlags()&8)!=0||!method.getReturnType().equals("V")
                    ||!method.getParameterTypes().equals(List.of("Landroid/content/Context;","Landroid/view/View;")))continue;
            Set<String> ids=fields(method,"/R$id;");String key=null;
            if(layouts.contains("health_sleep_day_measure_view")&&ids.containsAll(Set.of("rootView","nb_measure","nb_measure2")))key="PhoneSleepCardBind";
            if (layouts.contains("health_daily_permission_item") && ids.contains("health_daily_permission_tips")
                    && (legacyTips(ids) || (bindsTopTips(method) && fields(method, "/R$string;")
                        .containsAll(Set.of("step_start_step_record", "step_perm_tips_content"))))) key="PhoneDailyPermissionBind";
            if(layouts.contains("sports_activity_record_details_permission_tips")&&ids.containsAll(Set.of("tv_title","tv_content","to_set_permission"))
                    &&strings.contains("sports_record_detail_permission_card_title_step_counter"))key="PhoneSportPermissionBind";
            if(key!=null)candidates.get(key).add(cls.getType().substring(1,cls.getType().length()-1).replace('/','.')+"#"+method.getName());
        }
    }
    private static final String STEP_ITEM = "Lcom/heytap/health/step/detail/ui/stephistory2/detailitem/";
    private static boolean legacyTips(Set<String> ids) {
        return ids.containsAll(Set.of("step_perm_tips_title", "step_perm_tips_content", "step_perm_tips_enable"));
    }
    // Both 6.13 permission layouts delegate to the same step-specific COUI binder.
    private static boolean bindsTopTips(com.android.tools.smali.dexlib2.iface.Method method) {
        if (method.getImplementation() == null) return false;
        for (var ins : method.getImplementation().getInstructions()) {
            if (ins instanceof ReferenceInstruction ref && ref.getReference() instanceof MethodReference call
                    && call.getDefiningClass().startsWith(STEP_ITEM) && call.getReturnType().equals("V")
                    && call.getParameterTypes().equals(List.of("Lcom/coui/appcompat/tips/def/COUIDefaultTopTips;",
                            "Ljava/lang/String;", "Ljava/lang/String;", "Lkotlin/jvm/functions/Function0;"))) return true;
        }
        return false;
    }

    private static Set<String> fields(com.android.tools.smali.dexlib2.iface.Method method,String suffix) {
        Set<String> result=new HashSet<>();
        if(method.getImplementation()!=null)for(var instruction:method.getImplementation().getInstructions())
            if(instruction instanceof ReferenceInstruction ref&&ref.getReference() instanceof FieldReference field&&field.getDefiningClass().endsWith(suffix))result.add(field.getName());
        return result;
    }
    private OHealthPhoneSymbols() {}
}
