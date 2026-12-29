package io.github.watchlink.ui

import io.github.watchlink.live.CatalogSnapshot
import io.github.watchlink.live.LiveIconWire
import io.github.watchlink.live.SourceGate
import io.github.watchlink.live.UpkArchive
import java.text.Collator
import java.util.Locale

/** Sync-range choice shown on the "来源应用" page. */
internal enum class LiveSourceScope(val title: String, val summary: String) {
    ALL("全部应用", "除单独关闭的来源外，其余来源都同步到手表"),
    SELECTED("仅选中应用", "只同步单独开启的来源；尚未设置的来源默认不同步"),
}

internal data class LiveAppInfo(val label: String)

internal fun interface LiveAppResolver {
    /** Application label for a package, or null when it is not installed / cannot be resolved. */
    fun resolve(pkg: String): LiveAppInfo?
}

/**
 * Local glyph kind shown at the start of a source row. The default icon is a built-in stroked
 * vector bound to the row's official business domain (zero transfer cost); the official upk icon
 * is fetched only on demand when the row is opened.
 */
internal enum class LiveSourceIconKind {
    PACKAGE, CAR, TRANSIT, TRAFFIC, BOLT, CARD, MEDIA, GAME, WEATHER, CALENDAR,
    ALERT, HEALTH, MESSAGE, WIFI, TOOLS, WIDGET, IMAGE, BELL, OTHER, UNKNOWN, PENDING,
}

/** One switch row. A null gateKey is an informational row that cannot be toggled. */
internal data class LiveSourceRow(
    val gateKey: String?,
    val title: String,
    val subtitle: String,
    val checked: Boolean,
    val gate: SourceGate,
    val icon: LiveSourceIconKind = LiveSourceIconKind.OTHER,
    /** First official card for this row; the official icon is requested on demand for this id. */
    val officialSid: String? = null,
)

internal data class LiveSourceSection(
    val title: String,
    val rows: List<LiveSourceRow>,
)

internal data class LiveSourceList(
    val sections: List<LiveSourceSection>,
    val hiddenFiltered: Int,
)

/** One in-flight official icon request; the controller serialises them so responses cannot race. */
internal data class LiveIconRequest(val sid: String, val req: String)

/** UI-side view of the shared snapshot and per-source gate preferences. */
internal data class LiveSourcesState(
    val snapshotJson: String? = null,
    val gates: Map<String, SourceGate> = emptyMap(),
    val defaultGate: SourceGate = SourceGate.UNSET,
    val pending: Map<String, SourceGate> = emptyMap(),
    val savingScope: Boolean = false,
    val loaded: Boolean = false,
    /** sid -> base64 official icon payload received from UMS, validated by LiveIconWire. */
    val officialIcons: Map<String, String> = emptyMap(),
    val iconTask: LiveIconRequest? = null,
    val iconQueue: List<String> = emptyList(),
    val iconFailed: Set<String> = emptySet(),
) {
    fun acceptIconResponse(raw: String): LiveSourcesState {
        val task = iconTask ?: return this
        val reply = LiveIconWire.decodeResponse(raw) ?: return this
        if (task.req != reply.req() || task.sid != reply.sid()) return this
        return if (reply.ok()) {
            copy(officialIcons = officialIcons + (task.sid to reply.data()), iconTask = null)
        } else {
            copy(iconTask = null, iconFailed = iconFailed + task.sid)
        }
    }

    fun withoutFrames() = copy(
        snapshotJson = null, loaded = false, iconTask = null, iconQueue = emptyList(),
        officialIcons = emptyMap(), iconFailed = emptySet(),
    )

    val scope: LiveSourceScope
        get() = if (defaultGate == SourceGate.OFF) LiveSourceScope.SELECTED else LiveSourceScope.ALL

    /** Gates including optimistic switch values still being written. */
    fun effectiveGates(): Map<String, SourceGate> {
        if (pending.isEmpty()) return gates
        val merged = LinkedHashMap(gates)
        for ((gateKey, gate) in pending) {
            if (gate == SourceGate.UNSET) merged.remove(gateKey) else merged[gateKey] = gate
        }
        return merged
    }
}

/**
 * Pure projection of the runtime catalog snapshot + gate preferences into the source list:
 * apps aggregated by package and grouped by their primary official business domain, plus
 * unknown-ownership entries (fallback `key:` gates) and not-yet-learned catalog cards.
 * No Android dependencies so JVM tests can drive every branch.
 */
internal object LiveSourceModel {
    private const val FALLBACK_GROUP = "其他"
    private const val UNKNOWN_SECTION = "未识别来源"
    private const val PENDING_SECTION = "待学习卡片"

    private val INTERNAL_PACKAGES = setOf(
        "com.oplus.pantanal.ums",
        "com.oplus.exsystemservice",
        "com.oplus.sceneservice",
        "com.oplus.cardservice",
        "com.oplus.systemui",
        "android",
    )
    private val INTERNAL_PREFIXES = listOf(
        "com.oplus.pantanal.",
        "com.oplus.exsystem",
        "com.oplus.sceneservice",
    )

    /** Closed translation dictionary for official `intent.domain` values; unknown/generic domains use the fallback group. */
    private val DOMAIN_GROUPS: Map<String, String> = linkedMapOf(
        "takeout" to "外卖",
        "delivery" to "快递配送",
        "ridehailing" to "打车出行",
        "travel" to "出行服务",
        "travel_service" to "出行服务",
        "departure_reminder" to "出行服务",
        "train" to "出行服务",
        "flight" to "出行服务",
        "metro" to "出行服务",
        "publictransit" to "出行服务",
        "traffic_light" to "红绿灯提醒",
        "traffic_light_reminder" to "红绿灯提醒",
        "video" to "影音娱乐",
        "game" to "游戏",
        "weather" to "天气",
        "attendance_reminder" to "考勤打卡",
        "violation_reminder" to "违章提醒",
        "new_energy_charging" to "充电服务",
        "caralert" to "车辆提醒",
        "wallet_nfc_card_swipe" to "刷卡出行",
        "contentconsult" to "内容咨询",
        "event_services" to "事件服务",
        "open_wlan" to "无线网络",
        "close_torch" to "快捷工具",
        "calendar" to "日历日程",
        "gallery_ai_retouch" to "图片处理",
        "epidemic" to "疫情提醒",
        "tips" to "提示提醒",
        "system" to "系统工具",
        "system_tools" to "系统工具",
        "widget" to "桌面小组件",
    )
    private val GROUP_ORDER: List<String> = DOMAIN_GROUPS.values.distinct() + FALLBACK_GROUP
    private val GROUP_INDEX: Map<String, Int> = GROUP_ORDER.withIndex().associate { it.value to it.index }

    private class AppEntry(val pkg: String) {
        val cardNames = LinkedHashSet<String>()
        val domains = LinkedHashMap<String, Int>()
        private val groupSids = LinkedHashMap<String, String>()
        private var firstSid: String? = null

        fun addCard(sid: String, card: UpkArchive.Card) {
            if (firstSid == null) firstSid = sid
            val trimmed = card.name()?.trim().orEmpty()
            if (trimmed.isNotEmpty()) cardNames.add(trimmed)
            for (domain in card.domains()) {
                val key = domain?.trim()?.lowercase(Locale.US).orEmpty()
                if (key.isEmpty()) continue
                domains[key] = (domains[key] ?: 0) + 1
                val group = DOMAIN_GROUPS[key] ?: continue
                if (group !in groupSids) groupSids[group] = sid
            }
        }

        /** First card matching the row's primary group, so the official icon matches its glyph. */
        fun officialSidFor(group: String): String? = groupSids[group] ?: firstSid
    }

    fun build(
        snapshotJson: String?,
        gates: Map<String, SourceGate>,
        defaultGate: SourceGate,
        resolver: LiveAppResolver,
        query: String = "",
        showAll: Boolean = false,
    ): LiveSourceList {
        val decoded = CatalogSnapshot.decode(snapshotJson)
        val catalog = decoded.catalog()
        val sources = decoded.sources()
        val minted = gates.filterValues { it != SourceGate.UNSET }
        val needle = query.trim().lowercase(Locale.US)
        val collator = Collator.getInstance(Locale.CHINA)

        val apps = LinkedHashMap<String, AppEntry>()
        val ownedSids = HashSet<String>()
        for ((sid, source) in sources) {
            val pkg = source.pkg()?.trim()?.lowercase(Locale.US).orEmpty()
            if (pkg.isEmpty()) continue
            ownedSids.add(sid)
            val entry = apps.getOrPut(pkg) { AppEntry(pkg) }
            val card = catalog[sid] ?: continue
            entry.addCard(sid, card)
        }

        var hiddenFiltered = 0
        val observedRows = ArrayList<LiveSourceRow>()
        val observedKeys = HashSet<String>()
        for (obs in decoded.observed()) {
            val key = obs.key()?.trim().orEmpty()
            if (key.isEmpty() || !observedKeys.add(key)) continue
            val gate = minted[key] ?: SourceGate.UNSET
            observedRows.add(
                LiveSourceRow(
                    gateKey = key,
                    title = obs.title()?.trim()?.takeIf { it.isNotEmpty() } ?: unknownTitle(key),
                    subtitle = "未识别来源 · 无法归属到具体应用",
                    checked = isChecked(gate, defaultGate),
                    gate = gate,
                    icon = LiveSourceIconKind.UNKNOWN,
                ),
            )
        }

        // Gates kept only in preferences (the source vanished from the snapshot): keep them
        // reachable so an explicit OFF can always be undone.
        for ((gateKey, gate) in minted) {
            if (gateKey.startsWith("key:")) {
                if (observedKeys.add(gateKey)) {
                    observedRows.add(
                        LiveSourceRow(
                            gateKey = gateKey,
                            title = unknownTitle(gateKey),
                            subtitle = "未识别来源 · 已单独设置",
                            checked = isChecked(gate, defaultGate),
                            gate = gate,
                            icon = LiveSourceIconKind.UNKNOWN,
                        ),
                    )
                }
            } else if (gateKey.startsWith("pkg:")) {
                val pkg = gateKey.removePrefix("pkg:").trim().lowercase(Locale.US)
                if (pkg.isNotEmpty() && pkg !in apps) apps[pkg] = AppEntry(pkg)
            }
        }

        val appRowsByGroup = LinkedHashMap<String, MutableList<LiveSourceRow>>()
        for (entry in apps.values) {
            val gateKey = "pkg:${entry.pkg}"
            val gate = minted[gateKey] ?: SourceGate.UNSET
            val info = resolver.resolve(entry.pkg)
            val internal = isInternalPackage(entry.pkg) || info == null
            val names = entry.cardNames.toList()
            if (internal && !showAll && gate == SourceGate.UNSET) {
                hiddenFiltered++
                continue
            }
            val group = primaryGroup(entry.domains)
            val row = LiveSourceRow(
                gateKey = gateKey,
                title = info?.label?.trim()?.takeIf { it.isNotEmpty() } ?: entry.pkg,
                subtitle = buildString {
                    append(if (names.isEmpty()) "未关联官方卡片" else "涉及官方卡：${names.joinToString("、")}")
                    if (internal) append(" · 系统内部或无法解析")
                },
                checked = isChecked(gate, defaultGate),
                gate = gate,
                icon = iconForGroup(group),
                officialSid = entry.officialSidFor(group),
            )
            if (!matches(needle, row, entry.pkg, names)) continue
            appRowsByGroup.getOrPut(group) { ArrayList() }.add(row)
        }

        val pendingRows = ArrayList<LiveSourceRow>()
        for ((sid, card) in catalog) {
            if (sid in ownedSids) continue
            val title = card.name()?.trim()?.takeIf { it.isNotEmpty() } ?: sid
            val row = LiveSourceRow(
                gateKey = null,
                title = title,
                subtitle = "官方卡片 · 待学习归属，暂不支持单独关闭",
                checked = false,
                gate = SourceGate.UNSET,
                icon = LiveSourceIconKind.PENDING,
                officialSid = sid,
            )
            if (!showAll) {
                hiddenFiltered++
                continue
            }
            if (matches(needle, row, sid, listOf(title))) pendingRows.add(row)
        }

        val sections = ArrayList<LiveSourceSection>()
        for (group in GROUP_ORDER) {
            val rows = appRowsByGroup[group] ?: continue
            rows.sortWith(compareBy(collator) { it.title })
            sections.add(LiveSourceSection(group, rows))
        }
        val visibleObserved = observedRows.filter { matches(needle, it, it.gateKey.orEmpty(), emptyList()) }
        if (visibleObserved.isNotEmpty()) {
            sections.add(LiveSourceSection(UNKNOWN_SECTION, visibleObserved))
        }
        if (pendingRows.isNotEmpty()) {
            pendingRows.sortWith(compareBy(collator) { it.title })
            sections.add(LiveSourceSection(PENDING_SECTION, pendingRows))
        }
        return LiveSourceList(sections = sections, hiddenFiltered = hiddenFiltered)
    }

    /** Local vector glyph for one official business-domain group (see DOMAIN_GROUPS). */
    internal fun iconForGroup(group: String): LiveSourceIconKind = when (group) {
        "外卖", "快递配送" -> LiveSourceIconKind.PACKAGE
        "打车出行", "车辆提醒" -> LiveSourceIconKind.CAR
        "出行服务" -> LiveSourceIconKind.TRANSIT
        "红绿灯提醒" -> LiveSourceIconKind.TRAFFIC
        "充电服务" -> LiveSourceIconKind.BOLT
        "刷卡出行" -> LiveSourceIconKind.CARD
        "影音娱乐" -> LiveSourceIconKind.MEDIA
        "游戏" -> LiveSourceIconKind.GAME
        "天气" -> LiveSourceIconKind.WEATHER
        "考勤打卡", "日历日程" -> LiveSourceIconKind.CALENDAR
        "违章提醒", "提示提醒" -> LiveSourceIconKind.ALERT
        "疫情提醒" -> LiveSourceIconKind.HEALTH
        "内容咨询" -> LiveSourceIconKind.MESSAGE
        "无线网络" -> LiveSourceIconKind.WIFI
        "快捷工具", "系统工具" -> LiveSourceIconKind.TOOLS
        "桌面小组件" -> LiveSourceIconKind.WIDGET
        "图片处理" -> LiveSourceIconKind.IMAGE
        "事件服务" -> LiveSourceIconKind.BELL
        else -> LiveSourceIconKind.OTHER
    }

    private fun isChecked(gate: SourceGate, defaultGate: SourceGate): Boolean = when (gate) {
        SourceGate.ON -> true
        SourceGate.OFF -> false
        else -> defaultGate != SourceGate.OFF
    }

    private fun isInternalPackage(pkg: String): Boolean =
        pkg in INTERNAL_PACKAGES || INTERNAL_PREFIXES.any { pkg.startsWith(it) }

    private fun primaryGroup(domains: Map<String, Int>): String {
        var best = FALLBACK_GROUP
        var bestCount = 0
        var bestRank = Int.MAX_VALUE
        for ((domain, count) in domains) {
            val group = DOMAIN_GROUPS[domain] ?: continue
            val rank = GROUP_INDEX[group] ?: Int.MAX_VALUE
            if (count > bestCount || (count == bestCount && rank < bestRank)) {
                best = group
                bestCount = count
                bestRank = rank
            }
        }
        return best
    }

    private fun unknownTitle(gateKey: String): String =
        gateKey.removePrefix("key:").ifBlank { gateKey }

    private fun matches(needle: String, row: LiveSourceRow, pkg: String, names: List<String>): Boolean {
        if (needle.isEmpty()) return true
        if (row.title.lowercase(Locale.US).contains(needle)) return true
        if (pkg.lowercase(Locale.US).contains(needle)) return true
        if (row.gateKey?.lowercase(Locale.US)?.contains(needle) == true) return true
        if (row.subtitle.lowercase(Locale.US).contains(needle)) return true
        return names.any { it.lowercase(Locale.US).contains(needle) }
    }
}
