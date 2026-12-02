package io.github.watchlink.xposed;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.ProgressBar;
import androidx.annotation.RequiresApi;
import io.github.watchlink.mydevices.MyDevicesCardCodec;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/** MyDevices 17.25.15 :cards, using the host's PackageReady classloader. */
@RequiresApi(34)
final class MyDevicesPanelBattery implements AutoCloseable {
    private final ProgressBar original;
    private final ViewGroup container;
    private final ImageView battery;
    private final Constructor<?> infoConstructor;
    private final Method setBatteryInfo;
    private final Object single;
    private final int originalVisibility;

    MyDevicesPanelBattery(ProgressBar original, ClassLoader loader) throws ReflectiveOperationException {
        this.original = original;
        container = (ViewGroup) original.getParent();
        originalVisibility = original.getVisibility();
        Class<?> type = Class.forName("com.oplus.mydevices.domain.entities.device.BatteryType", false, loader);
        Class<?> info = Class.forName("com.oplus.mydevices.domain.entities.device.BatteryInfo", false, loader);
        Class<?> view = Class.forName("com.oplus.mydevices.quickapp.homecard.view.BatteryLottieView", false, loader);
        single = type.getField("SINGLE").get(null);
        infoConstructor = info.getConstructor(type, int.class, boolean.class);
        setBatteryInfo = view.getMethod("setBatteryInfo", info);
        battery = (ImageView) view.getConstructor(Context.class, AttributeSet.class)
                .newInstance(original.getContext(), null);
        battery.setScaleType(ImageView.ScaleType.FIT_CENTER);
        battery.setForceDarkAllowed(false);
        battery.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        battery.setVisibility(View.GONE);
        // Keep the ProgressBar and its ID: BlueToothCardView.h()/m() still look it up
        // and update it. Only substitute its visible slot, with the same native size
        // and margins. The parent continues to own connection/unknown visibility.
        container.addView(battery, container.indexOfChild(original) + 1, original.getLayoutParams());
    }

    void render(MyDevicesCardCodec.CardSnapshot snapshot, boolean fresh) throws ReflectiveOperationException {
        boolean available = fresh && snapshot.connected()
                && snapshot.batteryPercent() >= 0 && snapshot.batteryPercent() <= 100;
        Object info = available ? infoConstructor.newInstance(single, snapshot.batteryPercent(), snapshot.charging()) : null;
        // Native setBatteryInfo compares BOTH percentage and charge, so plug/unplug
        // repaints even when the percentage is unchanged. Null clears cached state.
        setBatteryInfo.invoke(battery, new Object[]{info});
        original.setVisibility(available ? View.GONE : originalVisibility);
    }

    @Override public void close() {
        container.removeView(battery);
        original.setVisibility(originalVisibility);
    }
}
