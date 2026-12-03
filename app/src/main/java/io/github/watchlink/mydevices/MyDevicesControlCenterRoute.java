package io.github.watchlink.mydevices;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** MyDevices 17.25.15 ClickEvent ABI. Copy only our activity destination; keep OEM extras/statistics. */
public final class MyDevicesControlCenterRoute {
    public static final String HOST_PACKAGE = "com.heytap.mydevices";
    public static final String PANEL_ACTION = "com.oplus.mydevices.ACTION_DEVICE_DETAILED_PANEL";
    private final Method type, pkg, flags, dataUri, uri, method, params, copy;

    public MyDevicesControlCenterRoute(Class<?> event) throws NoSuchMethodException {
        type = event.getMethod("getType");
        pkg = event.getMethod("getPackageName");
        flags = event.getMethod("getFlags");
        dataUri = event.getMethod("getDataUri");
        uri = event.getMethod("getUri");
        method = event.getMethod("getMethod");
        params = event.getMethod("getParams");
        copy = event.getMethod("copy", String.class, String.class, String.class, int.class,
                String.class, String.class, String.class, List.class);
    }

    public List<?> redirect(String deviceId, String devicePackage, String modulePackage, List<?> events)
            throws ReflectiveOperationException {
        if (!modulePackage.equals(devicePackage)
                || MyDevicesPanelIdentity.resolve(deviceId, null, null) == null) return events;
        List<Object> result = new ArrayList<>(events.size());
        boolean changed = false;
        for (Object event : events) {
            if (event != null && "activity".equals(type.invoke(event))
                    && modulePackage.equals(pkg.invoke(event))) {
                result.add(copy.invoke(event, "activity", HOST_PACKAGE, PANEL_ACTION,
                        flags.invoke(event), dataUri.invoke(event), uri.invoke(event),
                        method.invoke(event), params.invoke(event)));
                changed = true;
            } else result.add(event);
        }
        return changed ? result : events;
    }
}
