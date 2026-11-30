package io.github.watchlink.notify;

import org.junit.Test;
import static org.junit.Assert.*;

public class WechatTakeoverPolicyTest {
    @Test public void normalNotificationsReturnToNativeAfterQuietEnds() {
        assertFalse(WechatTakeoverPolicy.shouldReplace(false, false, 15, false, false));
        assertTrue(WechatTakeoverPolicy.shouldReplace(true, false, 15, false, false));
        assertFalse(WechatTakeoverPolicy.shouldReplace(false, false, 15, false, false));
    }
    @Test public void lateStageAndBurstSilenceStillRequireGenericProxy() {
        assertTrue(WechatTakeoverPolicy.shouldReplace(false, false, 15, true, false));
        assertTrue(WechatTakeoverPolicy.shouldReplace(false, false, 15, false, true));
        assertTrue(WechatTakeoverPolicy.shouldReplace(false, true, 15, false, false));
        assertTrue(WechatTakeoverPolicy.shouldReplace(false, false, 0, false, false));
    }
    @Test public void nativeMessagesAreCapturedBeforeHealthAssignsMsgCategory() {
        assertTrue(WechatTakeoverPolicy.isOrdinaryNativeMessage("com.tencent.mm", null,
                false, false, null, null));
        assertTrue(WechatTakeoverPolicy.isOrdinaryNativeMessage("com.tencent.mm", "msg",
                false, false, "", ""));
        // Ongoing/status notifications were skipped by the daemon SBN filter in 0.71.0.
        assertTrue(WechatTakeoverPolicy.isOrdinaryNativeMessage("com.tencent.mm", "status",
                false, false, null, null));
    }
    @Test public void callsRemainNativeEvenWithoutCategory() {
        assertFalse(WechatTakeoverPolicy.isOrdinaryNativeMessage("com.tencent.mm", null,
                true, false, null, null));
        assertFalse(WechatTakeoverPolicy.isOrdinaryNativeMessage("com.tencent.mm", null,
                false, true, null, null));
        for (String category : new String[]{"call", "imcall", "alarm"}) {
            assertFalse(WechatTakeoverPolicy.isOrdinaryNativeMessage("com.tencent.mm", category,
                    false, false, null, null));
        }
    }
    @Test public void proxyAndConfigurationNeverEnterTakeoverAgain() {
        assertFalse(WechatTakeoverPolicy.isOrdinaryNativeMessage("io.github.maimaiguanfan.watchlink", "msg",
                false, false, null, null));
        assertFalse(WechatTakeoverPolicy.isOrdinaryNativeMessage("other.app", "msg",
                false, false, null, null));
        assertFalse(WechatTakeoverPolicy.isOrdinaryNativeMessage("com.tencent.mm", "msg",
                false, false, "subNotificationSwitchChangeType", null));
        assertFalse(WechatTakeoverPolicy.isOrdinaryNativeMessage("com.tencent.mm", "msg",
                false, false, null, "LIVE_NOTIFICATION_PUSH"));
    }
}
