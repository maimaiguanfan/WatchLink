package io.github.watchlink.healthsync;

import java.lang.reflect.Method;
import java.util.*;
import org.json.JSONObject;

/** Native file and legacy gzip-JSON formats verified in OneTimeSportStore, SyncOneTimeSport
 * and SportRecordHelper. Sparse timelines use the native JSON path to preserve missing data. */
public final class OHealthWorkoutFiles {
    private static final String PROTO="com.heytap.health.protocol.fitness.FitnessProtoV2$";
    private final ClassLoader loader;private final Method write,read;
    public OHealthWorkoutFiles(ClassLoader loader,Map<String,String> symbols)throws Exception {
        this.loader=loader;
        write=method(symbols.get("SportFileWrite"),String.class,byte[].class);
        read=method(symbols.get("SportFileRead"),String.class);
        if (write.getDeclaringClass() != read.getDeclaringClass() || write.getReturnType() != String.class
                || !java.lang.reflect.Modifier.isStatic(write.getModifiers()) || !java.lang.reflect.Modifier.isStatic(read.getModifiers())
                || read.getReturnType() != Class.forName("com.heytap.databaseengine.model.OneTimeSport", false, loader)
                || read.getReturnType().getMethod("getData").getReturnType() != String.class)
            throw new NoSuchMethodException("WORKOUT_FILE_CONTRACT_UNAVAILABLE");
    }
    private Method method(String ref,Class<?>...args)throws Exception {if(ref==null)throw new IllegalStateException("WORKOUT_FILE_CONTRACT_UNAVAILABLE");String[] p=ref.split("#");Method m=Class.forName(p[0],false,loader).getDeclaredMethod(p[1],args);m.setAccessible(true);return m;}
    private Object builder(String name)throws Exception{return Class.forName(PROTO+name,false,loader).getMethod("newBuilder").invoke(null);}
    private static void add(Object builder,String field,List<?> values)throws Exception{HostDatabase.call(builder,"addAll"+field,new Class<?>[]{Iterable.class},values);}
    private static void attach(Object file,String field,Object builder)throws Exception{Object value=HostDatabase.call(builder,"build");HostDatabase.call(file,"set"+field,new Class<?>[]{value.getClass()},value);}
    public String write(WorkoutRecord r,String id)throws Exception {
        if(!r.detail().aligned())return SequenceCodec.encodeOhealth(new JSONObject(columns(r)).toString());
        Object file=builder("SportRecordFilePB");HostDatabase.call(file,"setSportId",new Class<?>[]{String.class},id);HostDatabase.call(file,"setOsType",new Class<?>[]{int.class},1);HostDatabase.call(file,"setDetailEncodingVersion",new Class<?>[]{int.class},1);
        if(!r.track().points().isEmpty()){
            Object gps=builder("SportRecordGpsData");List<Long> time=new ArrayList<>();List<Integer> lat=new ArrayList<>(),lon=new ArrayList<>(),state=new ArrayList<>();List<Float> speed=new ArrayList<>();
            for(var p:r.track().points()){time.add(p.time());lat.add((int)Math.round(p.latitude()*1e6));lon.add((int)Math.round(p.longitude()*1e6));state.add(0);speed.add((float)gpsSpeed(r,p.time()));}
            for(var e:Map.of("Timestamp",time,"Latitude",lat,"Longitude",lon,"State",state,"Speed",speed).entrySet())add(gps,e.getKey(),e.getValue());attach(file,"GpsData",gps);
        }
        Object detail=builder("SportRecordDetailData");boolean timeWritten=false;
        for(var e:r.detail().series().entrySet()){
            String key=e.getKey();if(Set.of("speed","recoveryHeartRate").contains(key))continue;
            if(!timeWritten){add(detail,"Timestamp",e.getValue().stream().map(WorkoutDetail.Sample::time).collect(java.util.stream.Collectors.toList()));timeWritten=true;}
            add(detail,Character.toUpperCase(key.charAt(0))+key.substring(1),e.getValue().stream().map(p->(int)Math.round(p.value())).collect(java.util.stream.Collectors.toList()));
        }if(timeWritten)attach(file,"DetailData",detail);
        var recovery=r.detail().series().get("recoveryHeartRate");if(recovery!=null){Object data=builder("RecoveryHeartRateData");add(data,"Timestamp",recovery.stream().map(WorkoutDetail.Sample::time).collect(java.util.stream.Collectors.toList()));add(data,"HeartRateValue",recovery.stream().map(p->(int)Math.round(p.value())).collect(java.util.stream.Collectors.toList()));attach(file,"RecoveryHeartRate",data);}
        if(!r.detail().laps().isEmpty()){Object data=builder("SegmentData");add(data,"SegType",r.detail().laps().stream().map(p->11).collect(java.util.stream.Collectors.toList()));add(data,"Duration",r.detail().laps().stream().map(WorkoutDetail.Lap::seconds).collect(java.util.stream.Collectors.toList()));add(data,"Distance",r.detail().laps().stream().map(p->p.meters()*10).collect(java.util.stream.Collectors.toList()));add(data,"Pace",r.detail().laps().stream().map(WorkoutDetail.Lap::pace).collect(java.util.stream.Collectors.toList()));attach(file,"SegmentData",data);}
        byte[] bytes=(byte[])HostDatabase.call(HostDatabase.call(file,"build"),"toByteArray");
        String path=(String)write.invoke(null,WorkoutRecord.mode(r.sourceType())+"_"+Long.toHexString(r.start()/1000)+"_"+Long.toHexString(r.end()/1000),bytes);
        if(path==null||!path.endsWith(".pbce")||!matches(path,r))throw new IllegalStateException("WORKOUT_DETAIL_READBACK_MISMATCH");return path;
    }
    // Native ew0.c treats state=1 as paused; non-Phone GPS speed is sec/km.
    // GCJ02 gets an explicit read adapter; WGS84 uses native GPS -> AMap conversion.
    private static double gpsSpeed(WorkoutRecord r,long time){double speed=r.detail().speed(time);return r.track().coordinate().equals("WGS84")&&speed>0?1000/speed:speed;}
    private static Map<String,String> columns(WorkoutRecord r){Map<String,String> values=new TreeMap<>(r.detail().nativeColumns());if(!r.track().points().isEmpty()){
        StringBuilder gps=new StringBuilder("5,time,Lat,Long,state,speed");for(var p:r.track().points())gps.append(',').append(p.time()).append(',').append(p.latitude()).append(',').append(p.longitude()).append(",0,").append(gpsSpeed(r,p.time()));values.put("gps",gps.toString());}return values;}
    public boolean matches(String stored,WorkoutRecord r)throws Exception {
        if(stored==null||stored.isBlank())return false;String json;
        if(stored.endsWith(".pbce")){Object row=read.invoke(null,stored);if(row==null)return false;json=(String)HostDatabase.call(row,"getData");}else json=SequenceCodec.ohealth(stored);
        JSONObject actual=new JSONObject(json);for(var e:columns(r).entrySet()){
            String[] expected=e.getValue().split(","),found=actual.optString(e.getKey(),"").split(",");if(expected.length!=found.length){io.github.watchlink.alarm.probe.ProbeLog.info("HEALTH_SYNC_WORKOUT_DATA_DIFF field="+e.getKey()+" expected="+expected.length+" actual="+found.length);return false;}
            int header=Integer.parseInt(expected[0])+1;
            for(int i=0;i<expected.length;i++){if(i<header){if(!expected[i].equals(found[i])){io.github.watchlink.alarm.probe.ProbeLog.info("HEALTH_SYNC_WORKOUT_HEADER_DIFF field="+e.getKey()+" index="+i);return false;}}else if(!sameValue(e.getKey(),i-header,Double.parseDouble(expected[i]),Double.parseDouble(found[i]))){io.github.watchlink.alarm.probe.ProbeLog.info("HEALTH_SYNC_WORKOUT_VALUE_DIFF field="+e.getKey()+" index="+i);return false;}}
        }return true;
    }
    static boolean sameValue(String key, int index, double expected, double actual) {
        if (!Double.isFinite(expected) || !Double.isFinite(actual)) return false;
        if (!key.equals("gps")) return Math.abs(expected - actual) <= .01;
        // Native protobuf stores coordinates in millionths of a degree and speed as float.
        return switch (index % 5) {
            case 1, 2 -> Math.abs(expected - actual) <= .000002;
            case 4 -> Float.isFinite((float)expected) && (float)expected == (float)actual;
            default -> expected == actual;
        };
    }
}
