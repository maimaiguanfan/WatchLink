package io.github.watchlink.live;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class CatalogSnapshotTest {
    private static Map<String, UpkArchive.Card> cards() {
        Map<String, UpkArchive.Card> cards = new LinkedHashMap<>();
        cards.put("536878737", new UpkArchive.Card("536878737", "游戏倒计时", List.of("game")));
        cards.put("536878733", new UpkArchive.Card("536878733", "美团外卖", List.of("delivery", "takeout")));
        return cards;
    }

    private static Map<Long, List<LiveSourceLedger.SourceWeight>> sources() {
        Map<Long, List<LiveSourceLedger.SourceWeight>> sources = new LinkedHashMap<>();
        sources.put(536878733L, List.of(
                new LiveSourceLedger.SourceWeight("com.sankuai.meituan", 3, 1_000L),
                new LiveSourceLedger.SourceWeight("com.taobao.taobao", 1, 900L)));
        return sources;
    }

    @Test public void roundTripsCatalogSourcesAndObserved() {
        List<CatalogSnapshot.Observed> observed = List.of(
                new CatalogSnapshot.Observed("key:ums:push:type:426:ab12", "淘宝闪购订单履约"));
        String json = CatalogSnapshot.encode(cards(), sources(), observed);
        assertTrue(json.startsWith("{\"v\":1,"));
        CatalogSnapshot.Decoded decoded = CatalogSnapshot.decode(json);
        assertEquals(2, decoded.catalog().size());
        assertEquals("游戏倒计时", decoded.catalog().get("536878737").name());
        assertEquals(List.of("delivery", "takeout"), decoded.catalog().get("536878733").domains());
        assertEquals("com.sankuai.meituan", decoded.sources().get("536878733").pkg());
        assertEquals(3, decoded.sources().get("536878733").weight());
        assertEquals(1, decoded.observed().size());
        assertEquals("淘宝闪购订单履约", decoded.observed().get(0).title());
    }

    @Test public void escapesQuotesAndControlCharacters() {
        Map<String, UpkArchive.Card> cards = Map.of("1", new UpkArchive.Card("1", "他说\"你好\"\n第二行", List.of()));
        String json = CatalogSnapshot.encode(cards, Map.of(), List.of());
        assertEquals("他说\"你好\"\n第二行", CatalogSnapshot.decode(json).catalog().get("1").name());
    }

    @Test public void skipsInvalidObservedEntriesWithoutLeakingCommas() {
        List<CatalogSnapshot.Observed> observed = new ArrayList<>();
        observed.add(null);
        observed.add(new CatalogSnapshot.Observed("", "空键"));
        observed.add(new CatalogSnapshot.Observed("key:ums:push:type:426:ab12", "淘宝闪购订单履约"));
        observed.add(new CatalogSnapshot.Observed(null, "空"));
        String json = CatalogSnapshot.encode(cards(), sources(), observed);
        assertFalse(json.contains("[,"));
        assertFalse(json.contains(",{,\"k\")"));
        assertFalse(json.contains(",,{"));
        CatalogSnapshot.Decoded decoded = CatalogSnapshot.decode(json);
        assertEquals(1, decoded.observed().size());
        assertEquals("key:ums:push:type:426:ab12", decoded.observed().get(0).key());
        assertEquals("淘宝闪购订单履约", decoded.observed().get(0).title());
    }

    @Test public void corruptOrEmptyInputDecodesToEmptySnapshot() {
        assertTrue(CatalogSnapshot.decode(null).catalog().isEmpty());
        assertTrue(CatalogSnapshot.decode("").catalog().isEmpty());
        assertTrue(CatalogSnapshot.decode("{broken").sources().isEmpty());
        assertTrue(CatalogSnapshot.decode("{\"v\":1,\"catalog\":{}}").observed().isEmpty());
        assertTrue(CatalogSnapshot.decode("{\"v\":2,\"catalog\":{\"1\":{\"n\":\"bad\"}}}").catalog().isEmpty());
    }

    @Test public void namesAloneCannotOverflowTheByteLimitOrPreventLaterCards() {
        Map<String, UpkArchive.Card> catalog = new LinkedHashMap<>();
        catalog.put("1", new UpkArchive.Card("1", "过长".repeat(12_000), List.of()));
        catalog.putAll(cards());
        String json = CatalogSnapshot.encode(catalog, sources(), List.of());
        assertTrue(json.getBytes(StandardCharsets.UTF_8).length <= CatalogSnapshot.MAX_BYTES);
        CatalogSnapshot.Decoded decoded = CatalogSnapshot.decode(json);
        assertEquals(cards().keySet(), decoded.catalog().keySet());
        assertEquals("com.sankuai.meituan", decoded.sources().get("536878733").pkg());
    }

    @Test public void sourcesAloneCannotOverflowTheByteLimit() {
        Map<Long, List<LiveSourceLedger.SourceWeight>> src = new LinkedHashMap<>();
        for (long i = 1; i < 20; i++) {
            src.put(i, List.of(new LiveSourceLedger.SourceWeight("com.example.app" + i, 1, 1_000L)));
        }
        String json = CatalogSnapshot.encode(cards(), src, List.of(), 100);
        assertTrue(json.getBytes(StandardCharsets.UTF_8).length <= 100);
        assertEquals("com.example.app1", CatalogSnapshot.decode(json).sources().get("1").pkg());
        assertEquals("", CatalogSnapshot.encode(cards(), src, List.of(), 1));
    }

    @Test public void emptyMapsFitSmallBudget() {
        String json = CatalogSnapshot.encode(Map.of(), Map.of(), List.of());
        assertTrue(json.getBytes(StandardCharsets.UTF_8).length <= 64);
        CatalogSnapshot.Decoded decoded = CatalogSnapshot.decode(json);
        assertTrue(decoded.catalog().isEmpty());
        assertTrue(decoded.observed().isEmpty());
    }

    @Test public void trimsObservedEntriesFirstWhenOverBudget() {
        List<CatalogSnapshot.Observed> observed = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            observed.add(new CatalogSnapshot.Observed("key:ums:push:type:426:obs" + i,
                    "未知归属卡片标题编号" + i + "用于撑大快照体积"));
        }
        String full = CatalogSnapshot.encode(cards(), sources(), observed);
        String withoutObserved = CatalogSnapshot.encode(cards(), sources(), List.of());
        assertTrue(full.getBytes(StandardCharsets.UTF_8).length > withoutObserved.getBytes(StandardCharsets.UTF_8).length);
        int budget = withoutObserved.getBytes(StandardCharsets.UTF_8).length + 100;
        String degraded = CatalogSnapshot.encode(cards(), sources(), observed, budget);
        assertTrue(degraded.getBytes(StandardCharsets.UTF_8).length <= budget);
        CatalogSnapshot.Decoded decoded = CatalogSnapshot.decode(degraded);
        // Catalog and sources survive intact; only observed entries were trimmed.
        assertEquals(2, decoded.catalog().size());
        assertEquals(List.of("game"), decoded.catalog().get("536878737").domains());
        assertEquals("com.sankuai.meituan", decoded.sources().get("536878733").pkg());
        assertEquals(3, decoded.sources().get("536878733").weight());
        assertTrue(decoded.observed().size() < 8);
    }

    @Test public void dropsSourceWeightsThenDomainsWhenStillOverBudget() {
        List<CatalogSnapshot.Observed> observed = List.of(
                new CatalogSnapshot.Observed("key:ums:push:type:426:ab12", "淘宝闪购订单履约"));
        String noObserved = CatalogSnapshot.encode(cards(), sources(), List.of());
        int noObservedSize = noObserved.getBytes(StandardCharsets.UTF_8).length;

        // Budget one byte under the weights-included size -> weights must be dropped.
        String dropWeights = CatalogSnapshot.encode(cards(), sources(), observed, noObservedSize - 1);
        assertTrue(dropWeights.getBytes(StandardCharsets.UTF_8).length <= noObservedSize - 1);
        assertFalse(dropWeights.contains("\"w\":"));
        assertTrue(dropWeights.contains("\"d\":"));
        CatalogSnapshot.Decoded decoded = CatalogSnapshot.decode(dropWeights);
        assertTrue(decoded.observed().isEmpty());
        assertEquals("com.sankuai.meituan", decoded.sources().get("536878733").pkg());

        // Budget one byte under the weights-dropped size -> domains must be dropped too.
        int weightlessSize = dropWeights.getBytes(StandardCharsets.UTF_8).length;
        String dropDomains = CatalogSnapshot.encode(cards(), sources(), observed, weightlessSize - 1);
        assertTrue(dropDomains.getBytes(StandardCharsets.UTF_8).length <= weightlessSize - 1);
        assertFalse(dropDomains.contains("\"d\":"));
        assertFalse(dropDomains.contains("\"w\":"));
        CatalogSnapshot.Decoded minimal = CatalogSnapshot.decode(dropDomains);
        assertEquals("游戏倒计时", minimal.catalog().get("536878737").name());
        assertTrue(minimal.catalog().get("536878737").domains().isEmpty());
    }
}
