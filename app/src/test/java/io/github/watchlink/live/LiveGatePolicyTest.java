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

    @Test public void refreshOmitsDisabledCardsAndTheirPresenceButRetainsUnreadableRows() {
        var denied = card("demo.denied", "ums:1:default", LiveWindowPayload.OP_UPDATE);
        var allowed = card("demo.allowed", "ums:2:default", LiveWindowPayload.OP_UPDATE);
        var game = card("demo.game", "game-fb:ums:3:default", LiveWindowPayload.OP_UPDATE);
        var scan = new UmsSourceState.Snapshot(java.util.List.of(denied, allowed, game),
                java.util.Set.of(denied.stableKey(), allowed.stableKey(), game.stableKey(), "ums:4:unknown"), false);
        var reply = LiveGatePolicy.forRefresh(scan, key -> LiveGateKey.prefKeyOf(allowed).equals(key)
                ? SourceGate.ON : SourceGate.OFF);
        assertEquals(java.util.List.of(allowed), reply.payloads());
        assertEquals(java.util.Set.of(allowed.stableKey(), "ums:4:unknown"), reply.retained());
        assertFalse(reply.complete());
        assertTrue(scan.retained().contains(denied.stableKey()));
    }
}
