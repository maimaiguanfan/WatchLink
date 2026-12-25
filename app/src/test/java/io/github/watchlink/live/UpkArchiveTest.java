package io.github.watchlink.live;

import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.*;

public class UpkArchiveTest {
    @Test public void resolvesI18nReferenceNameAndOfficialDomains() throws Exception {
        UpkArchive.Parsed parsed = UpkArchive.parse(UpkTestFixtures.gameUpk());
        assertNotNull(parsed.card());
        assertEquals("536878737", parsed.card().serviceId());
        assertEquals("游戏倒计时", parsed.card().name());
        assertEquals(java.util.List.of("game"), parsed.card().domains());
    }

    @Test public void profileRanksSlotBoundFieldsByRegionThenPos() throws Exception {
        UpkArchive.Parsed parsed = UpkArchive.parse(UpkTestFixtures.gameUpk());
        assertNotNull(parsed.profile());
        assertFalse(parsed.profile().isEmpty());
        // compactCard (4) outranks expandedCard (3) for the title rank.
        assertEquals(java.util.List.of("capsuleTitle", "fluidTitle"), parsed.profile().titleFields());
        assertEquals(java.util.List.of("subContent"), parsed.profile().bodyFields());
        assertEquals(java.util.List.of("currentProgress"), parsed.profile().progressFields());
        // Only compact-region bindings feed the capsule candidates.
        assertEquals(java.util.List.of("capsuleTitle"), parsed.profile().capsuleTitleFields());
        assertTrue(parsed.profile().capsuleContentFields().isEmpty());
    }

    @Test public void realTemplateTreeDrivesRegionWeightsCapsuleAndProgressFields() throws Exception {
        UpkArchive.Parsed parsed = UpkArchive.parse(UpkTestFixtures.realUpk());
        assertNotNull(parsed.card());
        assertEquals("游戏倒计时", parsed.card().name());
        assertNotNull(parsed.profile());
        // compact (4) outranks expanded (3); leading slot supplies the title position.
        assertEquals(java.util.List.of("capsuleTitle", "fluidTitle"), parsed.profile().titleFields());
        // compact trailing text outranks the expanded description.
        assertEquals(java.util.List.of("capsuleStatus", "descriptionB"), parsed.profile().bodyFields());
        // Real capsule slots come from type=compact ancestors, not object keys.
        assertEquals(java.util.List.of("capsuleTitle"), parsed.profile().capsuleTitleFields());
        assertEquals(java.util.List.of("capsuleStatus"), parsed.profile().capsuleContentFields());
        // Widget value is a progress binding; its label/unit child is filtered out.
        assertEquals(java.util.List.of("progress", "percentValue"), parsed.profile().progressFields());
    }

    @Test public void deepTemplateTreesParseBeyondDefaultJsonDepth() throws Exception {
        StringBuilder open = new StringBuilder();
        StringBuilder close = new StringBuilder();
        for (int i = 0; i < 18; i++) {
            open.append("{\"type\":\"div\",\"attr\":{},\"children\":[");
            close.append("]}");
        }
        String page = "{\"template\":[{\"type\":\"card-template\",\"attr\":{},\"children\":["
                + "{\"type\":\"compact\",\"attr\":{},\"children\":[{\"type\":\"text\",\"attr\":{\"value\":\"{{deepTitle}}\"}}]},"
                + open + "{\"type\":\"text\",\"attr\":{\"value\":\"{{deepContent}}\"}}" + close
                + "]}]}";
        byte[] bytes = UpkTestFixtures.upk(UpkTestFixtures.GAME_CONFIG,
                java.util.Map.of("pages/index.json", page));
        UpkArchive.Parsed parsed = UpkArchive.parse(bytes);
        assertNotNull(parsed.profile());
        assertTrue(parsed.profile().titleFields().contains("deepTitle"));
        assertTrue(parsed.profile().bodyFields().contains("deepContent"));
    }

    @Test public void literalNameIsUsedAsIs() throws Exception {
        byte[] bytes = UpkTestFixtures.upk("""
                {"identifier":{"id":"9001","url":"com.oplus.weather.rain","name":"降雨提醒"},
                 "intent":{"domain":"weather"}}
                """, null);
        UpkArchive.Parsed parsed = UpkArchive.parse(bytes);
        assertEquals("降雨提醒", parsed.card().name());
        assertEquals(java.util.List.of("weather"), parsed.card().domains());
        assertTrue(parsed.profile().isEmpty());
    }

    @Test public void danglingReferenceFallsBackToUrlTail() throws Exception {
        byte[] bytes = UpkTestFixtures.upk("""
                {"identifier":{"id":"268452025","url":"com.oplus.nas","name":"@string:string.ompact_ticket_grabbing_left"},
                 "intent":{"domain":"business_app_system","action":["pantanal.intent.business.app.system.TICKET_GRABBING_ACCELERATION"]}}
                """, null);
        UpkArchive.Parsed parsed = UpkArchive.parse(bytes);
        assertEquals("nas", parsed.card().name());
        assertEquals(java.util.List.of("business_app_system", "business"), parsed.card().domains());
    }

    @Test public void emptyNameFallsBackToUrlTail() throws Exception {
        byte[] bytes = UpkTestFixtures.upk("""
                {"identifier":{"id":"268451928","url":"com.oplus.securitypermission.screenshare.protection","name":""},
                 "intent":{"domain":"common"}}
                """, null);
        assertEquals("protection", UpkArchive.parse(bytes).card().name());
    }

    @Test public void invalidOrEmptyInputYieldsEmptyParsed() {
        assertNull(UpkArchive.parse(new byte[0]).card());
        assertTrue(UpkArchive.parse(new byte[0]).profile().isEmpty());
        assertNull(UpkArchive.parse("not a zip".getBytes(StandardCharsets.UTF_8)).card());
        assertNull(UpkArchive.parse(new byte[]{'x'}).card());
    }

    @Test public void missingIdentifierOrIdYieldsNoCard() throws Exception {
        byte[] noIdentifier = UpkTestFixtures.upk("{\"intent\":{\"domain\":\"game\"}}", null);
        assertNull(UpkArchive.parse(noIdentifier).card());
        byte[] noId = UpkTestFixtures.upk("{\"identifier\":{\"url\":\"com.oplus.x.y\",\"name\":\"X\"}}", null);
        assertNull(UpkArchive.parse(noId).card());
    }
}
