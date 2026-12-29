package io.github.watchlink.healthsync;

import android.database.Cursor;
import java.lang.reflect.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Worker-only adapter to OPPO's own sleepAnalysis JNI. Never applies its calibrated stages. */
final class OHealthSleepScore {
    private final ClassLoader loader;
    private final Method calculate;
    private final Class<?> userType, osaType;
    private final Object profile;
    OHealthSleepScore(ClassLoader loader, Object api, String account, Map<String,String> symbols) throws Exception {
        this.loader=loader;
        String name=symbols.get("SleepScoreAlgorithm");
        if(name==null)throw new IllegalStateException("SLEEP_SCORE_ALGORITHM_UNAVAILABLE");
        String[] target=name.split("#");
        userType=type("com.heytap.health.sleepcheck.para.SnoreUserBean");
        osaType=type("com.heytap.health.sleepcheck.para.OsaResult");
        Class<?> algorithm = type(target[0]);
        // 6.13 separates scoring from phone-use calibration. Never supply invented lock-screen history.
        boolean scoreOnly = target[1].equals("sleepScoreOnly");
        calculate = scoreOnly
                ? algorithm.getDeclaredMethod(target[1], int.class, long.class, long.class, short[].class,
                        int.class, userType, osaType)
                : algorithm.getDeclaredMethod(target[1], int.class, long.class, long.class, short[].class,
                        byte[].class, int.class, userType, osaType);
        if (!Modifier.isNative(calculate.getModifiers()) || !Modifier.isStatic(calculate.getModifiers())
                || algorithm.getClassLoader() != userType.getClassLoader() || algorithm.getClassLoader() != osaType.getClassLoader()
                || calculate.getReturnType() != (scoreOnly ? int.class
                        : type("com.heytap.health.sleepcheck.result.SleepCheckAndSleepScoreResult")))
            throw new NoSuchMethodException("SLEEP_SCORE_ALGORITHM_CONTRACT");
        calculate.setAccessible(true);
        Object stream=HostDatabase.call(api,"getUserInfo",new Class<?>[]{String.class},account);
        Object result=HostDatabase.call(HostDatabase.call(stream,"timeout",new Class<?>[]{long.class,TimeUnit.class},10L,TimeUnit.SECONDS),"blockingFirst");
        if(((Number)HostDatabase.call(result,"getErrorCode")).intValue()!=0)throw new IllegalStateException("SLEEP_SCORE_PROFILE_UNAVAILABLE");
        Object rows=HostDatabase.call(result,"getObj");
        if(!(rows instanceof List<?> list)||list.size()>1)throw new IllegalStateException("SLEEP_SCORE_PROFILE_AMBIGUOUS");
        profile=list.isEmpty()?null:list.get(0);
    }
    int calculate(List<SleepTimeline.Night> nights,int date,HostDatabase db,String account,String device)throws Exception {
        SleepScoreInput input=SleepScoreInput.from(nights);if(input==null)return 0;
        Object user=userType.getConstructor().newInstance();
        Class<?> defaults=type("com.heytap.databaseengine.model.UserInfo");
        String birthday=value("Birthday",(String)defaults.getField("BIRTHDAY_DEFAULT").get(null));
        int birth=Integer.parseInt(birthday.replace("-",""));
        int age=((Number)type("com.heytap.databaseengineservice.store.stat.StatStaticCalories").getMethod("getAge",int.class,int.class).invoke(null,birth,date)).intValue();
        userType.getField("age").setInt(user,age);
        userType.getField("sex").setInt(user,"F".equals(value("Sex",(String)defaults.getField("SEX_DEFAULT").get(null)))?0:1);
        userType.getField("height").setInt(user,positive("Height",(String)defaults.getField("HEIGHT_DEFAULT").get(null))/10);
        userType.getField("weight").setInt(user,positive("Weight",(String)defaults.getField("WEIGHT_DEFAULT").get(null))/1000);
        Object osa=osaType.getConstructor().newInstance();
        // Huawei does not supply OPPO's OSA/snore classifications; native's missing-data sentinel.
        for(String f:List.of("osaLevel","continueSpo2","snore","stepSpo2"))osaType.getField(f).setInt(osa,-1);
        int recovery=0;
        try(Cursor c=db.query("SELECT sleep_recovery_rate FROM DBSleepIndex WHERE ssoid=? AND device_unique_id=? AND data_created_timestamp>=? AND data_created_timestamp<=? ORDER BY data_created_timestamp DESC LIMIT 1",account,device,Long.toString(input.start()),Long.toString(nights.stream().mapToLong(SleepTimeline.Night::end).max().orElseThrow()))) {
            if(c.moveToFirst()&&!c.isNull(0))recovery=c.getInt(0);
        }
        // Original score (sleepScore), not the phone-use calibrated score or calibration output.
        long clock=Long.parseLong(Instant.ofEpochMilli(input.start()).atZone(ZoneId.of(input.zone())).format(DateTimeFormatter.ofPattern("HHmmss")));
        return invokeScore(calculate, recovery, input, clock, user, osa);
    }
    static int invokeScore(Method method, int recovery, SleepScoreInput input, long clock, Object user, Object osa)
            throws ReflectiveOperationException {
        short[] stages = input.stages();
        int score;
        if (method.getReturnType() == int.class) {
            score = (int) method.invoke(null, recovery, input.start(), clock, stages, stages.length, user, osa);
        } else {
            Object result = method.invoke(null, recovery, input.start(), clock, stages, new byte[stages.length],
                    stages.length, user, osa);
            if (result == null) throw new IllegalStateException("SLEEP_SCORE_ALGORITHM_EMPTY");
            score = result.getClass().getField("sleepScore").getInt(result);
        }
        if(score<0||score>100)throw new IllegalStateException("SLEEP_SCORE_ALGORITHM_INVALID");
        return score;
    }
    private String value(String getter,String fallback)throws Exception {
        Object value=profile==null?null:HostDatabase.call(profile,"get"+getter);
        return value instanceof String s&&!s.isBlank()?s:fallback;
    }
    private int positive(String getter,String fallback)throws Exception {int n=Integer.parseInt(value(getter,fallback));return n>0?n:Integer.parseInt(fallback);}
    private Class<?> type(String name)throws ClassNotFoundException{return Class.forName(name,true,loader);}
}
