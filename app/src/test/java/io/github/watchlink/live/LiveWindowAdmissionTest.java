package io.github.watchlink.live;

import org.junit.Test;
import static org.junit.Assert.*;

public class LiveWindowAdmissionTest {
    private static final String MARKET = "com.heytap.market";
    private static final String ORDER = "{\"title\":\"正在配送\",\"text\":\"骑手已取餐\",\"progress\":35}";

    @Test public void marketCannotMasqueradeAsAnAllowedSceneInAnyCapturePath() {
        for (String scene : new String[]{"download_queue", "queue", "takeout", "game_revive"}) {
            assertNull(PantanalFluidParser.parseDecisionRow(1, "x", MARKET, "", scene, ORDER, ""));
            assertNull(PantanalFluidParser.parsePushData(1, 1, "", scene, "", ORDER, MARKET, ""));
        }
        assertNull(PantanalFluidParser.parsePromotedNotification("n", MARKET, "软件商店",
                2, true, "ProgressStyle", "{}", "排队中", "正在配送", "", "", "", 35, 100, false));
    }

    @Test public void preservesExcludedOriginEvenWhenFlatteningPrefersAnotherPackage() {
        String raw = "{\"hostPackage\":\"com.oplus.pantanal.ums\",\"launchPackage\":\"com.tencent.tmgp.sgame\","
                + "\"ui_data\":{\"hostPackage\":\"com.heytap.market\",\"title\":\"复活倒计时 10秒\"}}";
        var result = PantanalFluidParser.capturePushData(1, 77, "", "game_revive", "", raw, "", "ums:old");
        assertTrue(result.excluded());
        assertNull(result.payload());
        assertTrue(result.stableKey().startsWith("ums:push:cid:77:"));
        assertNotEquals("ums:old", result.stableKey());
        var decision = PantanalFluidParser.captureDecisionRow(2, "a", "com.oplus.pantanal.ums", "", "takeout",
                "{\"packageName\":\"com.heytap.market\"}",
                "{\"packageName\":\"me.ele\",\"title\":\"骑手已取餐\"}");
        assertTrue(decision.excluded());
        assertEquals("ums:2:a", decision.stableKey());
    }

    @Test public void genericQueueAndDownloadTasksAreNotBusinessQueues() {
        for (String scene : new String[]{"download_queue", "install", "app_update", "queue"}) {
            assertNull(PantanalFluidParser.parseDecisionRow(1, "q", "example.app", "", scene,
                    "{\"title\":\"任务\",\"text\":\"排队中\",\"progress\":20}", ""));
        }
        for (String text : new String[]{"排队中", "排队进度", "已完成", "正在下载", "正在安装", "应用更新"}) {
            assertNull(PantanalFluidParser.parsePromotedNotification("n", "example.app", "应用",
                    2, true, "ProgressStyle", null, "任务", text, "", "", "", 20, 100, false));
        }
        var rejected = PantanalFluidParser.captureDecisionRow(9, "old", "example.app", "", "download_queue",
                "{\"shopName\":\"商店\",\"queueNo\":4,\"text\":\"排队中\"}", "");
        assertTrue(rejected.excluded());
        assertEquals("ums:9:old", rejected.stableKey());
    }

    @Test public void merchantQueueAndTravelDownloadLinkRemainValid() {
        assertNotNull(PantanalFluidParser.parseDecisionRow(1, "q", "example.app", "", "queue",
                "{\"shopName\":\"火锅店\",\"queueNo\":\"A12\",\"waitTime\":\"10分钟\"}", ""));
        assertNotNull(PantanalFluidParser.parsePromotedNotification("n", "example.app", "",
                2, true, "", null, "火锅餐厅", "等位中，前方还有3桌", "", "", "", -1, 0, false));
        assertNotNull(PantanalFluidParser.parseDecisionRow(2, "f", "example.app", "TRAVEL", "flight",
                "{\"flightNo\":\"CA1234\",\"title\":\"正在登机\",\"text\":\"点击下载登机牌\"}", ""));
    }

    @Test public void explicitExclusionClosesTheTrackedInstanceAndItsPendingUpdate() {
        var tracker = new LiveWindowTracker();
        var old = new LiveWindowPayload("UMS", "ums:9:old", MARKET, "下载", "10%", "下载", "10%", "QUEUE", 10, 0);
        tracker.onUpsert(old, 0);
        tracker.onUpsert(new LiveWindowPayload("UMS", old.stableKey(), MARKET,
                "下载", "11%", "下载", "11%", "QUEUE", 11, 1), 100);
        assertEquals(1, tracker.closePackage(MARKET).size());
        assertTrue(tracker.drainPending(5000).isEmpty());
    }
}
