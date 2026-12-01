package io.github.watchlink.live;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Pure input recognition; no OEM field names or protocol values are inferred here. */
public final class NavigationText {
    private static final Set<String> MAPS = Set.of("com.autonavi.minimap", "com.baidu.baidumap",
            "com.tencent.map", "com.google.android.apps.maps");
    private static final Pattern SCENE = Pattern.compile("(?:^|[^a-z])(?:navigation|navi|route_guidance|turn_by_turn)(?:$|[^a-z])", Pattern.CASE_INSENSITIVE);
    private static final Pattern ACTION = Pattern.compile("到达目的地|即将到达|重新规划|左转|右转|直行|掉头|环岛|驶入|驶出|进入|靠左|靠右|偏航|出口|匝道|turn left|turn right|straight|u-turn|destination", Pattern.CASE_INSENSITIVE);
    private static final Pattern ROAD = Pattern.compile("路|街|大道|高速|立交|隧道|桥|目的地|road|street|avenue|destination", Pattern.CASE_INSENSITIVE);
    private static final Pattern NOISE = Pattern.compile("正在后台运行|正在使用位置|位置共享|足迹记录|领券|优惠|签到|background running|location sharing", Pattern.CASE_INSENSITIVE);
    // Chinese words can immediately precede a distance (e.g. 前方150米).
    static final Pattern METERS = Pattern.compile("(?<![A-Za-z\\d.])([0-9]+(?:\\.[0-9]+)?)\\s*(公里|千米|km|米|m)(?![a-zA-Z])", Pattern.CASE_INSENSITIVE);

    public static boolean isMapPackage(String pkg) {
        return pkg != null && MAPS.contains(pkg.trim().toLowerCase(Locale.ROOT));
    }

    public static boolean isNoise(String text) { return NOISE.matcher(text).find(); }

    public static boolean matches(String scene, String pkg, String text) {
        if (isNoise(text)) return false;
        return SCENE.matcher(scene).find() || (isMapPackage(pkg) && ACTION.matcher(text).find()
                && (METERS.matcher(text).find() || ROAD.matcher(text).find()));
    }

    public static String capsule(String title, String text) {
        String all = title + " " + text;
        var action = ACTION.matcher(all);
        var distance = METERS.matcher(all);
        if (!action.find()) return WatchLiveTextFormatter.fitWithEllipsis(title.isBlank() ? text : title, WatchLiveTextFormatter.MAX_WATCH_HALF_CELLS);
        String direction = switch (action.group().toLowerCase(Locale.ROOT)) {
            case "turn left" -> "左转";
            case "turn right" -> "右转";
            case "straight" -> "直行";
            case "u-turn" -> "掉头";
            default -> action.group();
        };
        String core = direction;
        int tailStart = action.end();
        if (distance.find()) {
            core = distance.group().replaceAll("\\s+", "") + " " + direction;
            tailStart = Math.max(tailStart, distance.end());
        }
        // Distance + action always has first claim on the ten-cell budget.
        String tail = all.substring(tailStart).trim().replaceFirst("^(?:后|进入|驶入|onto |into )", "").trim();
        int budget = WatchLiveTextFormatter.MAX_WATCH_HALF_CELLS;
        if (WatchLiveTextFormatter.halfCells(core) + 3 > budget) {
            return WatchLiveTextFormatter.fitWithEllipsis(core, budget);
        }
        return WatchLiveTextFormatter.fitWithEllipsis(core + (tail.isEmpty() ? "" : " " + tail), budget);
    }

    private NavigationText() {}
}
