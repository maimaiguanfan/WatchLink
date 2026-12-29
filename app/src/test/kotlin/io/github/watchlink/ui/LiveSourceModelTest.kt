package io.github.watchlink.ui

import io.github.watchlink.live.CatalogSnapshot
import io.github.watchlink.live.LiveSourceLedger
import io.github.watchlink.live.LiveIconWire
import io.github.watchlink.live.SourceGate
import io.github.watchlink.live.UpkArchive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveSourceModelTest {
    @Test fun staleIconRepliesNeverCompleteAnotherRequestAndClosingDropsPrivateFrames() {
        val pending = LiveSourcesState(
            loaded = true, snapshotJson = "transient", iconTask = LiveIconRequest("100", "new"),
            iconQueue = listOf("200"), officialIcons = mapOf("300" to "data"),
            gates = mapOf("pkg:example.app" to SourceGate.OFF),
        )
        val stale = LiveIconWire.encodeError("old", "100", LiveIconWire.ERROR_NOT_FOUND)
        val wrongSid = LiveIconWire.encodeError("new", "101", LiveIconWire.ERROR_NOT_FOUND)
        val current = LiveIconWire.encodeError("new", "100", LiveIconWire.ERROR_NOT_FOUND)
        assertTrue(pending === pending.acceptIconResponse(stale))
        assertTrue(pending === pending.acceptIconResponse(wrongSid))
        val failed = pending.acceptIconResponse(current)
        assertNull(failed.iconTask)
        assertEquals(setOf("100"), failed.iconFailed)
        val closed = pending.withoutFrames()
        assertEquals(LiveSourcesState(gates = pending.gates), closed)
        assertTrue(closed === closed.acceptIconResponse(current))
    }

    private fun snapshotJson(
        cards: List<UpkArchive.Card>,
        sources: List<Pair<String, String>>,
        observed: List<CatalogSnapshot.Observed> = emptyList(),
    ): String {
        val catalog = LinkedHashMap<String, UpkArchive.Card>()
        for (card in cards) catalog[card.serviceId()] = card
        val weights = LinkedHashMap<Long, List<LiveSourceLedger.SourceWeight>>()
        for ((sid, pkg) in sources) {
            weights[sid.toLong()] = listOf(LiveSourceLedger.SourceWeight(pkg, 3, 1L))
        }
        return CatalogSnapshot.encode(catalog, weights, observed)
    }

    private fun resolver(vararg labels: Pair<String, String>): LiveAppResolver {
        val map = labels.toMap()
        return LiveAppResolver { pkg -> map[pkg]?.let(::LiveAppInfo) }
    }

    private fun LiveSourceList.row(title: String): LiveSourceRow =
        sections.flatMap { it.rows }.firstOrNull { it.title == title }
            ?: error("Missing row $title in ${sections.map { it.title to it.rows.map { row -> row.title } }}")

    @Test
    fun emptyOrMalformedSnapshotBuildsNoSections() {
        val resolver = resolver()
        for (json in listOf(null, "", "   ", "{not json", "{\"v\":1}")) {
            val list = LiveSourceModel.build(json, emptyMap(), SourceGate.UNSET, resolver)
            assertTrue("sections for $json", list.sections.isEmpty())
            assertEquals(0, list.hiddenFiltered)
        }
    }

    @Test
    fun appsAggregateByPackageAndGroupByTheirPrimaryOfficialDomain() {
        val json = snapshotJson(
            cards = listOf(
                UpkArchive.Card("1", "美团外卖", listOf("delivery", "takeout")),
                UpkArchive.Card("2", "京东快递", listOf("delivery")),
                UpkArchive.Card("3", "王者倒计时", listOf("game")),
                UpkArchive.Card("4", "美团打车", listOf("ridehailing")),
            ),
            sources = listOf(
                "1" to "com.sankuai.meituan",
                "2" to "com.jingdong.app.mall",
                "3" to "com.tencent.tmgp.sgame",
                "4" to "com.sankuai.meituan",
            ),
        )
        val list = LiveSourceModel.build(
            json, emptyMap(), SourceGate.UNSET,
            resolver(
                "com.sankuai.meituan" to "美团",
                "com.jingdong.app.mall" to "京东",
                "com.tencent.tmgp.sgame" to "王者荣耀",
            ),
        )
        assertEquals(listOf("外卖", "快递配送", "游戏"), list.sections.map { it.title })
        // 美团 has one takeout card and one ridehailing card; the tie resolves to the earlier dictionary group.
        val meituan = list.row("美团")
        assertEquals("pkg:com.sankuai.meituan", meituan.gateKey)
        assertTrue(meituan.subtitle, meituan.subtitle.contains("美团外卖") && meituan.subtitle.contains("美团打车"))
        assertEquals("pkg:com.jingdong.app.mall", list.row("京东").gateKey)
        assertTrue(list.row("京东").subtitle.contains("涉及官方卡：京东快递"))
        assertEquals(0, list.hiddenFiltered)
    }

    @Test
    fun defaultViewHidesInternalAndUnresolvedAppsUntilShowAll() {
        val json = snapshotJson(
            cards = listOf(
                UpkArchive.Card("1", "京东快递", listOf("delivery")),
                UpkArchive.Card("2", "远程控制", listOf("system")),
                UpkArchive.Card("3", "未知工具", listOf("system_tools")),
            ),
            sources = listOf(
                "1" to "com.jingdong.app.mall",
                "2" to "com.oplus.exsystemservice",
                "3" to "com.example.uninstalled",
            ),
        )
        val labels = resolver("com.jingdong.app.mall" to "京东")
        val hidden = LiveSourceModel.build(json, emptyMap(), SourceGate.UNSET, labels)
        assertEquals(listOf("快递配送"), hidden.sections.map { it.title })
        assertEquals(2, hidden.hiddenFiltered)
        assertEquals(SourceGate.UNSET, hidden.row("京东").gate)

        val all = LiveSourceModel.build(json, emptyMap(), SourceGate.UNSET, labels, showAll = true)
        assertEquals(0, all.hiddenFiltered)
        val internal = all.row("com.oplus.exsystemservice")
        assertTrue(internal.subtitle.contains("系统内部"))
        val unresolved = all.row("com.example.uninstalled")
        assertTrue(unresolved.subtitle.contains("系统内部"))
        assertEquals("pkg:com.example.uninstalled", unresolved.gateKey)
    }

    @Test
    fun searchMatchesAppNamePackageOfficialCardNameAndFallbackKey() {
        val json = snapshotJson(
            cards = listOf(
                UpkArchive.Card("1", "京东快递", listOf("delivery")),
                UpkArchive.Card("2", "美团外卖", listOf("takeout")),
            ),
            sources = listOf(
                "1" to "com.jingdong.app.mall",
                "2" to "com.sankuai.meituan",
            ),
            observed = listOf(CatalogSnapshot.Observed("key:ums:push:type:426:ab12", "淘宝闪购订单履约")),
        )
        val labels = resolver("com.jingdong.app.mall" to "京东", "com.sankuai.meituan" to "美团")
        fun titles(query: String) = LiveSourceModel.build(
            json, emptyMap(), SourceGate.UNSET, labels, query = query,
        ).sections.flatMap { it.rows }.map { it.title }

        assertEquals(listOf("京东"), titles("jingdong"))
        assertEquals(listOf("京东"), titles("app.mall"))
        assertEquals(listOf("京东"), titles("京东快递"))
        assertEquals(listOf("美团"), titles("美团外卖"))
        assertEquals(listOf("美团"), titles("美团"))
        assertEquals(listOf("淘宝闪购订单履约"), titles("key:ums:push:type:426"))
        assertTrue(titles("完全不匹配").isEmpty())
        assertEquals(3, titles("").size)
    }

    @Test
    fun sourceGatesFollowAllApplicationsOrSelectedOnlyScopes() {
        val json = snapshotJson(
            cards = listOf(
                UpkArchive.Card("1", "京东快递", listOf("delivery")),
                UpkArchive.Card("2", "美团外卖", listOf("takeout")),
                UpkArchive.Card("3", "淘宝订单", listOf("delivery")),
            ),
            sources = listOf(
                "1" to "com.jingdong.app.mall",
                "2" to "com.sankuai.meituan",
                "3" to "com.taobao.taobao",
            ),
        )
        val labels = resolver(
            "com.jingdong.app.mall" to "京东",
            "com.sankuai.meituan" to "美团",
            "com.taobao.taobao" to "淘宝",
        )
        val gates = mapOf(
            "pkg:com.jingdong.app.mall" to SourceGate.OFF,
            "pkg:com.sankuai.meituan" to SourceGate.ON,
            "pkg:com.taobao.taobao" to SourceGate.UNSET,
        )
        val all = LiveSourceModel.build(json, gates, SourceGate.UNSET, labels)
        assertFalse(all.row("京东").checked)
        assertTrue(all.row("美团").checked)
        assertTrue(all.row("淘宝").checked)

        val selected = LiveSourceModel.build(json, gates, SourceGate.OFF, labels)
        assertFalse(selected.row("京东").checked)
        assertTrue(selected.row("美团").checked)
        assertFalse(selected.row("淘宝").checked)
    }

    @Test
    fun unknownOwnershipEntriesAndOrphanGatesStayReachable() {
        val json = snapshotJson(
            cards = listOf(UpkArchive.Card("1", "京东快递", listOf("delivery"))),
            sources = listOf("1" to "com.jingdong.app.mall"),
            observed = listOf(CatalogSnapshot.Observed("key:ums:push:type:426:ab12", "淘宝闪购订单履约")),
        )
        val gates = mapOf(
            "key:ums:push:type:426:ab12" to SourceGate.ON,
            "key:ums:push:order:deadbeef" to SourceGate.OFF,
            "pkg:com.example.vanished" to SourceGate.OFF,
        )
        val labels = resolver("com.jingdong.app.mall" to "京东")
        val list = LiveSourceModel.build(json, gates, SourceGate.UNSET, labels)
        val unknown = list.sections.first { it.title == "未识别来源" }
        assertEquals(listOf("淘宝闪购订单履约", "ums:push:order:deadbeef"), unknown.rows.map { it.title })
        assertTrue(unknown.rows[0].checked)
        assertFalse(unknown.rows[1].checked)
        assertEquals("key:ums:push:type:426:ab12", unknown.rows[0].gateKey)
        // An explicit OFF on a package that vanished from the snapshot remains reachable once shown.
        val shown = LiveSourceModel.build(json, gates, SourceGate.UNSET, labels, showAll = true)
        val vanished = shown.row("com.example.vanished")
        assertEquals("pkg:com.example.vanished", vanished.gateKey)
        assertFalse(vanished.checked)
    }

    @Test
    fun unlearnedCatalogCardsArePendingUntilShownAndAreNotGated() {
        val json = snapshotJson(
            cards = listOf(
                UpkArchive.Card("1", "京东快递", listOf("delivery")),
                UpkArchive.Card("9", "待学习卡片", listOf("takeout")),
            ),
            sources = listOf("1" to "com.jingdong.app.mall"),
        )
        val labels = resolver("com.jingdong.app.mall" to "京东")
        val hidden = LiveSourceModel.build(json, emptyMap(), SourceGate.UNSET, labels)
        assertEquals(listOf("快递配送"), hidden.sections.map { it.title })
        assertEquals(1, hidden.hiddenFiltered)

        val shown = LiveSourceModel.build(json, emptyMap(), SourceGate.UNSET, labels, showAll = true)
        val pending = shown.sections.first { it.title == "待学习卡片" }
        assertEquals(listOf("待学习卡片"), pending.rows.map { it.title })
        assertNull(pending.rows[0].gateKey)
        assertFalse(pending.rows[0].checked)
        assertEquals(SourceGate.UNSET, pending.rows[0].gate)
        assertTrue(pending.rows[0].subtitle.contains("待学习"))
    }

    @Test
    fun genericOrMissingDomainsFallBackToTheOtherGroup() {
        val json = snapshotJson(
            cards = listOf(
                UpkArchive.Card("1", "系统服务", listOf("common")),
                UpkArchive.Card("2", "无域卡", emptyList()),
            ),
            sources = listOf("1" to "com.example.a", "2" to "com.example.b", "3" to "com.example.c"),
        )
        val labels = resolver(
            "com.example.a" to "应用甲",
            "com.example.b" to "应用乙",
            "com.example.c" to "应用丙",
        )
        val list = LiveSourceModel.build(json, emptyMap(), SourceGate.UNSET, labels)
        assertEquals(listOf("其他"), list.sections.map { it.title })
        assertEquals(setOf("应用甲", "应用乙", "应用丙"), list.sections.single().rows.map { it.title }.toSet())
        assertTrue(list.row("应用甲").subtitle.contains("系统服务"))
        assertTrue(list.row("应用乙").subtitle.contains("涉及官方卡：无域卡"))
        assertTrue(list.row("应用丙").subtitle.contains("未关联官方卡片"))
    }

    @Test
    fun rowsWithinAGroupSortByLabel() {
        val json = snapshotJson(
            cards = listOf(
                UpkArchive.Card("1", "卡甲", listOf("delivery")),
                UpkArchive.Card("2", "卡乙", listOf("delivery")),
            ),
            sources = listOf("1" to "com.example.zeta", "2" to "com.example.alpha"),
        )
        val list = LiveSourceModel.build(
            json, emptyMap(), SourceGate.UNSET,
            resolver("com.example.zeta" to "Beta", "com.example.alpha" to "Alpha"),
        )
        assertEquals(listOf("Alpha", "Beta"), list.sections.single().rows.map { it.title })
    }

    @Test fun anExplicitOverrideCanBeClearedEvenWhenTheSourceCannotBeResolved() {
        val key = "pkg:com.example.missing"
        val state = LiveSourcesState(gates = mapOf(key to SourceGate.ON), defaultGate = SourceGate.OFF)
        val list = LiveSourceModel.build(null, state.effectiveGates(), state.defaultGate, resolver())
        assertTrue(list.row("com.example.missing").checked)
        val reset = state.copy(pending = mapOf(key to SourceGate.UNSET))
        assertTrue(reset.effectiveGates().isEmpty())
        assertEquals(SourceGate.ON, state.gates[key])
    }

    @Test
    fun pendingOptimisticGatesAndScopeProjection() {
        val state = LiveSourcesState(
            gates = mapOf("pkg:a" to SourceGate.ON),
            defaultGate = SourceGate.OFF,
            pending = mapOf("pkg:a" to SourceGate.OFF, "pkg:b" to SourceGate.ON),
        )
        assertEquals(LiveSourceScope.SELECTED, state.scope)
        assertEquals(
            mapOf("pkg:a" to SourceGate.OFF, "pkg:b" to SourceGate.ON),
            state.effectiveGates(),
        )
        assertEquals(LiveSourceScope.ALL, LiveSourcesState().scope)
        assertTrue(LiveSourcesState().effectiveGates().isEmpty())
    }

    @Test
    fun rowsExposeDomainGlyphAndFirstOfficialCardSid() {
        val json = snapshotJson(
            cards = listOf(
                UpkArchive.Card("101", "京东快递", listOf("delivery")),
                UpkArchive.Card("102", "美团外卖", listOf("takeout")),
                UpkArchive.Card("103", "京东白条", listOf("wallet_nfc_card_swipe")),
                UpkArchive.Card("999", "待学习卡片", listOf("takeout")),
            ),
            sources = listOf(
                "101" to "com.jingdong.app.mall",
                "103" to "com.jingdong.app.mall",
                "102" to "com.sankuai.meituan",
            ),
            observed = listOf(CatalogSnapshot.Observed("key:ums:push:type:426:ab12", "未知归属卡")),
        )
        val labels = resolver("com.jingdong.app.mall" to "京东", "com.sankuai.meituan" to "美团")
        val list = LiveSourceModel.build(json, emptyMap(), SourceGate.UNSET, labels, showAll = true)

        // 京东 ties between 快递配送 and 刷卡出行; the earlier group wins and drives the local glyph.
        val jd = list.row("京东")
        assertEquals("快递配送", list.sections.first { row -> row.rows.any { it.title == "京东" } }.title)
        assertEquals(LiveSourceIconKind.PACKAGE, jd.icon)
        // The first card encountered for the package is the on-demand official icon target.
        assertEquals("101", jd.officialSid)

        val meituan = list.row("美团")
        assertEquals(LiveSourceIconKind.PACKAGE, meituan.icon)
        assertEquals("102", meituan.officialSid)

        val pending = list.sections.first { it.title == "待学习卡片" }.rows.single()
        assertEquals("999", pending.officialSid)
        assertEquals(LiveSourceIconKind.PENDING, pending.icon)
        assertNull(pending.gateKey)

        val unknown = list.sections.first { it.title == "未识别来源" }.rows.single()
        assertEquals(LiveSourceIconKind.UNKNOWN, unknown.icon)
        assertNull(unknown.officialSid)
    }

    @Test
    fun officialSidFollowsTheRowsPrimaryGroupInsteadOfCardOrder() {
        val json = snapshotJson(
            cards = listOf(
                UpkArchive.Card("201", "天气提醒", listOf("weather")),
                UpkArchive.Card("202", "美团外卖一", listOf("takeout")),
                UpkArchive.Card("203", "美团外卖二", listOf("takeout")),
            ),
            sources = listOf(
                "201" to "com.sankuai.meituan",
                "202" to "com.sankuai.meituan",
                "203" to "com.sankuai.meituan",
            ),
        )
        val list = LiveSourceModel.build(
            json, emptyMap(), SourceGate.UNSET, resolver("com.sankuai.meituan" to "美团"),
        )
        val row = list.row("美团")
        assertEquals("外卖", list.sections.first { section -> section.rows.any { it.title == "美团" } }.title)
        assertEquals(LiveSourceIconKind.PACKAGE, row.icon)
        assertEquals("202", row.officialSid)
    }

    @Test
    fun everyOfficialDomainGroupMapsToADedicatedLocalGlyphKind() {
        val expected = mapOf(
            "外卖" to LiveSourceIconKind.PACKAGE,
            "快递配送" to LiveSourceIconKind.PACKAGE,
            "打车出行" to LiveSourceIconKind.CAR,
            "出行服务" to LiveSourceIconKind.TRANSIT,
            "红绿灯提醒" to LiveSourceIconKind.TRAFFIC,
            "充电服务" to LiveSourceIconKind.BOLT,
            "刷卡出行" to LiveSourceIconKind.CARD,
            "影音娱乐" to LiveSourceIconKind.MEDIA,
            "游戏" to LiveSourceIconKind.GAME,
            "天气" to LiveSourceIconKind.WEATHER,
            "考勤打卡" to LiveSourceIconKind.CALENDAR,
            "日历日程" to LiveSourceIconKind.CALENDAR,
            "违章提醒" to LiveSourceIconKind.ALERT,
            "提示提醒" to LiveSourceIconKind.ALERT,
            "疫情提醒" to LiveSourceIconKind.HEALTH,
            "内容咨询" to LiveSourceIconKind.MESSAGE,
            "无线网络" to LiveSourceIconKind.WIFI,
            "快捷工具" to LiveSourceIconKind.TOOLS,
            "系统工具" to LiveSourceIconKind.TOOLS,
            "桌面小组件" to LiveSourceIconKind.WIDGET,
            "图片处理" to LiveSourceIconKind.IMAGE,
            "事件服务" to LiveSourceIconKind.BELL,
            "车辆提醒" to LiveSourceIconKind.CAR,
            "其他" to LiveSourceIconKind.OTHER,
            "unknown-domain" to LiveSourceIconKind.OTHER,
        )
        for ((group, kind) in expected) {
            assertEquals("group=$group", kind, LiveSourceModel.iconForGroup(group))
        }
    }
}
