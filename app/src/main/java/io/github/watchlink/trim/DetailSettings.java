package io.github.watchlink.trim;

import io.github.watchlink.setup.HealthTrimConfig;

/**
 * Indicator detail-page rules (sleep / heart / mood / oxygen / weight). Backed by WatchLink
 * RemotePreferences: a rule hides content only after the user enables the matching group.
 */
final class DetailSettings {
    enum Rule {
        HOME_RING_BUTTONS("三环右侧按钮"),
        RINGS_CHALLENGE("三环挑战"),
        RINGS_MOVE("动一动点亮三环"),
        SLEEP_TAB("顶部分析与音乐切换栏"),
        SLEEP_ACTIONS("记录与午休操作栏"),
        SLEEP_TYPE("睡眠类型卡片"),
        SLEEP_RECOMMENDED("今日推荐"),
        SLEEP_RESEARCH("健康研究"),
        SLEEP_AUDIO_ROW("声景与小憩入口"),
        SLEEP_NEW_RELEASES("最新上线"),
        SLEEP_PERSONAL_MUSIC("助眠音乐与白噪音"),
        HEART_GUIDE("心脏健康指南"),
        HEART_BREATH("调息舒压护心"),
        HEART_GUARD("远程守护家人"),
        HEART_RESEARCH("健康研究"),
        HEART_OTHER("其他推广卡片"),
        MOOD_TAIL("正念冥想及下方卡片"),
        MOOD_RESEARCH("创新研究"),
        OXYGEN_KNOWLEDGE("血氧小知识"),
        OXYGEN_RESEARCH("健康研究"),
        TEMP_RESEARCH("体温健康研究"),
        WEIGHT_TAIL("今日食谱及下方卡片");

        final String label;

        Rule(String label) {
            this.label = label;
        }
    }

    private volatile HealthTrimConfig config = HealthTrimConfig.DEFAULT;

    void update(HealthTrimConfig next) {
        config = next == null ? HealthTrimConfig.DEFAULT : next;
    }

    boolean hides(Rule rule) {
        return rule != null && config.hidesDetail(rule.name());
    }
}
