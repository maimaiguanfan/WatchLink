package io.github.watchlink.live;

import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

public class UpkProfileMappingTest {
    private static final String SID = "7001";
    private static final UpkArchive.Profile PROFILE = new UpkArchive.Profile(
            List.of("slotHeadline"), List.of("slotBody"), List.of("slotPercent"),
            List.of("slotCapLeft"), List.of("slotCapRight"));

    private static final String SLOT_ONLY_ROW = "{\"slotHeadline\":\"骑手正在赶来\",\"slotBody\":\"预计6分钟送达\","
            + "\"slotCapLeft\":\"配送中\",\"slotCapRight\":\"6分钟\",\"slotPercent\":42}";

    @Before public void setUp() {
        UpkScanner.clearPublished();
        UpkScanner.setProfileEnabled(true);
        LiveSourceLedger.shutdown();
    }

    @After public void tearDown() {
        UpkScanner.clearPublished();
        UpkScanner.setProfileEnabled(true);
        LiveSourceLedger.shutdown();
    }

    private static void publishProfile() {
        UpkScanner.publish(new UpkScanner.Catalog(
                Map.of(SID, PROFILE), Map.of(SID, new UpkArchive.Card(SID, "测试卡", List.of("takeout")))));
    }

    @Test public void profileFillsTitleTextCapsuleAndProgress() {
        publishProfile();
        LiveWindowPayload payload = PantanalFluidParser.parseDecisionRow(
                7001L, "inst-1", "com.example.app", "LIFE", "takeout", SLOT_ONLY_ROW, "");
        assertNotNull(payload);
        assertEquals("骑手正在赶来", payload.title());
        assertEquals("预计6分钟送达", payload.text());
        assertEquals("配送中", payload.capsuleTitle());
        assertEquals("6分钟", payload.capsuleContent());
        assertEquals(42, payload.progress());
    }

    @Test public void presentationLabelledFieldsStayAuthoritativeOverProfile() {
        publishProfile();
        String row = "{\"fluidTitle\":\"外卖配送中\",\"subContent\":\"预计8分钟送达\","
                + "\"slotHeadline\":\"旧标题\",\"slotBody\":\"旧正文\",\"slotPercent\":90}";
        LiveWindowPayload payload = PantanalFluidParser.parseDecisionRow(
                7001L, "inst-2", "com.example.app", "LIFE", "takeout", row, "");
        assertNotNull(payload);
        assertEquals("外卖配送中", payload.title());
        assertTrue(payload.text().contains("预计8分钟送达"));
        assertNotEquals("旧标题", payload.title());
    }

    @Test public void withoutProfileTheSameSlotOnlyRowCannotBeParsed() {
        assertNull(PantanalFluidParser.parseDecisionRow(
                7001L, "inst-3", "com.example.app", "LIFE", "takeout", SLOT_ONLY_ROW, ""));
    }

    @Test public void killSwitchDisablesProfileMapping() {
        publishProfile();
        UpkScanner.setProfileEnabled(false);
        assertNull(PantanalFluidParser.parseDecisionRow(
                7001L, "inst-4", "com.example.app", "LIFE", "takeout", SLOT_ONLY_ROW, ""));
        UpkScanner.setProfileEnabled(true);
        assertNotNull(PantanalFluidParser.parseDecisionRow(
                7001L, "inst-5", "com.example.app", "LIFE", "takeout", SLOT_ONLY_ROW, ""));
    }

    @Test public void pushDataAlsoUsesTheProfile() {
        publishProfile();
        String ui = "{\"ui_data\":{\"serviceId\":7001,\"slotHeadline\":\"骑手正在赶来\","
                + "\"slotBody\":\"预计6分钟送达\",\"slotPercent\":65}}";
        LiveWindowPayload payload = PantanalFluidParser.parsePushData(
                30001, 88, "takeout_card", "takeout_card", "takeout", ui, "", "");
        assertNotNull(payload);
        assertEquals("骑手正在赶来", payload.title());
        assertEquals("预计6分钟送达", payload.text());
        assertEquals(65, payload.progress());
    }
}
