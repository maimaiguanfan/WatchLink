package io.github.watchlink.xposed;

import androidx.annotation.RequiresApi;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import io.github.libxposed.api.XposedInterface;
import io.github.watchlink.alarm.probe.ProbeLog;
import io.github.watchlink.healthsync.EcgPayload;
import io.github.watchlink.healthsync.EcgRecord;
import io.github.watchlink.healthsync.HealthSyncConfig;
import io.github.watchlink.healthsync.HostDatabase;
import io.github.watchlink.healthsync.SequenceCodec;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.*;

/** OHealth 6111100 native ECG history/detail views, with a separate decoder for Huawei samples. */
@RequiresApi(34)
final class OHealthEcgBridge implements AutoCloseable, Application.ActivityLifecycleCallbacks {
    private final XposedInterface module;
    private final ClassLoader loader;
    private final Application app;
    private final SharedPreferences settings;
    private final OHealthUiBridge owner;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,15,TimeUnit.SECONDS,new LinkedBlockingQueue<>(128),r->{Thread t=new Thread(r,"WatchLink-ecg-view");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
    private final Map<View,Binding> bindings=new WeakHashMap<>();
    private final List<XposedInterface.HookHandle> handles=new ArrayList<>();
    private static final class Binding {
        final String account;volatile boolean owned,cancelled;volatile int generation,heightPx;FutureTask<Void> task;View.OnAttachStateChangeListener listener;View.OnLayoutChangeListener layout;
        Binding(String account,boolean owned){this.account=account;this.owned=owned;}String account(){return account;}
    }
    private record PreviewKey(String account,String recordId,long timestamp,float span){}
    private record PreviewData(io.github.watchlink.healthsync.EcgPreview.Window window,ArrayList<Object> entries){}
    private final android.util.LruCache<PreviewKey,PreviewData> previews=new android.util.LruCache<>(32);
    private java.lang.reflect.Field previewBorder;
    private Method previewOffsetSetter;
    private Method baseSetData;
    private java.lang.reflect.Field pointsField,horizontalOffset;
    private record RecordKey(String account,String id,long timestamp){}
    private record CachedRecord(EcgRecord record,long at){}
    // Shared by result labels and waveforms on the single worker; bounded to eight recordings.
    private final android.util.LruCache<RecordKey,CachedRecord> records=new android.util.LruCache<>(8);
    private OHealthEcgPresentation presentation;
    private volatile boolean closed;
    OHealthEcgBridge(XposedInterface module,ClassLoader loader,Context app,SharedPreferences settings,OHealthUiBridge owner) {
        this.module=module;this.loader=loader;this.app=(Application)app;this.settings=settings;this.owner=owner;
        worker.allowCoreThreadTimeOut(true);
    }
    private boolean enabled(){return !closed&&io.github.watchlink.healthsync.HealthSyncConfig.option(settings,HealthSyncConfig.ENABLED,false)&&io.github.watchlink.healthsync.HealthSyncConfig.option(settings,HealthSyncConfig.ECG,false);}
    void installEarly()throws Exception {
        if(closed||presentation!=null)return;
        presentation=new OHealthEcgPresentation(module,loader,app,owner,this::enabled,worker,this::readRecord);
        presentation.installEarly();
    }
    @androidx.annotation.WorkerThread
    void install()throws Exception {
        Class<?> chart=Class.forName("com.heytap.health.healthecg.view.ECGChart",false,loader);
        var info=app.getApplicationInfo();List<String> sources=new ArrayList<>();sources.add(info.sourceDir);if(info.splitSourceDirs!=null)sources.addAll(List.of(info.splitSourceDirs));
        var symbols=OHealthSymbolResolver.resolve(new ApkSymbolCache(app,"ohealth_ui"),sources.toArray(String[]::new));
        pointsField=chart.getDeclaredField(Objects.requireNonNull(symbols.get("EcgPoints")));pointsField.setAccessible(true);
        horizontalOffset=Class.forName("com.heytap.health.healthecg.ui.ECGDetailHorizontalActivity",false,loader).getDeclaredField(Objects.requireNonNull(symbols.get("EcgHorizontalOffset")));horizontalOffset.setAccessible(true);
        Class<?> record=Class.forName("com.heytap.databaseengine.model.ECGRecord",false,loader);
        baseSetData=Class.forName("com.heytap.health.core.widget.charts.EcgLineChart",false,loader).getDeclaredMethod("setData",ArrayList.class);
        try{installPreview(symbols);}catch(Exception e){ProbeLog.info("HEALTH_SYNC_ECG_PREVIEW_UNAVAILABLE error="+e.getClass().getSimpleName());}
        handles.add(HealthSyncHooks.hook(module,chart.getDeclaredMethod("setRecordData",record),"healthsync.ecg.record").intercept(chain->{
            View view=(View)chain.getThisObject();Object row=chain.getArg(0);cancel(view);
            if(row==null||!enabled())return chain.proceed();
            String source=(String)HostDatabase.call(row,"getDeviceUniqueId");
            if(source==null||!source.matches("WatchLink:[0-9a-f]{64}"))return chain.proceed();
            String uid=(String)HostDatabase.call(row,"getSsoid");if(uid==null||!uid.equals(owner.account()))return chain.proceed();
            String payload=(String)HostDatabase.call(row,"getData");long timestamp=((Number)HostDatabase.call(row,"getStartTimestamp")).longValue();
            Binding binding=new Binding(uid,true);bindings.put(view,binding);
            HostDatabase.call(view,"clear");submit(view,binding,()->decode(view,binding,payload,timestamp));return null;
        }));
        // The stock override rewrites the first sample. Bypass it only on our bound charts,
        // including native gain changes which redraw the cached entries.
        handles.add(HealthSyncHooks.hook(module,chart.getDeclaredMethod("setData",ArrayList.class),"healthsync.ecg.points").intercept(chain->{
            View view=(View)chain.getThisObject();Binding binding=bindings.get(view);
            if(binding==null)return chain.proceed();
            if(!valid(view,binding)){HostDatabase.call(view,"clear");return null;}
            render(view,(ArrayList<?>)chain.getArg(0));return null;
        }));
        for(String name:List.of("ECGDetailActivity","ECGDetailHorizontalActivity")) {
            Class<?> activity=Class.forName("com.heytap.health.healthecg.ui."+name,false,loader);
            handles.add(HealthSyncHooks.hook(module,activity.getDeclaredMethod("onCreateOptionsMenu",android.view.Menu.class),"healthsync.ecg.menu."+name).intercept(chain->{
                Object result=chain.proceed();Activity target=(Activity)chain.getThisObject();
                if(owns(target))((android.view.Menu)chain.getArg(0)).removeItem(id("health_ecg_menu_share"));return result;
            }));
        }
        try{installEarly();presentation.install(symbols);}catch(Exception e){presentation.close();presentation=null;ProbeLog.info("HEALTH_SYNC_ECG_RESULTS_UNAVAILABLE error="+e.getClass().getSimpleName());}
        app.registerActivityLifecycleCallbacks(this);ProbeLog.info("HEALTH_SYNC_ECG_UI_READY");
    }
    private void installPreview(Map<String,String> symbols)throws Exception {
        Class<?> chart=Class.forName("com.heytap.health.core.widget.charts.EcgLineChart",false,loader);
        previewBorder=chart.getDeclaredField(Objects.requireNonNull(symbols.get("EcgPreviewBorder")));
        if (previewBorder.getType()!=boolean.class || java.lang.reflect.Modifier.isStatic(previewBorder.getModifiers()))
            throw new NoSuchFieldException("ECG_PREVIEW_OFFSETS");
        try {
            previewOffsetSetter=chart.getDeclaredMethod("IsNeedOffsets",boolean.class);
        } catch (NoSuchMethodException inlined) {
            previewBorder.setAccessible(true);
        }

        Class<?> type=Class.forName(Objects.requireNonNull(symbols.get("EcgPreview")),false,loader);
        Method bind=type.getDeclaredMethod("onBindViewHolder",Class.forName("com.heytap.sporthealth.blib.adapter.holder.JViewHolder",false,loader),int.class,List.class,Class.forName("com.heytap.sporthealth.blib.adapter.face.OnViewClickListener",false,loader));
        var timestamps=new ArrayList<java.lang.reflect.Field>();var identifiers=new ArrayList<java.lang.reflect.Field>();
        for(Class<?> c=type;c!=null;c=c.getSuperclass())for(var field:c.getDeclaredFields())if(!java.lang.reflect.Modifier.isStatic(field.getModifiers())){if(field.getType()==long.class){field.setAccessible(true);timestamps.add(field);}else if(field.getType()==String.class){field.setAccessible(true);identifiers.add(field);}}
        if(timestamps.size()!=1)throw new IllegalStateException("ECG_PREVIEW_TIME_CONTRACT");
        handles.add(HealthSyncHooks.hook(module,bind,"healthsync.ecg.preview").intercept(new XposedInterface.Hooker(){
            // Registered on the installer worker; dispatched by the native RecyclerView on main.
            @androidx.annotation.UiThread
            @Override public Object intercept(XposedInterface.Chain chain)throws Throwable {
            if (!enabled() && bindings.isEmpty()) return chain.proceed();
            View view=(View)HostDatabase.call(chain.getArg(0),"getView",new Class<?>[]{int.class},id("view_health_ecg_home_item_chart"));
            if (!chart.isInstance(view)) return chain.proceed();
            if (!enabled()) {
                Binding prior = bindings.get(view);
                cancel(view);
                if (prior != null && prior.owned) HostDatabase.call(view,"clear");
                return chain.proceed();
            }
            cancel(view);call(view,"setNoDataText",String.class,"");HostDatabase.call(view,"clear"); // Clear recycled waveforms before the stock early return.
            Object result=chain.proceed();
            if(!enabled())return result;String uid=owner.account();if(uid==null||uid.isBlank())return result;
            long timestamp=timestamps.get(0).getLong(chain.getThisObject());Set<String> ids=new HashSet<>();
            for(var field:identifiers){Object value=field.get(chain.getThisObject());if(value instanceof String valueId&&!valueId.isBlank())ids.add(valueId);}
            Object nativeData=HostDatabase.call(view,"getData");HostDatabase.call(view,"clear");
            Binding binding=new Binding(uid,false);bindings.put(view,binding);
            Runnable request=()->requestPreview(view,binding,ids,timestamp,nativeData);
            binding.listener=new View.OnAttachStateChangeListener(){
                public void onViewAttachedToWindow(View v){if(valid(v,binding)){binding.cancelled=false;request.run();}}
                public void onViewDetachedFromWindow(View v){binding.generation++;binding.cancelled=true;if(binding.task!=null){binding.task.cancel(false);worker.remove(binding.task);}}
            };view.addOnAttachStateChangeListener(binding.listener);
            binding.layout=(v,l,t,r,b,ol,ot,or,ob)->{int h=b-t;boolean widthChanged=io.github.watchlink.healthsync.EcgPreview.end((r-l)/v.getResources().getDisplayMetrics().density)!=io.github.watchlink.healthsync.EcgPreview.end((or-ol)/v.getResources().getDisplayMetrics().density);boolean heightChanged=h>0&&h!=binding.heightPx;if(widthChanged||heightChanged)request.run();};
            view.addOnLayoutChangeListener(binding.layout);request.run();return result;
        }}));
    }
    private float width(View view){return view.getWidth()>0?view.getWidth()/view.getResources().getDisplayMetrics().density:view.getResources().getConfiguration().screenWidthDp;}
    private void cancel(View view){Binding b=bindings.remove(view);if(b==null)return;b.cancelled=true;if(b.task!=null){b.task.cancel(false);worker.remove(b.task);}if(b.listener!=null)view.removeOnAttachStateChangeListener(b.listener);if(b.layout!=null)view.removeOnLayoutChangeListener(b.layout);}
    private void submit(View view,Binding binding,Runnable task){
        if(!valid(view,binding)||binding.cancelled)return;
        if(binding.task!=null&&!binding.task.isDone())return;
        binding.task=new FutureTask<>(()->{if(!binding.cancelled&&!closed)task.run();return null;});
        try{worker.execute(binding.task);}catch(RejectedExecutionException full){binding.task=null;if(!closed)main.postDelayed(()->submit(view,binding,task),100);}
    }
    private void requestPreview(View view,Binding binding,Set<String> ids,long timestamp,Object nativeData){
        if(!valid(view,binding)||binding.cancelled)return;
        float width=width(view),span=io.github.watchlink.healthsync.EcgPreview.end(width);final int generation=binding.generation;
        for(String id:ids){var cached=previews.get(new PreviewKey(binding.account,id,timestamp,span));if(cached!=null){binding.owned=true;paintPreview(view,binding,cached);return;}}
        submit(view,binding,()->{try{
            if(binding.cancelled||closed||generation!=binding.generation)return;
            EcgRecord decoded=readRecord(timestamp,binding.account,ids);
            if(decoded!=null){
                var excerpt=io.github.watchlink.healthsync.EcgPreview.prepare(decoded.samples(),EcgRecord.RATE,width);
                var constructor=Class.forName("com.github.mikephil.charting.data.Entry",false,loader).getConstructor(float.class,float.class);
                ArrayList<Object> entries=new ArrayList<>();for(var p:excerpt.points())entries.add(constructor.newInstance(p.seconds(),p.millivolts()));
                PreviewData preview=new PreviewData(excerpt,entries);
                if(closed)return;
                for(String recordId:ids)if(records.get(new RecordKey(binding.account,recordId,timestamp))!=null)previews.put(new PreviewKey(binding.account,recordId,timestamp,span),preview);
                main.post(()->{if(!valid(view,binding)||binding.cancelled||generation!=binding.generation)return;binding.owned=true;
                    if(span!=io.github.watchlink.healthsync.EcgPreview.end(width(view))){main.postDelayed(()->requestPreview(view,binding,ids,timestamp,nativeData),50);return;}paintPreview(view,binding,preview);});return;
            }
            main.post(()->{if(valid(view,binding)&&!binding.cancelled&&generation==binding.generation){cancel(view);try{if(nativeData!=null)HostDatabase.call(view,"setData",new Class<?>[]{Class.forName("com.github.mikephil.charting.data.ChartData",false,loader)},nativeData);}catch(Exception e){failed(view,binding,e);}}});
        }catch(Exception e){main.post(()->{if(generation==binding.generation&&!binding.cancelled)failed(view,binding,e);});}});
    }
    private void paintPreview(View view,Binding binding,PreviewData preview){
        var window=preview.window();
        if(!valid(view,binding)||binding.cancelled)return;
        try{
            if (previewOffsetSetter!=null) previewOffsetSetter.invoke(view,false);
            else previewBorder.setBoolean(view,false);
            call(view,"setStyle",boolean.class,false);
            call(view,"setIsFullBackgroundEnabled",boolean.class,true);
            call(view,"setDragEnabled",boolean.class,false);call(HostDatabase.call(view,"getXAxis"),"setDrawLabels",boolean.class,false);
            boolean dark=(view.getResources().getConfiguration().uiMode&android.content.res.Configuration.UI_MODE_NIGHT_MASK)==android.content.res.Configuration.UI_MODE_NIGHT_YES;
            call(view,"setGridLineColor",int.class,color(view,dark?"lib_core_charts_ecg_grid_line_night":"lib_chart_ecg_grid_line"));
            int axis=color(view,dark?"lib_core_charts_ecg_axis_middle_line_night":"lib_chart_ecg_axis_middle_line");
            call(view,"setAxisLineColor",int.class,axis);call(view,"setMiddleLineColor",int.class,axis);
            call(HostDatabase.call(view,"getXAxis"),"setTextColor",int.class,color(view,dark?"lib_core_charts_ecg_axis_text_night":"lib_core_charts_ecg_axis_text"));
            var dm=view.getResources().getDisplayMetrics();
            float pxPerMm=(Float.isFinite(dm.ydpi)&&dm.ydpi>50f)?(dm.ydpi/25.4f):(dm.density*5.04f);
            float contentHeight=0f;
            try{Object vp=HostDatabase.call(view,"getViewPortHandler");if(vp!=null)contentHeight=((Number)HostDatabase.call(vp,"contentHeight")).floatValue();}catch(Exception ignored){}
            if(contentHeight<=1f)contentHeight=view.getHeight();
            if(view.getHeight()>0)binding.heightPx=view.getHeight();
            float heightMm=contentHeight>1f?(contentHeight/pxPerMm):io.github.watchlink.healthsync.EcgPreview.DEFAULT_HEIGHT_MM;
            var frame=io.github.watchlink.healthsync.EcgPreview.frame(window,heightMm);
            call(view,"setEcgGain",float.class,frame.gain());
            call(view,"setXAxisMinimum",float.class,window.from());call(view,"setXAxisMaximum",float.class,window.until());
            call(view,"setYAxisMinimum",float.class,frame.low());call(view,"setYAxisMaximum",float.class,frame.high());
            render(view,preview.entries());if(!preview.entries().isEmpty())HostDatabase.call(view,"fitScreen");
            call(view,"setOnTouchListener",Class.forName("com.github.mikephil.charting.listener.ChartTouchListener",false,loader),(Object)null);
        }catch(Throwable e){failed(view,binding,e);}
    }
    private int color(View v,String name){int id=v.getResources().getIdentifier(name,"color",app.getPackageName());if(id==0)throw new IllegalStateException("ECG_THEME_CONTRACT");return v.getContext().getColor(id);}
    private boolean valid(View view,Binding b) {
        try {Activity a=activity(view);return enabled()&&bindings.get(view)==b&&Objects.equals(b.account(),owner.account())&&(a==null||!a.isFinishing()&&!a.isDestroyed());}
        catch(Exception e){return false;}
    }
    private void decode(View view,Binding binding,String payload,long timestamp) {
        try {
            // Accept both the native detail result and a stored gzip envelope.
            EcgRecord row=EcgPayload.decode(SequenceCodec.ohealth(payload));if(row.start()!=timestamp)throw new IllegalArgumentException("ECG_TIME");
            var entry=Class.forName("com.github.mikephil.charting.data.Entry",false,loader).getConstructor(float.class,float.class);
            ArrayList<Object> points=new ArrayList<>(row.samples().size());
            // Huawei's own detail/report masks the first 180 settling samples (0.36 s).
            // Preserve all 15,000 samples in storage and leave the same initial chart gap.
            for(int i=180;i<row.samples().size();i++)points.add(entry.newInstance(row.seconds(i),row.millivolts(i)));
            main.post(()->{
                if(!valid(view,binding))return;
                try {
                    boolean detail=pointsField.getDeclaringClass().isInstance(view);if(detail)pointsField.set(view,points);
                    call(view,"setXAxisMinimum",float.class,0f);call(view,"setXAxisMaximum",float.class,30f);
                    render(view,points);if(detail)HostDatabase.call(HostDatabase.call(view,"getLiveData"),"postValue",new Class<?>[]{Object.class},Boolean.TRUE);
                    Activity a=activity(view);if(detail&&a!=null){decorate(a,row);a.invalidateOptionsMenu();}
                    ProbeLog.info("HEALTH_SYNC_ECG_PAGE_VISIBLE samples="+points.size()+" rate="+EcgRecord.RATE);
                }catch(Throwable e){failed(view,binding,e);}
            });
        }catch(Exception e){main.post(()->failed(view,binding,e));}
    }
    private void render(View view,ArrayList<?> points)throws Throwable {
        if(points.isEmpty()){HostDatabase.call(view,"clear");return;}
        module.getInvoker(baseSetData).invokeSpecial(view,new Object[]{points});
        Object data=HostDatabase.call(view,"getData"),set=HostDatabase.call(data,"getDataSetByIndex",new Class<?>[]{int.class},0);
        Class<?> mode=Class.forName("com.github.mikephil.charting.data.LineDataSet$Mode",false,loader);
        HostDatabase.call(set,"setMode",new Class<?>[]{mode},mode.getField("LINEAR").get(null));
        if(pointsField.getDeclaringClass().isInstance(view))call(set,"setDrawFilled",boolean.class,false);HostDatabase.call(view,"notifyDataSetChanged");view.invalidate();
    }
    private void failed(View view,Binding binding,Throwable error) {
        if(!valid(view,binding))return;
        try{HostDatabase.call(view,"clear");if(pointsField!=null&&pointsField.getDeclaringClass().isInstance(view))HostDatabase.call(HostDatabase.call(view,"getLiveData"),"postValue",new Class<?>[]{Object.class},Boolean.FALSE);}catch(Exception ignored){}
        Throwable cause=error;while(cause.getCause()!=null)cause=cause.getCause();ProbeLog.info("HEALTH_SYNC_ECG_VIEW_FAILED error="+cause.getClass().getSimpleName());
    }
    private void decorate(Activity a,EcgRecord record) {
        if(a.getClass().getName().endsWith("ECGDetailHorizontalActivity"))try{horizontalOffset.setFloat(a,0f);}catch(ReflectiveOperationException ignored){}
        if(presentation!=null)presentation.decorate(a,record);
    }
    private EcgRecord readRecord(long timestamp,String account,Set<String> ids)throws Exception {
        if(closed||!enabled()||!account.equals(owner.account()))return null;
        long now=android.os.SystemClock.elapsedRealtime();
        for(String id:ids){CachedRecord cached=records.get(new RecordKey(account,id,timestamp));if(cached!=null&&now-cached.at()<30_000)return cached.record();}
        List<?> rows=owner.read(1012,timestamp,timestamp,account);
        // Early homepage capture has the native timestamp but no model yet: require one exact row.
        if(ids.isEmpty()&&rows.size()!=1)return null;
        for(Object row:rows){
            String source=(String)HostDatabase.call(row,"getDeviceUniqueId"),recordId=(String)HostDatabase.call(row,"getClientDataId");
            if(source==null||!source.matches("WatchLink:[0-9a-f]{64}")||!account.equals(HostDatabase.call(row,"getSsoid"))||recordId==null||(!ids.isEmpty()&&!ids.contains(recordId)))continue;
            CachedRecord cached=records.get(new RecordKey(account,recordId,timestamp));if(cached!=null&&now-cached.at()<30_000)return cached.record();
            for(Object full:owner.readEcg(timestamp,account,recordId))if(account.equals(HostDatabase.call(full,"getSsoid"))&&source.equals(HostDatabase.call(full,"getDeviceUniqueId"))&&recordId.equals(HostDatabase.call(full,"getClientDataId"))&&timestamp==((Number)HostDatabase.call(full,"getStartTimestamp")).longValue()){
                EcgRecord decoded=EcgPayload.decode(SequenceCodec.ohealth((String)HostDatabase.call(full,"getData")));
                if(decoded.start()!=timestamp)throw new IllegalArgumentException("ECG_TIME");
                if(!closed)records.put(new RecordKey(account,recordId,timestamp),new CachedRecord(decoded,now));return decoded;
            }
        }
        return null;
    }
    private int id(String name){return app.getResources().getIdentifier(name,"id",app.getPackageName());}
    private void call(Object target,String name,Class<?> parameter,Object value)throws Exception {HostDatabase.call(target,name,new Class<?>[]{parameter},value);}
    private Activity activity(View view){Context c=view.getContext();for(int i=0;i<8&&c instanceof ContextWrapper;i++){if(c instanceof Activity a)return a;c=((ContextWrapper)c).getBaseContext();}return null;}
    private boolean owns(Activity a){for(var entry:bindings.entrySet())if(entry.getValue().owned&&activity(entry.getKey())==a)return true;return false;}
    @Override public void onActivityResumed(Activity a){if(presentation!=null)presentation.restoreIfDisabled();for(var entry:List.copyOf(bindings.entrySet()))if(entry.getValue().owned&&activity(entry.getKey())==a&&!valid(entry.getKey(),entry.getValue()))try{HostDatabase.call(entry.getKey(),"clear");}catch(Exception ignored){}}
    @Override public void onActivityDestroyed(Activity a){for(View v:new ArrayList<>(bindings.keySet()))if(activity(v)==a)cancel(v);}
    @Override public void onActivityCreated(Activity a,Bundle b){}
    @Override public void onActivityStarted(Activity a){}
    @Override public void onActivityPaused(Activity a){}
    @Override public void onActivityStopped(Activity a){}
    @Override public void onActivitySaveInstanceState(Activity a,Bundle b){}
    @androidx.annotation.AnyThread
    @Override public void close(){closed=true;if(presentation!=null)presentation.close();records.evictAll();previews.evictAll();worker.shutdownNow();main.removeCallbacksAndMessages(null);handles.forEach(XposedInterface.HookHandle::unhook);app.unregisterActivityLifecycleCallbacks(this);main.post(()->{for(var entry:bindings.entrySet())if(entry.getValue().owned)try{View v=entry.getKey();HostDatabase.call(v,"clear");if(pointsField.getDeclaringClass().isInstance(v))pointsField.set(v,new ArrayList<>());Activity a=activity(v);if(a!=null&&a.getClass().getName().startsWith("com.heytap.health.healthecg.ui.ECGDetail"))a.finish();}catch(Exception ignored){}for(View v:new ArrayList<>(bindings.keySet()))cancel(v);});}
}
