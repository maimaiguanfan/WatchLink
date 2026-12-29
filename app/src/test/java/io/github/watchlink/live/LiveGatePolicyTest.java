package io.github.watchlink.live;

import org.junit.Test;
import static org.junit.Assert.*;

public class LiveGatePolicyTest {
    private static LiveWindowPayload card(String pkg, String key, int op) {
        return new LiveWindowPayload(LiveWindowPayload.SOURCE_UMS, key, pkg, "订单", "配送中",
                "", "", LiveWindowPayload.EVENT_DELIVERY, 40, op);
    }

    @Test public void offBlocksCreateAndUpdate() {
        assertFalse(LiveGatePolicy.shouldSend(card("com.jingdong.app.mall", "ums:1:default", LiveWindowPayload.OP_CREATE), false, SourceGate.OFF));
        assertFalse(LiveGatePolicy.shouldSend(card("com.jingdong.app.mall", "ums:1:default", LiveWindowPayload.OP_UPDATE), false, SourceGate.OFF));
    }

    @Test public void onAndUnsetAllowCreateAndUpdate() {
        LiveWindowPayload update = card("com.jingdong.app.mall", "ums:1:default", LiveWindowPayload.OP_UPDATE);
        assertTrue(LiveGatePolicy.shouldSend(update, false, SourceGate.ON));
        assertTrue(LiveGatePolicy.shouldSend(update, false, SourceGate.UNSET));
    }

    @Test public void closeRemovalAndGameFlashbackPassEvenWhenOff() {
        LiveWindowPayload close = card("com.jingdong.app.mall", "ums:1:default", LiveWindowPayload.OP_CLOSE);
        assertTrue(LiveGatePolicy.shouldSend(close, false, SourceGate.OFF));
        assertTrue(LiveGatePolicy.shouldSend(close, true, SourceGate.OFF));

        LiveWindowPayload create = card("com.jingdong.app.mall", "ums:1:default", LiveWindowPayload.OP_CREATE);
        assertTrue(LiveGatePolicy.shouldSend(create, true, SourceGate.OFF));

        LiveWindowPayload flashback = card("com.tencent.tmgp.sgame", "game-fb:ums:9:default", LiveWindowPayload.OP_UPDATE);
        assertTrue(LiveGatePolicy.shouldSend(flashback, false, SourceGate.OFF));
    }

    @Test public void nullPayloadIsNeverSent() {
        assertFalse(LiveGatePolicy.shouldSend(null, false, SourceGate.ON));
        assertFalse(LiveGatePolicy.shouldSend(null, true, SourceGate.UNSET));
    }
}
