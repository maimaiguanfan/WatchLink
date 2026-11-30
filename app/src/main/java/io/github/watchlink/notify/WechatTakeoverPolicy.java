package io.github.watchlink.notify;

/** Native message classification; device switch-sync capabilities do not grant notification permission. */
public final class WechatTakeoverPolicy {
    private WechatTakeoverPolicy() {}

    /** Normal messages retain the host's native action/identity pipeline. */
    public static boolean shouldReplace(boolean healthQuiet, boolean modeQuiet, int reminderStatus,
                                        boolean stagedQuiet, boolean burstQuiet) {
        return healthQuiet || modeQuiet || reminderStatus == 0 || stagedQuiet || burstQuiet;
    }

    public static boolean isOrdinaryNativeMessage(String pkg, String category,
                                                  boolean wechatCall, boolean otherCall,
                                                  String switchChange, String livePush) {
        // Health 17.0.10.330 IntegratedServicesReceiver.a(Bundle,boolean,boolean) distinguishes
        // WeChat's ordinary messages from calls with these explicit flags, even with no category.
        return "com.tencent.mm".equals(pkg) && !wechatCall && !otherCall
                && !"call".equals(category) && !"imcall".equals(category) && !"alarm".equals(category)
                && (switchChange == null || switchChange.isEmpty())
                && (livePush == null || livePush.isEmpty());
    }
}
