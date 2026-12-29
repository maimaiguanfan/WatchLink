package io.github.watchlink.xposed;

import org.junit.*;import static org.junit.Assert.*;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.reference.StringReference;
import java.io.*;import java.nio.file.*;import java.nio.charset.StandardCharsets;import java.util.*;import java.util.zip.ZipFile;
import io.github.watchlink.healthsync.*;

/** Opt-in offline validation of actual APK strings and every affected compiled Room query. */
public class HealthSyncContractsTest {
 @Test public void huaweiNotificationPromptsResolveSeparately()throws Exception {
  String apk=System.getenv("WATCHLINK_HUAWEI_APK");Assume.assumeTrue(apk!=null);
  var symbols=HealthPromptSymbolResolver.resolve(null,apk);
  assertEquals(HealthPromptSymbolResolver.KEYS,symbols.keySet());
  assertEquals("Both native home card layouts",2,symbols.get("StepPrompts").split(";").length);
  assertTrue(symbols.get("NoticePrompt").startsWith("com.huawei.health.MainActivity#"));
  assertFalse(symbols.values().stream().anyMatch(v->v.contains("NotificationMessageSettingActivity")));
  symbols.forEach((k,v)->System.out.println(k+"="+v));
 }
 @Test public void nativeDeviceControllerAndItemContractsHaveUniqueShapes()throws Exception {
  String apk=System.getenv("WATCHLINK_OHEALTH_APK");Assume.assumeTrue(apk!=null);
  var symbols=OHealthSymbolResolver.resolve(null,apk);
  verifyOHealthContracts(apk, symbols, OHealthSymbolResolverTest.is613(symbols));
 }
 static void verifyOHealthContracts(String apk, Map<String,String> symbols, boolean health613)throws Exception {
  Map<String,com.android.tools.smali.dexlib2.iface.ClassDef> classes=new HashMap<>();
  try(var zip=new ZipFile(apk)){var es=zip.entries();while(es.hasMoreElements()){var e=es.nextElement();if(!e.getName().matches("classes(?:[0-9]+)?\\.dex"))continue;
   try(var in=new BufferedInputStream(zip.getInputStream(e))){for(var c:DexBackedDexFile.fromInputStream(null,in).getClasses())classes.put(c.getType(),c);}
  }}
  var chartComponent=classes.get("Lcom/github/mikephil/charting/components/ComponentBase;");assertNotNull(chartComponent);
  assertEquals(1,shape(chartComponent,"Landroid/graphics/Typeface;",List.of()).stream().filter(m->m.getName().equals("getTypeface")).count());
  assertEquals(1,shape(chartComponent,"V",List.of("Landroid/graphics/Typeface;")).stream().filter(m->m.getName().equals("setTypeface")).count());
  var home=classes.get("Lcom/heytap/health/home/HomeFragment;");assertNotNull(home);
  var pull=shape(home,"V",List.of()).stream().filter(m->{
    if(m.getImplementation()==null)return false;
    for(var i:m.getImplementation().getInstructions())if(i instanceof ReferenceInstruction r&&r.getReference() instanceof StringReference t&&t.getString().equals("Sync all when home tab pull to refresh"))return true;
    return false;
  }).toList();assertEquals("Pull refresh entry",1,pull.size());
  var segment=classes.get("Lcom/coui/appcompat/segmentbutton/COUISegmentButtonLayout;");assertNotNull(segment);
  assertEquals(1,shape(segment,"V",List.of("[Ljava/lang/String;")).stream().filter(m->m.getName().equals("setSegmentButtons")).count());
  assertEquals(1,shape(segment,"V",List.of("I")).stream().filter(m->m.getName().equals("selectSegmentAt")).count());
  assertEquals(1,shape(segment,"V",List.of("F")).stream().filter(m->m.getName().equals("setSegmentHeight")).count());
  assertEquals(1,shape(segment,"Landroid/widget/TextView;",List.of("I")).stream().filter(m->m.getName().equals("getSegmentAt")).count());
  var segmentListener="Lcom/coui/appcompat/segmentbutton/COUISegmentButtonLayout$OnSegmentSelectedListener;";
  assertEquals(1,shape(segment,"V",List.of(segmentListener)).stream().filter(m->m.getName().equals("setOnSegmentSelectedListener")).count());
  assertEquals(1,shape(classes.get(segmentListener),"V",List.of("I")).size());
  var healthSegment=classes.get("Lcom/heytap/health/base/ui/widget/HealthSegmentButtonLayout;");assertNotNull(healthSegment);
  assertEquals(segment.getType(),healthSegment.getSuperclass());
  assertEquals(1,shape(healthSegment,"V",List.of("Landroid/content/Context;")).stream().filter(m->m.getName().equals("<init>")).count());
  assertEquals(1,classes.values().stream().filter(c->c.getType().startsWith("Lcom/heytap/health/device/tab/itemview/")&&strings(c).contains("AddDeviceItem")).count());
  // OPPO's shipped JNI is the scoring authority; no Huawei score or replacement formula.
  var scoreClass=classes.get("Lcom/heytap/health/sleepcheck/jni/SleepAnalysisAlgorithm;");assertNotNull(scoreClass);
  assertTrue(strings(scoreClass).contains("sleepAnalysis"));
  String user="Lcom/heytap/health/sleepcheck/para/SnoreUserBean;", osa="Lcom/heytap/health/sleepcheck/para/OsaResult;";
  String result=health613?"I":"Lcom/heytap/health/sleepcheck/result/SleepCheckAndSleepScoreResult;";
  var scoreMethods=staticShape(scoreClass,result,health613 ? List.of("I","J","J","[S","I",user,osa)
    : List.of("I","J","J","[S","[B","I",user,osa));
  assertEquals(1,scoreMethods.size());
  var score=scoreMethods.get(0);
  assertEquals(0x108,score.getAccessFlags()&0x108);
  assertEquals("com.heytap.health.sleepcheck.jni.SleepAnalysisAlgorithm#"+score.getName(),symbols.get("SleepScoreAlgorithm"));
  if(!health613)assertTrue(hasField(classes.get(result),"sleepScore","I"));
  assertTrue(hasField(classes.get("Lcom/heytap/health/sleepcheck/para/SnoreUserBean;"),"age","I"));
  for(String field:List.of("osaLevel","continueSpo2","snore","stepSpo2"))assertTrue(hasField(classes.get("Lcom/heytap/health/sleepcheck/para/OsaResult;"),field,"I"));
  assertEquals(1,shape(classes.get("Lcom/heytap/databaseengine/api/SportHealthDataAPI;"),"Lio/reactivex/rxjava3/core/Observable;",List.of("Ljava/lang/String;")).stream().filter(m->m.getName().equals("getUserInfo")).count());
  for(String table:List.of("DBSleepDataStatTable","DBSleepDayStat"))assertTrue(classes.values().stream().flatMap(c->strings(c).stream()).anyMatch(sql->sql.startsWith("CREATE TABLE")&&sql.contains("`"+table+"`")&&sql.contains("`sleep_score`")));
  var provider=classes.get("Lcom/heytap/health/core/provider/SportHealthProvider;");assertNotNull(provider);
  assertEquals(1,shape(provider,"Landroid/database/Cursor;",List.of("Landroid/net/Uri;","[Ljava/lang/String;","Ljava/lang/String;","[Ljava/lang/String;","Ljava/lang/String;")).stream().filter(m->m.getName().equals("query")).count());
  assertTrue("Native open data paths",strings(provider).containsAll(Set.of("self/sport","assistantScreen/sport",
    "open/sportData","brenno/sport","open/weeklySteps","open/stepDetail","open/stepCheckin",
    "open/heartRate","open/heartRateStat","open/sleepData","open/sleepGrad",
    "open/physicalMental","open/physicalMentalStat","open/sportRecord")));
  var observers=classes.values().stream().filter(c->{var s=strings(c);return s.contains("StepDataObserverManager")
    &&s.contains("content://com.heytap.health.sporthealthprovider/self/sport");}).toList();
  assertEquals("Shared desktop/seedling content observer",1,observers.size());
  var sportsReceiver=classes.get("Lcom/health/health_seedlingcard/adapter/SportsRecordAdapter$healthDataRefreshReceiver$1;");
  if(health613) assertNull("6.13 uses the open/sportRecord provider without the legacy receiver",sportsReceiver);
  else {
   assertNotNull(sportsReceiver);
   assertEquals("Landroid/content/BroadcastReceiver;", sportsReceiver.getSuperclass());
   assertTrue(strings(sportsReceiver).containsAll(Set.of("com.heytap.health.action_data_refresh","refresh_type")));
  }
  var seedReceiver=classes.get("Lcom/health/health_seedlingcard/receiver/HealthSeedCardReceiver;");
  assertNotNull(seedReceiver);assertTrue(strings(seedReceiver).contains("com.heytap.health.sleep.ACTION_SLEEP_STAT_REFRESH"));
  var sport=symbols.get("SportFileRead").split("#");
  var helper=classes.get("L"+sport[0].replace('.','/')+";");
  assertEquals(sport[0],symbols.get("SportFileWrite").split("#")[0]);
  String sportModel="Lcom/heytap/databaseengine/model/OneTimeSport;";
  assertEquals(1,staticShape(helper,sportModel,List.of("Ljava/lang/String;")).stream()
          .filter(m->m.getName().equals(sport[1])).count());
  assertEquals(1,staticShape(helper,"Ljava/lang/String;",List.of("Ljava/lang/String;","[B")).stream()
          .filter(m->m.getName().equals(symbols.get("SportFileWrite").split("#")[1])).count());
  assertEquals(1,shape(classes.get(sportModel),"Ljava/lang/String;",List.of()).stream()
          .filter(m->m.getName().equals("getData")&&(m.getAccessFlags()&1)!=0).count());
  String proto="Lcom/heytap/health/protocol/fitness/FitnessProtoV2$";
  Map<String,List<String>> vectors=Map.of("SportRecordGpsData",List.of("Timestamp","Latitude","Longitude","State","Speed"),
    "SportRecordDetailData",List.of("Timestamp","HeartRate","Frequency","Elevation","Pace"),
    "RecoveryHeartRateData",List.of("Timestamp","HeartRateValue"),"SegmentData",List.of("SegType","Duration","Distance","Pace"));
  for(var entry:vectors.entrySet()){
    var builder=classes.get(proto+entry.getKey()+"$Builder;");assertNotNull(entry.getKey(),builder);
    for(String column:entry.getValue()){int found=0;for(var m:builder.getMethods())if(m.getName().equals("addAll"+column)&&m.getParameterTypes().equals(List.of("Ljava/lang/Iterable;")))found++;assertEquals(entry.getKey()+"."+column,1,found);}
  }
  var tracker=classes.get("Landroidx/room/InvalidationTracker;");assertNotNull(tracker);
  assertEquals(1,shape(tracker,"V",List.of("Ljava/util/Set;")).stream().filter(m->m.getName().startsWith("notifyObserversByTableNames")).count());
  var controller=classes.get("Lcom/heytap/health/device/tab/controller/DeviceTabAdapterController;");assertNotNull(controller);
  String info="Lcom/heytap/health/devicemanager/processor/bean/UserDeviceInfo;";
  assertEquals(1,shape(controller,info,List.of()).size());assertEquals(1,shape(controller,"Z",List.of(info)).size());assertEquals(1,shape(controller,"V",List.of(info,"Ljava/lang/String;")).size());
  long mutableStrings=0,sets=0;for(var f:controller.getFields()){if(f.getType().equals("Ljava/lang/String;")&&(f.getAccessFlags()&(8|16))==0)mutableStrings++;if(f.getType().equals("Lcom/heytap/health/devicemanager/lock/LockSortTreeSet;"))sets++;}assertEquals(health613?4:1,mutableStrings);assertEquals(1,sets);
  int items=0;
  nativePanelContracts(classes,symbols);
  nativeEcgPresentationContracts(classes,symbols);
  // Phone-source shutdown uses only these unique native field/method shapes.
  for(String key:OHealthPhoneSymbols.KEYS){
   String[] target=symbols.get(key).split("#");var cls=classes.get("L"+target[0].replace('.','/')+";");assertNotNull(key,cls);
   List<String> args=switch(key){case "PhoneStepEvent" -> List.of("Landroid/hardware/SensorEvent;");
    case "PhoneStepObserver", "PhoneSportPermissionRender" -> List.of("Z");case "PhoneStepCardBind" -> OHealthPhoneSymbols.BIND_ARGS;
    case "PhoneSleepCardBind", "PhoneDailyPermissionBind", "PhoneSportPermissionBind" -> List.of("Landroid/content/Context;","Landroid/view/View;");
    case "PhoneHeartInit" -> List.of("Landroid/view/View;");default -> List.of();};
   int matched=0;for(var m:cls.getMethods())if(m.getName().equals(target[1])&&m.getReturnType().equals("V")&&m.getParameterTypes().equals(args))matched++;assertEquals(key,1,matched);
  }
  var sportPermission=classes.get("L"+symbols.get("PhoneSportPermissionRender").split("#")[0].replace('.','/')+";");
  int sportRoots=0;for(var f:sportPermission.getFields())if(f.getType().equals("Landroid/view/View;")&&(f.getAccessFlags()&8)==0)sportRoots++;
  assertEquals("Shared permission card has one native root",1,sportRoots);
  var phoneService=classes.get("Lcom/heytap/sports/step/stepdaemon/sensor/SportService;");
  String phoneSensor="L"+symbols.get("PhoneStepEvent").split("#")[0].replace('.','/')+";";
  String phoneObserver="L"+symbols.get("PhoneStepObserver").split("#")[0].replace('.','/')+";";
  assertTrue(classes.get(phoneSensor).getInterfaces().contains("Landroid/hardware/SensorEventListener;"));
  assertEquals("Landroid/database/ContentObserver;",classes.get(phoneObserver).getSuperclass());
  for(String type:List.of("Ljava/lang/ref/WeakReference;","Ljava/util/concurrent/atomic/AtomicBoolean;","Z",phoneSensor,phoneObserver)){
   List<com.android.tools.smali.dexlib2.iface.Field> found=new ArrayList<>();
   for(var field:phoneService.getFields())if(field.getType().equals(type))found.add(field);
   assertEquals(type,1,found.size());assertEquals(type.equals("Ljava/lang/ref/WeakReference;"),(found.get(0).getAccessFlags()&8)!=0);
  }
  for(String type:List.of("HeartMeasureCard","HeartMeasureRecordCard"))assertNotNull(classes.get("Lcom/heytap/health/heartrate/measure/ui/"+type+";"));
  var base=classes.get("L"+symbols.get("HomeBaseCard").replace('.','/')+";");assertNotNull(base);
  var bind=shape(base,"V",List.of("Landroidx/recyclerview/widget/RecyclerView$ViewHolder;","I","Landroid/content/Context;"));
  assertEquals(health613?3:1,bind.size());
  assertEquals(1,bind.stream().filter(m -> m.getName().equals(symbols.get("HomeBaseCardBind"))).count());
  var refresh=shape(base,"V",List.of()).stream().filter(m->(m.getAccessFlags()&(1|1024))==(1|1024)).toList();
  assertEquals(1,refresh.size());assertEquals(symbols.get("HomeBaseCardRefresh"),refresh.get(0).getName());
  int activityFields=0;for(var f:base.getFields())if((f.getAccessFlags()&8)==0&&f.getType().equals("Landroidx/fragment/app/FragmentActivity;"))activityFields++;
  assertTrue(activityFields>0);
  for(String key:List.of("WristTemperatureCard","HRVCard"))assertEquals(base.getType(),classes.get("L"+symbols.get(key).replace('.','/')+";").getSuperclass());
  Set<String> expectedCards=new TreeSet<>();for(var c:classes.values())if(c.getType().startsWith("Lcom/heytap/health/main/card/")&&!c.getType().contains("$")&&(c.getAccessFlags()&1024)==0&&base.getType().equals(c.getSuperclass()))expectedCards.add(c.getType().substring(1,c.getType().length()-1).replace('/','.'));
  assertTrue(expectedCards.size()>=10);assertEquals(String.join(";",expectedCards),symbols.get("HomeCardClasses"));
  var option=classes.get("Lcom/heytap/databaseengine/option/DataReadOption;");
  for(String method:List.of("setCount","setSortOrder"))assertEquals(1,shape(option,"V",List.of("I")).stream().filter(m->m.getName().equals(method)).count());
  assertEquals(1,shape(option,"V",List.of("Ljava/lang/String;")).stream().filter(m->m.getName().equals("setDataReadType")).count());
  for(var entry:Map.of("HeartRate","getHeartRateValue","bloodoxygensaturation/BloodOxygenSaturation","getBloodOxygenSaturationValue","stress/Stress","getStressValue","Sleep","getEndTimestamp").entrySet()){
    var model=classes.get("Lcom/heytap/databaseengine/model/"+entry.getKey()+";");assertNotNull(entry.getKey(),model);
    assertMethod(classes,model,entry.getValue());assertMethod(classes,model,"getDeviceUniqueId");assertMethod(classes,model,"getSsoid");
  }
  var index=classes.get("Lcom/heytap/databaseengine/model/SleepIndex;");assertNotNull(index);
  for(String getter:List.of("getBasalBreathe","getSleepHeartRateRangeHigh","getAvgSleepHeartRate"))assertMethod(classes,index,getter);
  var heart=classes.get("Lcom/heytap/databaseengine/model/HeartRate;");assertNotNull(heart);
  assertEquals(1,shape(heart,"V",List.of("Ljava/lang/Integer;")).stream().filter(m->m.getName().equals("setReliability")).count());
  Map<String,List<String>> heartColumns=Map.of("DBHeartRate",List.of("ssoid","device_unique_id","data_created_timestamp","heart_rate_type","heart_rate_value","reliability","display","sync_status","updated"),
    "DBHeartRateDataStatTable",List.of("_id","ssoid","date","metadata","rest_hr","walk_avg_hr","sleep_base_hr","sync_status","updated"));
  Map<String,Set<String>> heartSchemas=new HashMap<>();
  for(var c:classes.values())for(var m:c.getMethods())if(m.getImplementation()!=null)for(var ins:m.getImplementation().getInstructions())if(ins instanceof ReferenceInstruction ref&&ref.getReference() instanceof StringReference str)
    for(String table:heartColumns.keySet())if(str.getString().startsWith("CREATE TABLE IF NOT EXISTS `"+table+"`"))heartSchemas.computeIfAbsent(table,k->new HashSet<>()).add(str.getString());
  for(var entry:heartColumns.entrySet()) {assertEquals(entry.getKey(),1,heartSchemas.get(entry.getKey()).size());String sql=heartSchemas.get(entry.getKey()).iterator().next();for(String col:entry.getValue())assertTrue(entry.getKey()+"."+col,sql.contains("`"+col+"`"));}
  var battery=classes.get("L"+symbols.get("DeviceBatteryRenderer").replace('.','/')+";");assertNotNull(battery);
  assertEquals(1,shape(battery,"V",List.of(info,"I")).stream().filter(m->m.getName().equals("<init>")).count());
  String[] content=symbols.get("DeviceBatteryContent").split("#");
  var compose=classes.get("L"+content[0].replace('.','/')+";");
  assertTrue(hasField(compose,content[1],"Landroidx/compose/runtime/MutableState;"));
  assertTrue(hasField(compose,symbols.get("DeviceBatteryAttach").split("#")[1],"Z"));
  assertMethod(classes,compose,"setContent");assertMethod(classes,compose,"disposeComposition");
  var header=classes.get("Lcom/heytap/health/device/tab/itemview/wearable/DeviceInfoItem;");
  Set<String> headerIds=new HashSet<>();boolean shellSize=false;
  for(var m:header.getMethods())if(m.getImplementation()!=null)for(var ins:m.getImplementation().getInstructions()){
   if(ins instanceof ReferenceInstruction ref&&ref.getReference() instanceof com.android.tools.smali.dexlib2.iface.reference.FieldReference f)headerIds.add(f.getName());
   if(ins instanceof com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction n&&n.getNarrowLiteral()==Float.floatToIntBits(256f))shellSize=true;
  }
  assertTrue("Native header uses 256dp watch",shellSize);
  assertTrue(headerIds.containsAll(Set.of("iv_device_battery","iv_device_tip_point","view_divider_connect","tv_device_tip_mode","tv_device_tip_battery","watch_view")));

  for(String name:symbols.get("DeviceItems").split(";")){var item=classes.get("L"+name.replace('.','/')+";");if((item.getAccessFlags()&1024)!=0)continue;
   for(String arg:List.of("Ljava/lang/Object;","Landroid/view/View;")){Set<String> names=new HashSet<>();for(var c=item;c!=null;c=classes.get(c.getSuperclass()))for(var m:shape(c,"V",List.of(arg)))if((m.getAccessFlags()&1024)!=0)names.add(m.getName());assertEquals(name+" "+arg,1,names.size());}items++;
  }assertTrue("Only the projected native item classes: "+symbols.get("DeviceItems"),items==OHealthSymbolResolver.DEVICE_TAGS.size());
  for(String tag:OHealthSymbolResolver.DEVICE_TAGS){
   var item=classes.get("L"+symbols.get("DeviceMenu:"+tag).replace('.','/')+";");assertNotNull(tag,item);
   if(tag.equals("DeviceInfoItem"))continue;
   assertNotNull("Native icon for "+tag,symbols.get("DeviceIcon:"+tag));
   boolean layout=false;Set<String> click=new HashSet<>();Set<String> ids=new HashSet<>();
   for(var c=item;c!=null;c=classes.get(c.getSuperclass()))for(var m:c.getMethods()){
    if((m.getAccessFlags()&1024)!=0&&m.getReturnType().equals("V")&&m.getParameterTypes().isEmpty())click.add(m.getName());
    if(m.getImplementation()!=null)for(var ins:m.getImplementation().getInstructions())if(ins instanceof com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction ref&&ref.getReference() instanceof com.android.tools.smali.dexlib2.iface.reference.FieldReference field){
     layout|=field.getName().equals("settings_viewholder_prominent");ids.add(field.getName());
    }
   }
   assertTrue(tag+" native layout",layout);assertEquals(tag+" click callback",1,click.size());
   assertTrue(tag+" native controls",ids.containsAll(Set.of("tv_prominent_vaule","iv_prominent_icon","tv_device_more_right","iv_device_more_point")));
  }
  var preview=classes.get("L"+symbols.get("EcgPreview").replace('.','/')+";");long times=0;
  for(var c=preview;c!=null;c=classes.get(c.getSuperclass()))for(var f:c.getFields())if(f.getType().equals("J")&&(f.getAccessFlags()&8)==0)times++;
  assertEquals("ECG list timestamp contract",1,times);
  var ecg=classes.get("Lcom/heytap/health/core/widget/charts/EcgLineChart;");assertNotNull(ecg);
  assertTrue(hasField(ecg,symbols.get("EcgPreviewBorder"),"Z"));
  assertEquals(health613?1:0,shape(ecg,"V",List.of("Z")).stream()
          .filter(m -> m.getName().equals("IsNeedOffsets") && (m.getAccessFlags()&1)!=0).count());
  for(String method:List.of("setStyle","setIsFullBackgroundEnabled","setEcgGain","getViewPortHandler","setGridLineColor","setAxisLineColor","setMiddleLineColor","setXAxisMinimum","setXAxisMaximum","setYAxisMinimum","setYAxisMaximum"))assertMethod(classes,ecg,method);
  var wrist=classes.get("Lcom/heytap/health/wrist_temperature/view/WristTemperatureChart;");
  var glu=classes.get("Lcom/heytap/health/core/widget/charts/GluCombineChart;");assertNotNull(glu);
  var previewMethods=shape(glu,"V",List.of("Ljava/util/List;","Ljava/util/List;"));
  assertEquals(1,previewMethods.size());
  assertEquals("com.heytap.health.core.widget.charts.GluCombineChart#"+previewMethods.get(0).getName(),symbols.get("HrvPreviewData"));
  var previewModes=shape(glu,"V",List.of("Z","Z"));assertEquals(1,previewModes.size());
  assertEquals("com.heytap.health.core.widget.charts.GluCombineChart#"+previewModes.get(0).getName(),symbols.get("HrvPreviewMode"));
  var hrvChart=classes.get("Lcom/heytap/health/hrv/hrv/view/HrvChart;");assertNotNull(hrvChart);
  assertEquals(glu.getType(),hrvChart.getSuperclass());
  assertEquals(1,shape(hrvChart,"V",List.of("Landroid/content/Context;")).stream().filter(m->m.getName().equals("<init>")).count());
  for(String method:List.of("setSectionDraw","setMaskColor","setXCutInterval","setTimeXAxisMinimum","setTimeXAxisMaximum","setXAxisTimeUnit","setYAxisRightValues","setLineStrokeWidth","getLineColor","getLineData","setViewPortOffsets","setTouchEnabled","setNoDataText","setDrawMarkers","setDrawBorders","setDrawGridBackground","getAnimator"))assertMethod(classes,hrvChart,method);
  var hrvPager=classes.get("Lcom/heytap/health/hrv/hrv/view/HrvDayViewPager$ChartPageAdapter;");assertNotNull(hrvPager);
  boolean nativeGap=false;
  for(var method:hrvPager.getMethods())if(method.getImplementation()!=null){
   boolean gapCall=false,gapValue=false,sectionCall=false;
   for(var ins:method.getImplementation().getInstructions()){
    if(ins instanceof ReferenceInstruction ref&&ref.getReference() instanceof com.android.tools.smali.dexlib2.iface.reference.MethodReference call){
     if(call.getName().equals("setXCutInterval"))gapCall=true;
     if(call.getName().equals("setSectionDraw"))sectionCall=true;
    }
    if(ins instanceof com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction literal&&literal.getNarrowLiteral()==Float.floatToIntBits(io.github.watchlink.healthsync.HrvCardData.GAP_MINUTES))gapValue=true;
   }
   nativeGap|=gapCall&&gapValue&&sectionCall;
  }
  assertTrue("HRV detail initializes its gap and section rendering",nativeGap);
  var stamped=classes.get("Lcom/heytap/health/core/widget/charts/data/TimeStampedData;");assertNotNull(stamped);
  assertEquals(1,shape(stamped,"V",List.of("J","F")).stream().filter(m->m.getName().equals("<init>")).count());
  var line=classes.get("Lcom/github/mikephil/charting/data/LineDataSet;");
  for(String method:List.of("setDrawCircles","setCircleRadius","setCircleColor"))assertMethod(classes,line,method);
  var commonCard=classes.get("Lcom/heytap/health/main/card/common/HealthCommonCardView;");assertNotNull(commonCard);
  assertEquals(1,shape(commonCard,"V",List.of("J")).stream().filter(m->m.getName().equals("setDataNoticeToTime")).count());
  assertEquals(1,shape(commonCard,"Landroid/widget/FrameLayout;",List.of()).stream().filter(m->m.getName().equals("getFrameLayout")).count());
  var nativeHrv=classes.get("L"+symbols.get("HRVCard").replace('.','/')+";");Set<String> hrvResources=new HashSet<>();
  for(var m:nativeHrv.getMethods())if(m.getImplementation()!=null)for(var ins:m.getImplementation().getInstructions())
   if(ins instanceof ReferenceInstruction ref&&ref.getReference() instanceof com.android.tools.smali.dexlib2.iface.reference.FieldReference field)hrvResources.add(field.getName());
  assertTrue(hrvResources.containsAll(Set.of("health_hrv_common_card","hrv_card_chart","tv_target_value")));

  assertEquals(1,shape(commonCard,"Ljava/lang/String;",List.of()).stream().filter(m->m.getName().equals("getTitle")).count());
  assertEquals(1,shape(commonCard,"V",List.of("Ljava/lang/String;","Ljava/lang/String;","Ljava/lang/String;")).size());
  for(String method:List.of("setDataModel","setDataContent","setDataNotice"))assertMethod(classes,commonCard,method);
  Set<String> nativeCardIds=new HashSet<>();
  for(var m:commonCard.getMethods())if(m.getImplementation()!=null)for(var ins:m.getImplementation().getInstructions())
   if(ins instanceof ReferenceInstruction ref&&ref.getReference() instanceof com.android.tools.smali.dexlib2.iface.reference.FieldReference field)nativeCardIds.add(field.getName());
  assertTrue(nativeCardIds.containsAll(Set.of("tv_title","tv_content","tv_notice","tv_tip2","iv_icon")));
  var wristCard=classes.get("L"+symbols.get("WristTemperatureCard").replace('.','/')+";");
  boolean nativeWristSize=false,nativeWristTitle=false;
  for(var m:wristCard.getMethods())if(m.getImplementation()!=null)for(var ins:m.getImplementation().getInstructions()){
   if(ins instanceof com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction n&&n.getNarrowLiteral()==Float.floatToIntBits(22f))nativeWristSize=true;
   if(ins instanceof ReferenceInstruction ref&&ref.getReference() instanceof com.android.tools.smali.dexlib2.iface.reference.FieldReference field&&field.getName().equals("health_wrist_temperature"))nativeWristTitle=true;
  }
  assertTrue("Native wrist populated value uses 22sp",nativeWristSize);assertTrue(nativeWristTitle);
  for(String method:List.of("getRendererRightYAxis","setRendererRightYAxis","isDrawMarkersEnabled","isHighlightPerDragEnabled","isHighlightPerTapEnabled","getIfIntercept","getMarker","setMarker","getHighlighted","highlightValues","getExtraLeftOffset","getExtraTopOffset","getExtraRightOffset","getExtraBottomOffset","setExtraOffsets","getOnTouchListener","setOnTouchListener","getOnChartGestureListener","setOnChartGestureListener","getTransformer","setOnChartValueSelectedListener","fitScreen"))assertMethod(classes,wrist,method);
  var xAxis=classes.get("Lcom/github/mikephil/charting/components/XAxis;");for(String method:List.of("isAvoidFirstLastClippingEnabled","setAvoidFirstLastClipping"))assertMethod(classes,xAxis,method);
  var animator=classes.get("Lcom/heytap/health/core/widget/charts/animator/CustomChartAnimator;");for(String method:List.of("getPhaseX","setPhaseX","getPhaseY","setPhaseY","makeChartVisible"))assertMethod(classes,animator,method);
  var axis=classes.get("Lcom/github/mikephil/charting/components/YAxis;");for(String method:List.of("getGranularity","isGranularityEnabled","getLabelCount","isForceLabelsEnabled","setLabelCount"))assertMethod(classes,axis,method);
  var viewport=classes.get("Lcom/github/mikephil/charting/utils/ViewPortHandler;");for(String method:List.of("getContentRect","getMatrixTouch","refresh","contentHeight"))assertMethod(classes,viewport,method);
  var layout=classes.get("Landroidx/constraintlayout/widget/ConstraintLayout$LayoutParams;");assertNotNull(layout);
  for(String field:List.of("startToStart","endToEnd","topToTop","topToBottom"))assertTrue(field,hasField(layout,field,"I"));
  assertEquals(1,shape(layout,"V",List.of(layout.getType())).stream().filter(m->m.getName().equals("<init>")).count());
  var touch=classes.get("Lcom/github/mikephil/charting/listener/BarLineChartTouchListener;");assertEquals(1,shape(touch,"V",List.of("Lcom/github/mikephil/charting/charts/BarLineChartBase;","Landroid/graphics/Matrix;","F")).stream().filter(m->m.getName().equals("<init>")).count());

 }
 private static void nativePanelContracts(Map<String,com.android.tools.smali.dexlib2.iface.ClassDef> classes,Map<String,String> symbols) {
  for(String key:OHealthPanelSymbols.KEYS)assertNotNull(key,symbols.get(key));
  var activity=classes.get(OHealthPanelSymbols.ACTIVITY);var panel=classes.get(OHealthPanelSymbols.PANEL);var vm=classes.get(OHealthPanelSymbols.VM);
  assertNotNull(activity);assertNotNull(panel);assertNotNull(vm);assertEquals(activity.getType(),panel.getSuperclass());
  for(String cls:List.of(OHealthPanelSymbols.ACTIVITY,OHealthPanelSymbols.PANEL)) {
   var c=classes.get(cls);
   assertEquals(1,shape(c,"V",List.of("Landroid/os/Bundle;")).stream().filter(m->m.getName().equals("onCreate")).count());
   assertEquals(1,shape(c,"V",List.of("Landroid/content/Intent;")).stream().filter(m->m.getName().equals("onNewIntent")).count());
   assertEquals(1,shape(c,"V",List.of()).stream().filter(m->m.getName().equals("onDestroy")).count());
  }
  assertEquals(1,shape(activity,"Z",List.of("Landroid/view/Menu;")).stream().filter(m->m.getName().equals("onPrepareOptionsMenu")).count());
  assertEquals(1,shape(activity,"Z",List.of("Landroid/view/MenuItem;")).stream().filter(m->m.getName().equals("onOptionsItemSelected")).count());
  var manager=classes.get("Lcom/oplus/mydevices/sdk/DeviceInfoManager;");assertNotNull(manager);
  String device="Lcom/oplus/mydevices/sdk/device/DeviceInfo;";
  for(String name:List.of("add","update","insertOrUpdateOnly"))assertEquals(name,1,shape(manager,"V",List.of(device)).stream().filter(m->m.getName().equals(name)&&(m.getAccessFlags()&1)!=0).count());
  assertEquals(1,shape(classes.get(device),"Ljava/lang/String;",List.of()).stream().filter(m->m.getName().equals("getDeviceId")).count());
  var bulk=shape(manager,"V",List.of("Ljava/util/List;")).stream().filter(m->m.getName().equals("updateAll")).toList();assertTrue(bulk.size()<=1);
  var bean=classes.get("L"+symbols.get("PanelBean").replace('.','/')+";");assertNotNull(bean);
  assertEquals(1,classes.values().stream().filter(c->strings(c).contains("DeviceDetailsBean{type=")).count());
  assertPanelAllocation(bean,vm);
  assertEquals(1,instanceFieldCount(bean,"Ljava/util/LinkedList;"));assertEquals(1,instanceFieldCount(bean,"Landroid/view/View$OnClickListener;"));
  for(String key:List.of("PanelBeanType","PanelBeanConnect","PanelBeanTitleRes","PanelBeanSummaryRes","PanelBeanActionId"))assertTrue(key,hasField(bean,symbols.get(key),"I"));
  for(String key:List.of("PanelBeanSku","PanelBeanIcon2d","PanelBeanTitle"))assertTrue(key,hasField(bean,symbols.get(key),"Ljava/lang/String;"));
  assertTrue(hasField(bean,symbols.get("PanelBeanLoad3d"),"Z"));assertTrue(hasField(activity,symbols.get("PanelTitleField"),"Ljava/lang/String;"));
  var action=shape(activity,"V",List.of("Ljava/lang/Integer;")).stream().filter(m->methodStrings(m).contains("ActionClick but device is null")).toList();
  assertEquals(1,action.size());assertEquals(symbols.get("PanelActionClick"),"com.heytap.health.linkage.ui.DeviceDetailsActivity#"+action.get(0).getName());
  var notify=shape(panel,"V",List.of("Ljava/util/List;")).stream().filter(m->methodStrings(m).contains("deviceInfoBeans")).toList();
  assertEquals(1,notify.size());assertEquals(symbols.get("PanelNotifyBeans"),"com.heytap.health.linkage.ui.DeviceDetailsPanelActivity#"+notify.get(0).getName());
  assertEquals(1,shape(activity,"V",List.of()).stream().filter(m->methodStrings(m).containsAll(Set.of("device_id","device_title"))).count());
  assertEquals(1,shape(vm,bean.getType(),List.of("I")).size());
  var battery=classes.get("L"+symbols.get("PanelBatteryItem").replace('.','/')+";");assertNotNull(battery);
  for(String type:List.of("I","Ljava/lang/String;","Z"))assertEquals(type,1,instanceFieldCount(battery,type));
  int total=0;for(var f:battery.getFields())if((f.getAccessFlags()&8)==0)total++;assertEquals(3,total);
  assertPanelAllocation(battery,vm);
  var face=classes.get("L"+symbols.get("PanelWatchFaceCard").replace('.','/')+";");assertNotNull(face);
  assertEquals("Lcom/heytap/sporthealth/blib/adapter/vb/JViewBean;",face.getSuperclass());
  assertEquals(1,instanceFieldCount(face,"Lcom/heytap/health/linkage/ui/DeviceWatchFaceAdapter;"));
  var function=classes.get("L"+symbols.get("PanelFunctionCard").replace('.','/')+";");assertTrue(strings(function).containsAll(Set.of("actionBean","functions")));
  assertTrue(instanceFieldCount(panel,"Ljava/util/ArrayList;")>0);
  assertTrue(instanceFieldCount(panel,"Lcom/heytap/sporthealth/blib/adapter/JVBrecvAdapter;")>0);
  assertMethod(classes,classes.get("Lcom/heytap/sporthealth/blib/adapter/JVBrecvAdapter;"),"notifyDataSetChanged");
  for(String type:List.of("id","string")) {
   var resources=classes.get("Lcom/heytap/health/linkage/R$"+type+";");assertNotNull(resources);
   for(String name:type.equals("id")?List.of("bt_connect","menu_disconnect"):List.of("device_info_setting_title","device_info_setting_summary"))assertTrue(name,hasField(resources,name,"I"));
  }
 }
 private static void assertPanelAllocation(com.android.tools.smali.dexlib2.iface.ClassDef type,com.android.tools.smali.dexlib2.iface.ClassDef vm) {
  var constructors=shape(type,"V",List.of()).stream().filter(m->m.getName().equals("<init>")).toList();
  if(constructors.size()==1)return;
  assertTrue(constructors.isEmpty());assertEquals("Ljava/lang/Object;",type.getSuperclass());
  // The host uses NEW_INSTANCE subtype followed by Object.<init> in the same register.
  boolean nativeParentInit=false;
  for(var m:vm.getMethods())if(m.getImplementation()!=null){Set<Integer> allocations=new HashSet<>();
   for(var ins:m.getImplementation().getInstructions())if(ins instanceof ReferenceInstruction r){
    if(ins.getOpcode()==com.android.tools.smali.dexlib2.Opcode.NEW_INSTANCE&&r.getReference() instanceof com.android.tools.smali.dexlib2.iface.reference.TypeReference t&&type.getType().equals(t.getType())&&ins instanceof com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction register)allocations.add(register.getRegisterA());
    if(r.getReference() instanceof com.android.tools.smali.dexlib2.iface.reference.MethodReference call&&call.getDefiningClass().equals("Ljava/lang/Object;")&&call.getName().equals("<init>")&&call.getParameterTypes().isEmpty()&&ins instanceof com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction registers&&allocations.contains(registers.getRegisterC()))nativeParentInit=true;
   }
  }assertTrue("Native parent constructor allocation for "+type.getType(),nativeParentInit);
 }
 private static long instanceFieldCount(com.android.tools.smali.dexlib2.iface.ClassDef c,String type){long count=0;for(var f:c.getFields())if((f.getAccessFlags()&8)==0&&f.getType().equals(type))count++;return count;}
 private static Set<String> methodStrings(com.android.tools.smali.dexlib2.iface.Method m){Set<String> out=new HashSet<>();if(m.getImplementation()!=null)for(var i:m.getImplementation().getInstructions())if(i instanceof ReferenceInstruction r&&r.getReference() instanceof StringReference text)out.add(text.getString());return out;}
 @Test public void myDevicesPlaceholderIconContractResolvesUniquely()throws Exception {
  String apk=System.getenv("WATCHLINK_MYDEVICES_APK");Assume.assumeTrue(apk!=null);
  var symbols=MyDevicesSymbolResolver.scanApk(apk);assertNotNull(symbols);
  assertTrue(symbols.ready());assertTrue(symbols.placeholderReady());
  String deviceType="Lcom/oplus/mydevices/domain/entities/device/DeviceType;";
  List<String> args=List.of("Ljava/lang/String;",deviceType,"Ljava/lang/Integer;");
  List<String> matches=new ArrayList<>();Set<String> callers=new HashSet<>();boolean typeName=false,clickParam=false,booleanFormat=false;
  String target="L"+symbols.placeholderIconClass().replace('.','/')+";";
  try(var zip=new ZipFile(apk)){var es=zip.entries();while(es.hasMoreElements()){var e=es.nextElement();if(!e.getName().matches("classes(?:[0-9]+)?\\.dex"))continue;
   try(var in=new BufferedInputStream(zip.getInputStream(e))){for(var c:DexBackedDexFile.fromInputStream(null,in).getClasses()){
    if(c.getType().equals("Lcom/oplus/mydevices/domain/entities/plugin/ClickParam;")) {
     assertEquals(1,shape(c,"Ljava/lang/String;",List.of()).stream().filter(m->m.getName().equals("getKey")).count());
     String format="Lcom/oplus/mydevices/domain/entities/plugin/ParamFormat;";
     assertEquals(1,shape(c,"V",List.of("Ljava/lang/String;","Ljava/lang/String;",format)).stream().filter(m->m.getName().equals("<init>")).count());
     assertEquals(1,shape(c,format,List.of()).stream().filter(m->m.getName().equals("getFormat")).count());
     assertEquals(1,shape(c,c.getType(),List.of("Ljava/lang/String;","Ljava/lang/String;",format)).stream().filter(m->m.getName().equals("copy")).count());clickParam=true;
    }

    if(c.getType().equals("Lcom/oplus/mydevices/domain/entities/plugin/ParamFormat;"))booleanFormat=hasField(c,"BOOLEAN",c.getType());
    if(c.getType().equals(deviceType))typeName=shape(c,"Ljava/lang/String;",List.of()).stream().anyMatch(m->m.getName().equals("getTypeName"));
    var candidates=shape(c,"I",args);
    if(candidates.size()==1&&strings(c).containsAll(Set.of("DevicePlaceholderIconHelper","plugin default icon failed: ")))
      matches.add(c.getType()+"#"+candidates.get(0).getName());
    for(var m:c.getMethods())if(m.getImplementation()!=null)for(var ins:m.getImplementation().getInstructions())
     if(ins instanceof ReferenceInstruction ref&&ref.getReference() instanceof com.android.tools.smali.dexlib2.iface.reference.MethodReference call
       &&call.getDefiningClass().equals(target)&&call.getName().equals(symbols.placeholderIconMethod())&&call.getParameterTypes().equals(args))callers.add(c.getType());
   }}
  }}
  assertEquals(List.of(target+"#"+symbols.placeholderIconMethod()),matches);assertTrue(typeName);assertTrue("Native click parameter copy ABI",clickParam);assertTrue("Native boolean parameter format",booleanFormat);
  assertTrue("Hidden card editor shares the helper",callers.contains("Lcom/oplus/mydevices/deviceui/edit/HiddenCardsEditFragment;"));
  assertTrue("Home card image loader also calls the helper",callers.size()>=2);
 }
 private static void nativeEcgPresentationContracts(Map<String,com.android.tools.smali.dexlib2.iface.ClassDef> classes,Map<String,String> symbols){
  String record="Lcom/heytap/databaseengine/model/ECGRecord;";
  var row=classes.get("L"+symbols.get("EcgRecordRow").replace('.','/')+";");assertNotNull(row);
  long times=0;for(var f:row.getFields())if((f.getAccessFlags()&8)==0&&f.getType().equals("J"))times++;assertEquals(1,times);
  var home=classes.get("L"+symbols.get("EcgHomeCard").replace('.','/')+";");assertNotNull(home);
  long models=0;for(var f:home.getFields())if((f.getAccessFlags()&8)==0&&f.getType().equals(record))models++;assertEquals(1,models);
  assertTrue(strings(home).contains("ECGCard"));
  assertEquals(1,shape(home,"V",List.of("Landroidx/recyclerview/widget/RecyclerView$ViewHolder;","I","Landroid/content/Context;")).stream().filter(m->m.getName().equals(symbols.get("HomeBaseCardBind"))).count());
  List<String> args=List.of("Lcom/heytap/sporthealth/blib/adapter/holder/JViewHolder;","I","Ljava/util/List;","Lcom/heytap/sporthealth/blib/adapter/face/OnViewClickListener;");
  for(var e:Map.of("EcgRecordRow","item_ecg_record_simp_msg","EcgRecordsHeader","item_ecg_records_head","EcgExpertHeader","item_ecg_expert_head_layout").entrySet()){
   var c=classes.get("L"+symbols.get(e.getKey()).replace('.','/')+";");assertNotNull(c);
   assertEquals(1,shape(c,"V",args).stream().filter(m->m.getName().equals("onBindViewHolder")).count());
   Set<String> layouts=new HashSet<>();for(var m:c.getMethods())if(m.getName().equals("bindLayout")&&m.getImplementation()!=null)for(var ins:m.getImplementation().getInstructions())if(ins instanceof ReferenceInstruction ref&&ref.getReference() instanceof com.android.tools.smali.dexlib2.iface.reference.FieldReference f&&f.getDefiningClass().endsWith("/R$layout;"))layouts.add(f.getName());
   assertEquals(Set.of(e.getValue()),layouts);
  }
  String[] service=symbols.get("EcgServiceBind").split("#");var layout=classes.get("L"+service[0].replace('.','/')+";");assertNotNull(layout);
  assertEquals(1,shape(layout,"V",List.of(record)).size());assertEquals(service[1],shape(layout,"V",List.of(record)).get(0).getName());
  assertTrue(strings(layout).contains("EcgServiceLayout > bindEcgRecord"));
  var footer=classes.get("Lcom/heytap/health/operation/ecg/weiget/BottomTipDecoration;");assertNotNull(footer);
  assertEquals(1,shape(footer,"V",List.of("Landroid/graphics/Canvas;","Landroidx/recyclerview/widget/RecyclerView;","Landroidx/recyclerview/widget/RecyclerView$State;")).stream().filter(m->m.getName().equals("onDrawOver")).count());
  assertTrue(hasField(classes.get("Landroidx/recyclerview/widget/RecyclerView$ViewHolder;"),"itemView","Landroid/view/View;"));
  // Resource names and native ownership/accessors used by the UI hooks, without changing models.
  var resource=classes.get("Lcom/heytap/health/operation/R$id;");
  for(String id:List.of("ecg_expert_layout","ecg_persion_state_layout","ecg_service_sffx","group_state","bt_ecg_add","fit_tv_edit","fit_tv_title","item_ecg_record_expert_state"))assertTrue(id,hasField(resource,id,"I"));
  assertTrue(hasField(classes.get("Lcom/heytap/health/healthecg/R$id;"),"tv_ecg_detail_note","I"));
  assertTrue(hasField(classes.get("Lcom/heytap/health/health/impl/R$id;"),"tv_content","I"));
  var common=classes.get("Lcom/heytap/health/main/card/common/HealthCommonCardView;");assertNotNull(common);
  assertEquals(1,shape(common,"V",List.of("Ljava/lang/String;")).stream().filter(m->m.getName().equals("setDataModel")).count());
  assertEquals(1,shape(common,"V",List.of("J")).stream().filter(m->m.getName().equals("setDataNoticeToTime")).count());
  assertEquals(1,shape(common,"Ljava/lang/String;",List.of()).stream().filter(m->m.getName().equals("getTitle")).count());
  assertTrue(hasField(classes.get("Lcom/heytap/health/health/R$string;"),"health_ecg_title","I"));
  for(String method:List.of("getDeviceUniqueId","getSsoid","getStartTimestamp","getClientDataId","getData"))assertMethod(classes,classes.get(record),method);
 }
 private static Set<String> strings(com.android.tools.smali.dexlib2.iface.ClassDef c){
  Set<String> out=new HashSet<>();for(var m:c.getMethods())if(m.getImplementation()!=null)for(var ins:m.getImplementation().getInstructions())
   if(ins instanceof ReferenceInstruction ref&&ref.getReference() instanceof StringReference str)out.add(str.getString());
  return out;
 }
 private static boolean hasField(com.android.tools.smali.dexlib2.iface.ClassDef c,String name,String type){for(var f:c.getFields())if(f.getName().equals(name)&&f.getType().equals(type))return true;return false;}
 private static void assertMethod(Map<String,com.android.tools.smali.dexlib2.iface.ClassDef> classes,com.android.tools.smali.dexlib2.iface.ClassDef c,String name){String owner=c.getType();for(var v=c;v!=null;v=classes.get(v.getSuperclass()))for(var m:v.getMethods())if(m.getName().equals(name))return;fail(owner+" missing method "+name);}
 private static List<com.android.tools.smali.dexlib2.iface.Method> staticShape(com.android.tools.smali.dexlib2.iface.ClassDef c,String result,List<String> args){var out=new ArrayList<com.android.tools.smali.dexlib2.iface.Method>();for(var m:c.getMethods())if((m.getAccessFlags()&8)!=0&&m.getReturnType().equals(result)&&m.getParameterTypes().equals(args))out.add(m);return out;}
 private static List<com.android.tools.smali.dexlib2.iface.Method> shape(com.android.tools.smali.dexlib2.iface.ClassDef c,String result,List<String> args){var out=new ArrayList<com.android.tools.smali.dexlib2.iface.Method>();for(var m:c.getMethods())if((m.getAccessFlags()&8)==0&&m.getReturnType().equals(result)&&m.getParameterTypes().equals(args))out.add(m);return out;}
 @Test public void huaweiReaderAndCodecAnchorsAreUnambiguous()throws Exception {
  String apk=System.getenv("WATCHLINK_HUAWEI_APK");Assume.assumeTrue(apk!=null);
  var cache=new ApkSymbolCache(new ClockSymbolResolverTest.MemoryPrefs());var symbols=HealthSymbolResolver.resolve(null,cache,apk);assertNotNull(symbols);assertTrue(symbols.completeSdk());
  Set<String> sequenceReaders=new HashSet<>(),gzipReaders=new HashSet<>();boolean motionPath=false;
  try(var zip=new ZipFile(apk)){assertNotNull(zip.getEntry("assets/dict_config.txt"));var es=zip.entries();while(es.hasMoreElements()){var e=es.nextElement();if(!e.getName().matches("classes(?:[0-9]+)?\\.dex"))continue;
   try(var in=new BufferedInputStream(zip.getInputStream(e))){for(var c:DexBackedDexFile.fromInputStream(null,in).getClasses())for(var m:c.getMethods())if(m.getImplementation()!=null){
    boolean sequence=false,gzip=false;for(var i:m.getImplementation().getInstructions())if(i instanceof ReferenceInstruction r){
     if(r.getReference() instanceof StringReference str){if(str.getString().contains("read sequence detail from file,name:"))sequence=true;if(c.getType().equals("Lcom/huawei/hwfoundationmodel/trackmodel/MotionPath;")&&str.getString().equals("tp=lbs"))motionPath=true;}
     if(r.getReference() instanceof com.android.tools.smali.dexlib2.iface.reference.MethodReference call&&call.getDefiningClass().equals("Ljava/util/zip/GZIPInputStream;"))gzip=true;
    }
    if(sequence&&m.getReturnType().equals("Ljava/lang/String;")&&m.getParameterTypes().equals(List.of("Ljava/lang/String;")))sequenceReaders.add(c.getType()+"#"+m.getName());
    if(gzip&&c.getType().equals("Lcom/huawei/hihealth/util/HiZipUtil;")&&m.getReturnType().equals("Ljava/lang/String;")&&m.getParameterTypes().equals(List.of("Ljava/lang/String;")))gzipReaders.add(m.getName());
   }}
  }}assertEquals(1,sequenceReaders.size());assertEquals(1,gzipReaders.size());assertTrue(motionPath);
 }
 @Test public void exportNativeSchemasAndAdaptedQueries()throws Exception {
  String apk=System.getenv("WATCHLINK_OHEALTH_APK"),out=System.getenv("WATCHLINK_CONTRACT_OUTPUT");Assume.assumeTrue(apk!=null&&out!=null);
  CloudPolicy.replace(CloudPolicy.TABLES.stream().map(t->new CloudPolicy.Range("account-a",t.name(),0,20,20261205,20261205)).toList());
  List<String> schema=List.of();Set<String> queries=new TreeSet<>();
  try(var zip=new ZipFile(apk)){var es=zip.entries();while(es.hasMoreElements()){var e=es.nextElement();if(!e.getName().matches("classes(?:[0-9]+)?\\.dex"))continue;
   try(var in=new BufferedInputStream(zip.getInputStream(e))){for(var c:DexBackedDexFile.fromInputStream(null,in).getClasses()){
    List<String> tables=new ArrayList<>();for(var m:c.getMethods())if(m.getImplementation()!=null)for(var i:m.getImplementation().getInstructions())if(i instanceof ReferenceInstruction r&&r.getReference() instanceof StringReference str){String sql=str.getString();
     if(sql.startsWith("CREATE TABLE IF NOT EXISTS `DB"))tables.add(sql);
     if(sql.toLowerCase(Locale.ROOT).startsWith("select ")){String adapted=CloudPolicy.adaptSql(HrvQuery.adaptSql(sql,true,true));if(!adapted.equals(sql))queries.add(adapted);}
    }if(tables.size()>schema.size())schema=tables;
   }}
  }}
  assertTrue("Room schema missing",schema.size()>70);assertTrue("Upload queries missing",queries.size()>20);
  String workoutSchema=schema.stream().filter(s->s.contains("`DBOneTimeSport`")).findFirst().orElseThrow();
  for(String column:List.of("data_version","device_category","data","sync_status","updated"))assertTrue("Workout correction column "+column,workoutSchema.contains("`"+column+"`"));
  var lines=new ArrayList<String>();for(String s:schema)lines.add("schema\t"+Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8)));for(String s:queries)lines.add("query\t"+Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8)));
  for(var t:CloudPolicy.TABLES){lines.add("column\t"+t.name()+"\t"+t.time()+"\t"+t.source()+"\t"+t.updated());}
  for(String table:List.of("DBPhysicalMentalStatus","DBPhysicalMentalStat","DBSportDataStat")){
   String sql=CloudPolicy.adaptSql("SELECT * FROM "+table+" WHERE ssoid=? AND sync_status=0");lines.add("fixture\t"+Base64.getEncoder().encodeToString(sql.getBytes(StandardCharsets.UTF_8)));
  }
  // Compile the real sparse-history predicate in SQLite as well as checking tree depth in JVM.
  List<CloudPolicy.Range> sparse=new ArrayList<>();for(int i=0;i<4000;i++)sparse.add(new CloudPolicy.Range("account-a","DBHeartRate",i*3L,i*3L,20261205,20261205));
  CloudPolicy.replace(sparse);String stress=CloudPolicy.adaptSql("SELECT * FROM DBHeartRate WHERE ssoid=? AND sync_status=0");
  lines.add("query\t"+Base64.getEncoder().encodeToString(stress.getBytes(StandardCharsets.UTF_8)));
  Files.write(Path.of(out),lines,StandardCharsets.UTF_8);CloudPolicy.reset();
 }
}
