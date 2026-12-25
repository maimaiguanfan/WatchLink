package io.github.watchlink.live;

import org.junit.Test;
import static org.junit.Assert.*;

public class LiveGateKeyTest {
    private static LiveWindowPayload card(String pkg, String stableKey) {
        return new LiveWindowPayload(LiveWindowPayload.SOURCE_UMS, stableKey, pkg, "标题", "正文",
                "", "", LiveWindowPayload.EVENT_DELIVERY, 30, LiveWindowPayload.OP_UPDATE);
    }

    @Test public void concretePackageUsesLowercasedPkgKey() {
        assertEquals("pkg:com.jingdong.app.mall", LiveGateKey.of(card("com.jingdong.app.mall", "ums:1:default")));
        assertEquals("pkg:com.jd.app.mall", LiveGateKey.of(card("Com.JD.App.Mall", "ums:1:default")));
    }

    @Test public void genericHostPackagesFallBackToStableKey() {
        for (String generic : new String[]{"com.oplus.pantanal.ums", "com.oplus.exsystemservice",
                "com.oplus.sceneservice", "com.oplus.cardservice"}) {
            LiveWindowPayload payload = card(generic, "ums:push:cid:42:abcdef0123456789");
            assertEquals("key:ums:push:cid:42:abcdef0123456789", LiveGateKey.of(payload));
        }
    }

    @Test public void invalidPackageNormalizesToGenericAndUsesKeyBranch() {
        LiveWindowPayload payload = card("not a package", "ums:7:default");
        assertEquals(LiveWindowPayload.DEFAULT_PACKAGE, payload.packageName());
        assertEquals("key:ums:7:default", LiveGateKey.of(payload));
    }

    @Test public void missingStableKeyOrNullPayloadYieldsNull() {
        assertNull(LiveGateKey.of(null));
        assertNull(LiveGateKey.of(card("com.oplus.pantanal.ums", "   ")));
    }

    @Test public void gateKeyIgnoresOperationAndIsStableAcrossUpdates() {
        LiveWindowPayload create = card("com.taobao.taobao", "ums:536878973:inst").withOperation(LiveWindowPayload.OP_CREATE);
        LiveWindowPayload update = create.withOperation(LiveWindowPayload.OP_UPDATE);
        LiveWindowPayload close = create.withOperation(LiveWindowPayload.OP_CLOSE);
        assertEquals(LiveGateKey.of(create), LiveGateKey.of(update));
        assertEquals(LiveGateKey.of(create), LiveGateKey.of(close));
    }
}
