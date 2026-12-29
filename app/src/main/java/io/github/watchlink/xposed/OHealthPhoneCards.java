package io.github.watchlink.xposed;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.TextView;
import androidx.annotation.RequiresApi;
import io.github.libxposed.api.XposedInterface;
import io.github.watchlink.alarm.probe.ProbeLog;
import io.github.watchlink.healthsync.HealthSyncConfig;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.*;

/** Main-process phone measurement/promotional cards, independent of the phone sensor ABI. */
@RequiresApi(34)
final class OHealthPhoneCards implements AutoCloseable, Application.ActivityLifecycleCallbacks {
    private final XposedInterface module;
    private final ClassLoader loader;
    private final Application app;
    private final SharedPreferences settings;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<XposedInterface.HookHandle> hooks = new ArrayList<>();
    // Main thread only. Neither values nor listeners strongly retain their target views/activities.
    private final Map<View,Hidden> hidden = new WeakHashMap<>();
    private final Set<Activity> activities = Collections.newSetFromMap(new WeakHashMap<>());
    private final Map<String,Integer> ids = new HashMap<>();
    private final SharedPreferences.OnSharedPreferenceChangeListener preferences = (p,k) -> {
        if (k == null || HealthSyncConfig.ENABLED.equals(k)) main.post(this::configure);
    };
    private volatile boolean closed;
    private boolean earlyInstalled;
    private int sportStepTitle;

    OHealthPhoneCards(XposedInterface module,ClassLoader loader,Context app,SharedPreferences settings) {
        this.module=module; this.loader=loader; this.app=(Application)app; this.settings=settings;
    }
    private boolean enabled() {
        try { return !closed && HealthSyncConfig.option(settings,HealthSyncConfig.ENABLED,false); }
        catch (RuntimeException e) { return false; }
    }
    synchronized void installEarly() {
        if (closed || earlyInstalled) return;
        for (String name : List.of("heart_measure_card","cardHeartMeasureRecord","rootView","nb_measure","nb_measure2",
                "cl_common","cl_first","step_perm_tips_title","step_perm_tips_content","step_perm_tips_enable",
                "health_daily_permission_tips","step_permission_top_tips","tv_title","tv_content","to_set_permission"))
            ids.put(name,app.getResources().getIdentifier(name,"id",app.getPackageName()));
        sportStepTitle=app.getResources().getIdentifier("sports_record_detail_permission_card_title_step_counter","string",app.getPackageName());
        earlyInstalled=true;
        app.registerActivityLifecycleCallbacks(this);
        if (settings!=null) settings.registerOnSharedPreferenceChangeListener(preferences);
    }
    synchronized void install(Map<String,String> symbols) {
        if (closed) return;
        // Install each family independently: one changed host card must not leave all others visible.
        for (String key : List.of("PhoneStepCardBind","PhoneHeartInit","PhoneSleepCardBind","PhoneDailyPermissionBind","PhoneSportPermissionBind","PhoneSportPermissionRender")) {
            try {
                if (key.equals("PhoneStepCardBind")) {
                    Class<?> holder=Class.forName("com.heytap.health.base.view.adapter.MultiLayoutAdapter$GeneralViewHolder",false,loader);
                    Field item=holder.getField("itemView");
                    hooks.add(HealthSyncHooks.hook(module,method(symbols,key,holder,int.class,Context.class),"healthsync.phone.card."+key).intercept(chain->{
                        View root=(View)item.get(chain.getArg(0)); restore(root);
                        Object result=chain.proceed(); track(root,false); return result;
                    }));
                } else if (key.equals("PhoneHeartInit")) {
                    hooks.add(HealthSyncHooks.hook(module,method(symbols,key,View.class),"healthsync.phone.card."+key).intercept(chain->{
                        View root=(View)chain.getArg(0);
                        restore(find(root,"heart_measure_card")); restore(find(root,"cardHeartMeasureRecord"));
                        Object result=chain.proceed();
                        track(find(root,"heart_measure_card"),false); track(find(root,"cardHeartMeasureRecord"),false); return result;
                    }));
                } else if (key.equals("PhoneSportPermissionRender")) {
                    Method render=method(symbols,key,boolean.class);
                    List<Field> roots=Arrays.stream(render.getDeclaringClass().getDeclaredFields())
                            .filter(f->f.getType()==View.class&&!Modifier.isStatic(f.getModifiers())).toList();
                    if(roots.size()!=1)throw new NoSuchFieldException("Sport permission root");
                    Field rootField=roots.get(0);rootField.setAccessible(true);
                    hooks.add(HealthSyncHooks.hook(module,render,"healthsync.phone.card."+key).intercept(chain->{
                        restore((View)rootField.get(chain.getThisObject()));
                        Object result=chain.proceed();track((View)rootField.get(chain.getThisObject()),true);return result;
                    }));
                } else {
                    boolean sport=key.equals("PhoneSportPermissionBind");
                    hooks.add(HealthSyncHooks.hook(module,method(symbols,key,Context.class,View.class),"healthsync.phone.card."+key).intercept(chain->{
                        View root=(View)chain.getArg(1); restore(root);
                        Object result=chain.proceed(); track(root,sport); return result;
                    }));
                }
            } catch (Exception e) { ProbeLog.info("HEALTH_SYNC_PHONE_CARD_UNAVAILABLE kind="+key+" error="+e.getClass().getSimpleName()); }
        }
        main.post(this::configure);
        ProbeLog.info("HEALTH_SYNC_PHONE_CARDS_READY hooks="+hooks.size());
    }
    private Method method(Map<String,String> symbols,String key,Class<?>...args) throws Exception {
        String value=symbols.get(key); if(value==null)throw new NoSuchMethodException(key);
        String[] parts=value.split("#"); Class<?> cls=Class.forName(parts[0],false,loader);
        if(cls.getClassLoader()!=loader)throw new IllegalStateException("Phone card defining loader");
        Method m=cls.getDeclaredMethod(parts[1],args);
        if(m.getReturnType()!=void.class)throw new NoSuchMethodException(key);
        m.setAccessible(true); return m;
    }
    private View find(View root,String name) { int id=ids.getOrDefault(name,0);return root==null||id==0?null:root.findViewById(id); }
    private boolean hasId(View view,String name) { int id=ids.getOrDefault(name,0);return id!=0&&view.getId()==id; }
    private View container(View leaf,String...children) {
        View v=leaf;
        for(int depth=0;v!=null&&depth<6;depth++,v=v.getParent() instanceof View p?p:null) {
            boolean matches=true; for(String name:children)if(find(v,name)==null){matches=false;break;}
            if(matches)return v;
            // These cards have a small, self-contained layout; never collapse a whole page.
            if(v!=leaf && !(v.getParent() instanceof View))break;
        }
        return null;
    }
    private boolean stepPermission(View root) {
        View title=find(root,"tv_title");
        return sportStepTitle!=0 && title instanceof TextView text
                && android.text.TextUtils.equals(text.getText(),app.getText(sportStepTitle));
    }
    /** Covers views already inflated before symbol resolution, using verified layout ID clusters. */
    private void scan(View root) {
        if(root==null||!enabled())return;
        ArrayDeque<View> queue=new ArrayDeque<>();queue.add(root);
        for(int count=0;!queue.isEmpty()&&count<4096;count++) {
            View v=queue.removeFirst();
            if(hasId(v,"heart_measure_card")||hasId(v,"cardHeartMeasureRecord"))track(v,false);
            else if(hasId(v,"rootView")&&find(v,"nb_measure")!=null&&find(v,"nb_measure2")!=null
                    &&find(v,"cl_common")!=null&&find(v,"cl_first")!=null)track(v,false);
            else if ((hasId(v,"step_permission_top_tips") || hasId(v,"health_daily_permission_tips"))
                    && v.getClass().getName().equals("com.coui.appcompat.tips.def.COUIDefaultTopTips")) {
                // 6.13's daily layout wraps the same single tip in a LinearLayout.
                if (hasId(v,"health_daily_permission_tips") && v.getParent() instanceof android.widget.LinearLayout row
                        && row.getChildCount()==1) track(row,false);
                else track(v,false);
            }
            else if(hasId(v,"step_perm_tips_title"))track(container(v,"step_perm_tips_title","step_perm_tips_content","step_perm_tips_enable"),false);
            else if(hasId(v,"to_set_permission"))track(container(v,"tv_title","tv_content","to_set_permission"),true);
            if(v instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++)queue.addLast(group.getChildAt(i));
        }
    }
    private void configure() {
        if(closed)return;
        if (!enabled()) { releaseViews(); return; }
        for(Activity activity:new ArrayList<>(activities))if(activity.getWindow()!=null)scan(activity.getWindow().getDecorView());
        for(var entry:new ArrayList<>(hidden.entrySet()))entry.getValue().apply(entry.getKey(),enabled());
    }
    private void restore(View view) { if(view!=null&&Looper.myLooper()==Looper.getMainLooper()){Hidden state=hidden.get(view);if(state!=null)state.apply(view,false);} }
    private void track(View view,boolean sport) {
        if(view==null||!enabled())return;
        if(Looper.myLooper()!=Looper.getMainLooper()){WeakReference<View> ref=new WeakReference<>(view);main.post(()->track(ref.get(),sport));return;}
        Hidden state=hidden.get(view);
        if(state==null){state=new Hidden(view,sport);hidden.put(view,state);view.addOnAttachStateChangeListener(state);state.observe(view);}
        state.apply(view,enabled());
    }
    private final class Hidden implements ViewTreeObserver.OnGlobalLayoutListener,View.OnAttachStateChangeListener {
        final WeakReference<View> view;
        final boolean sport;
        WeakReference<ViewTreeObserver> observer=new WeakReference<>(null);
        int visibility,height,top,bottom;
        boolean applied,hasLayout;
        Hidden(View v,boolean sport){view=new WeakReference<>(v);this.sport=sport;}
        void observe(View v){unobserve();ViewTreeObserver tree=v.getViewTreeObserver();tree.addOnGlobalLayoutListener(this);observer=new WeakReference<>(tree);}
        void unobserve(){ViewTreeObserver tree=observer.get();if(tree!=null&&tree.isAlive())tree.removeOnGlobalLayoutListener(this);observer.clear();}
        @Override public void onViewAttachedToWindow(View v){if(!closed){observe(v);apply(v,enabled());}}
        @Override public void onViewDetachedFromWindow(View v){unobserve();}
        @Override public void onGlobalLayout(){View v=view.get();if(v!=null)apply(v,enabled());}
        void apply(View v,boolean hide) {
            if(v==null)return;
            hide=hide&&(!sport||stepPermission(v));
            ViewGroup.LayoutParams lp=v.getLayoutParams();
            if(hide) {
                if(!applied){visibility=v.getVisibility();hasLayout=false;}
                else if(v.getVisibility()!=View.GONE)visibility=v.getVisibility();
                // LayoutParams can arrive after the bind, or be reset by a native async refresh.
                if(lp!=null) {
                    if(!hasLayout||lp.height!=0)height=lp.height;
                    if(lp instanceof ViewGroup.MarginLayoutParams m){if(!hasLayout||m.topMargin!=0)top=m.topMargin;if(!hasLayout||m.bottomMargin!=0)bottom=m.bottomMargin;}
                    hasLayout=true;
                }
                applied=true;
                if(v.getVisibility()!=View.GONE)v.setVisibility(View.GONE);
                if(lp!=null) {
                    boolean changed=lp.height!=0;lp.height=0;
                    if(lp instanceof ViewGroup.MarginLayoutParams m){changed|=m.topMargin!=0||m.bottomMargin!=0;m.topMargin=0;m.bottomMargin=0;}
                    if(changed)v.setLayoutParams(lp);
                }
            } else if(applied) {
                applied=false;
                // Preserve a newly supplied native visibility when the shared card changes kind.
                if(v.getVisibility()==View.GONE)v.setVisibility(visibility);
                if(hasLayout&&lp!=null){if(lp.height==0)lp.height=height;if(lp instanceof ViewGroup.MarginLayoutParams m){if(m.topMargin==0)m.topMargin=top;if(m.bottomMargin==0)m.bottomMargin=bottom;}v.setLayoutParams(lp);}
                hasLayout=false;
            }
        }
    }
    @Override public void onActivityResumed(Activity activity){if(!closed){activities.add(activity);scan(activity.getWindow().getDecorView());}}
    @Override public void onActivityDestroyed(Activity activity){activities.remove(activity);}
    @Override public void onActivityCreated(Activity activity,Bundle saved){}
    @Override public void onActivityStarted(Activity activity){}
    @Override public void onActivityPaused(Activity activity){}
    @Override public void onActivityStopped(Activity activity){}
    @Override public void onActivitySaveInstanceState(Activity activity,Bundle saved){}
    private void releaseViews() {
        for (var entry : new ArrayList<>(hidden.entrySet())) {
            View view = entry.getKey();
            Hidden state = entry.getValue();
            state.unobserve();
            if (view != null) {
                view.removeOnAttachStateChangeListener(state);
                state.apply(view, false);
            }
        }
        hidden.clear();
    }
    @Override public synchronized void close() {
        closed=true;
        if(earlyInstalled){
            app.unregisterActivityLifecycleCallbacks(this);
            if(settings!=null)try{settings.unregisterOnSharedPreferenceChangeListener(preferences);}catch(RuntimeException ignored){}
            earlyInstalled=false;
        }
        for(var hook:hooks)try{hook.unhook();}catch(RuntimeException ignored){}hooks.clear();main.removeCallbacksAndMessages(null);
        main.post(()->{ releaseViews(); activities.clear(); });
    }
}
