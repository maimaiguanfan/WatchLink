package io.github.watchlink.setup;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Full per-item Huawei Health UI-trim option catalog, ported from WristKit's trim page list.
 * Each item stores one boolean RemotePreferences key {@code health_trim_item.<ruleKey>};
 * the six quick group switches stay as presets underneath these individual overrides.
 */
public final class HealthTrimCatalog {
    public enum Kind { LAYOUT, SPORT, DETAIL }

    public static final class Item {
        public final String key;
        public final String label;
        public final Kind kind;
        public final String legacyKey;
        public final String subgroup;
        public final String[] extraKeys;

        Item(String key, String label, Kind kind, String legacyKey, String subgroup, String[] extraKeys) {
            this.key = key;
            this.label = label;
            this.kind = kind;
            this.legacyKey = legacyKey;
            this.subgroup = subgroup;
            this.extraKeys = extraKeys;
        }
    }

    public static final class Section {
        public final String id;
        public final String page;
        public final String title;
        public final List<Item> items;

        Section(String id, String page, String title, List<Item> items) {
            this.id = id;
            this.page = page;
            this.title = title;
            this.items = List.copyOf(items);
        }
    }

    public static final String PAGE_HOME = "home";
    public static final String PAGE_SPORT = "sport";
    public static final String PAGE_DEVICE = "device";
    public static final String PAGE_MINE = "mine";
    public static final String PAGE_BOTTOM = "bottom";

    private static final List<Section> SECTIONS;
    private static final Map<String, Kind> BY_KEY;
    private static final List<String> PAGES = List.of(PAGE_HOME, PAGE_SPORT, PAGE_DEVICE, PAGE_MINE, PAGE_BOTTOM);

    static {
        List<Section> sections = new ArrayList<>();
        List<Item> home_0 = new ArrayList<>();
        home_0.add(new Item("hide.health.search", "右上角搜索", Kind.LAYOUT, null, null, null));
        home_0.add(new Item("hide.health.quick_entries", "快捷入口", Kind.LAYOUT, null, null, null));
        home_0.add(new Item("hide.health.edit_cards", "底部编辑卡片按钮", Kind.LAYOUT, null, null, null));
        home_0.add(new Item("hide.health.activity_rings", "活动三环卡片", Kind.LAYOUT, null, null, null));
        home_0.add(new Item("HOME_RING_BUTTONS", "三环右侧按钮", Kind.DETAIL, null, "活动三环卡片", null));
        home_0.add(new Item("RINGS_CHALLENGE", "三环挑战", Kind.DETAIL, null, "活动三环卡片", null));
        home_0.add(new Item("RINGS_MOVE", "动一动点亮三环", Kind.DETAIL, null, "活动三环卡片", null));
        sections.add(new Section("home-0", "home", "顶部与看板（开启即隐藏）", home_0));
        List<Item> home_1 = new ArrayList<>();
        home_1.add(new Item("hide.health.today_recommendation", "今日推荐", Kind.LAYOUT, null, "首页推荐与资讯", null));
        home_1.add(new Item("hide.health.insights", "健康洞察", Kind.LAYOUT, null, "首页推荐与资讯", null));
        home_1.add(new Item("hide.health.headlines", "健康头条", Kind.LAYOUT, null, "首页推荐与资讯", null));
        home_1.add(new Item("hide.health.tips", "提示卡", Kind.LAYOUT, null, "首页推荐与资讯", null));
        home_1.add(new Item("hide.health.promotion", "穿插推广卡", Kind.LAYOUT, null, "首页推荐与资讯", null));
        sections.add(new Section("home-1", "home", "推荐与资讯", home_1));
        List<Item> home_2 = new ArrayList<>();
        home_2.add(new Item("SLEEP_TAB", "分析与音乐切换栏", Kind.DETAIL, null, "睡眠", null));
        home_2.add(new Item("SLEEP_ACTIONS", "记录与午休操作栏", Kind.DETAIL, null, "睡眠", null));
        home_2.add(new Item("SLEEP_TYPE", "睡眠类型卡片", Kind.DETAIL, null, "睡眠", null));
        home_2.add(new Item("SLEEP_RECOMMENDED", "今日推荐", Kind.DETAIL, null, "睡眠", null));
        home_2.add(new Item("SLEEP_AUDIO_ROW", "声景与小憩入口", Kind.DETAIL, null, "睡眠", null));
        home_2.add(new Item("SLEEP_NEW_RELEASES", "最新上线", Kind.DETAIL, null, "睡眠", null));
        home_2.add(new Item("SLEEP_PERSONAL_MUSIC", "助眠音乐与白噪音", Kind.DETAIL, null, "睡眠", null));
        home_2.add(new Item("HEART_GUIDE", "心脏健康指南", Kind.DETAIL, null, "心脏健康", null));
        home_2.add(new Item("HEART_BREATH", "调息舒压护心", Kind.DETAIL, null, "心脏健康", null));
        home_2.add(new Item("HEART_GUARD", "远程守护家人", Kind.DETAIL, null, "心脏健康", null));
        home_2.add(new Item("HEART_OTHER", "其他推广卡", Kind.DETAIL, null, "心脏健康", null));
        home_2.add(new Item("MOOD_TAIL", "情绪健康：正念冥想及下方卡片", Kind.DETAIL, null, null, null));
        home_2.add(new Item("OXYGEN_KNOWLEDGE", "血氧：血氧小知识", Kind.DETAIL, null, null, null));
        home_2.add(new Item("WEIGHT_TAIL", "体重：今日食谱及下方卡片", Kind.DETAIL, null, null, null));
        home_2.add(new Item("SLEEP_RESEARCH", "睡眠健康研究", Kind.DETAIL, null, "健康研究入口", null));
        home_2.add(new Item("HEART_RESEARCH", "心脏健康研究", Kind.DETAIL, null, "健康研究入口", null));
        home_2.add(new Item("MOOD_RESEARCH", "情绪创新研究", Kind.DETAIL, null, "健康研究入口", null));
        home_2.add(new Item("OXYGEN_RESEARCH", "血氧健康研究", Kind.DETAIL, null, "健康研究入口", null));
        home_2.add(new Item("TEMP_RESEARCH", "体温健康研究", Kind.DETAIL, null, "健康研究入口", null));
        sections.add(new Section("home-2", "home", "指标内页", home_2));
        List<Item> sport_top = new ArrayList<>();
        sport_top.add(new Item("hide.sport.category_bar", "分类切换栏", Kind.LAYOUT, null, "运动页顶栏", null));
        sport_top.add(new Item("hide.sport.search", "搜索框", Kind.LAYOUT, null, "运动页顶栏", null));
        sport_top.add(new Item("hide.sport.more_menu", "更多菜单", Kind.LAYOUT, null, "运动页顶栏", null));
        sections.add(new Section("sport-top", "sport", "顶部栏（开启即隐藏）", sport_top));
        List<Item> sport_258 = new ArrayList<>();
        sport_258.add(new Item("tab/258", "隐藏「户外跑步」分类标签", Kind.SPORT, null, null, null));
        sport_258.add(new Item("258/fixed/hide.sport.banner", "跑量挑战横幅", Kind.SPORT, null, null, null));
        sport_258.add(new Item("258/fixed/hide.sport.run.summary", "累计跑步主卡", Kind.SPORT, "hide.sport.run.summary", null, null));
        sport_258.add(new Item("258/fixed/hide.sport.run.route", "路线", Kind.SPORT, "hide.sport.run.route", "累计跑步主卡", null));
        sport_258.add(new Item("258/fixed/goal", "设置目标", Kind.SPORT, null, "累计跑步主卡", null));
        sport_258.add(new Item("258/fixed/hide.sport.run.warmup", "热身", Kind.SPORT, "hide.sport.run.warmup", "累计跑步主卡", null));
        sport_258.add(new Item("258/fixed/hide.sport.run.begin", "开始", Kind.SPORT, "hide.sport.run.begin", "累计跑步主卡", null));
        sport_258.add(new Item("258/fixed/hide.sport.run.music", "音乐跑", Kind.SPORT, "hide.sport.run.music", "累计跑步主卡", null));
        sport_258.add(new Item("258/fixed/hide.sport.run.training", "跑步必练", Kind.SPORT, "hide.sport.run.training", null, null));
        sport_258.add(new Item("258/fixed/hide.sport.quick_entries", "快捷入口", Kind.SPORT, null, null, null));
        sport_258.add(new Item("258/fixed/all_running", "全部跑步课", Kind.SPORT, null, "快捷入口", null));
        sport_258.add(new Item("258/fixed/running_stretch", "跑步拉伸", Kind.SPORT, null, "快捷入口", null));
        sport_258.add(new Item("258/fixed/smart_training", "智能训练", Kind.SPORT, null, "快捷入口", null));
        sport_258.add(new Item("258/fixed/running_burn", "跑步燃脂", Kind.SPORT, null, "快捷入口", null));
        sport_258.add(new Item("258/fixed/injury_prevention", "损伤防护", Kind.SPORT, null, "快捷入口", null));
        sport_258.add(new Item("258/fixed/tail.hot_plans", "热门跑步计划及以下卡片", Kind.SPORT, null, null, null));
        sections.add(new Section("sport-258", "sport", "户外跑步", sport_258));
        List<Item> sport_264 = new ArrayList<>();
        sport_264.add(new Item("tab/264", "隐藏「室内跑步」分类标签", Kind.SPORT, null, null, null));
        sport_264.add(new Item("264/fixed/hide.sport.banner", "跑量挑战横幅", Kind.SPORT, null, null, null));
        sport_264.add(new Item("264/fixed/hide.sport.run.summary", "累计跑步主卡", Kind.SPORT, null, null, null));
        sport_264.add(new Item("264/fixed/goal", "设置目标", Kind.SPORT, null, "累计跑步主卡", null));
        sport_264.add(new Item("264/fixed/hide.sport.run.warmup", "热身", Kind.SPORT, null, "累计跑步主卡", null));
        sport_264.add(new Item("264/fixed/hide.sport.run.begin", "开始", Kind.SPORT, null, "累计跑步主卡", null));
        sport_264.add(new Item("264/fixed/tail.indoor_training", "跑者室内训练及以下卡片", Kind.SPORT, null, null, null));
        sections.add(new Section("sport-264", "sport", "室内跑步", sport_264));
        List<Item> sport_257 = new ArrayList<>();
        sport_257.add(new Item("tab/257", "隐藏「步行」分类标签", Kind.SPORT, null, null, null));
        sport_257.add(new Item("257/fixed/hide.sport.banner", "月度健走横幅", Kind.SPORT, null, null, null));
        sport_257.add(new Item("257/fixed/hide.sport.run.summary", "累计步行主卡", Kind.SPORT, null, null, null));
        sport_257.add(new Item("257/fixed/goal", "设置目标", Kind.SPORT, null, "累计步行主卡", null));
        sport_257.add(new Item("257/fixed/hide.sport.run.warmup", "热身", Kind.SPORT, null, "累计步行主卡", null));
        sport_257.add(new Item("257/fixed/hide.sport.run.begin", "开始", Kind.SPORT, null, "累计步行主卡", null));
        sport_257.add(new Item("257/fixed/tail.recommended", "推荐好课及以下卡片", Kind.SPORT, null, null, null));
        sport_257.add(new Item("257/fixed/warmup_stretch", "热身拉伸专区", Kind.SPORT, null, "推荐好课及以下卡片", null));
        sections.add(new Section("sport-257", "sport", "步行", sport_257));
        List<Item> sport_259 = new ArrayList<>();
        sport_259.add(new Item("tab/259", "隐藏「骑行」分类标签", Kind.SPORT, null, null, null));
        sport_259.add(new Item("259/fixed/hide.sport.banner", "活动横幅", Kind.SPORT, null, null, null));
        sport_259.add(new Item("259/fixed/hide.sport.run.summary", "累计骑行主卡", Kind.SPORT, null, null, null));
        sport_259.add(new Item("259/fixed/hide.sport.run.route", "路线", Kind.SPORT, null, "累计骑行主卡", null));
        sport_259.add(new Item("259/fixed/goal", "设置目标", Kind.SPORT, null, "累计骑行主卡", null));
        sport_259.add(new Item("259/fixed/hide.sport.run.warmup", "热身", Kind.SPORT, null, "累计骑行主卡", null));
        sport_259.add(new Item("259/fixed/hide.sport.run.begin", "开始", Kind.SPORT, null, "累计骑行主卡", null));
        sport_259.add(new Item("259/fixed/tail.cycling_essentials", "骑行必备及以下卡片", Kind.SPORT, null, null, null));
        sport_259.add(new Item("259/fixed/cycling_essentials", "骑行必备", Kind.SPORT, null, "骑行必备及以下卡片", null));
        sport_259.add(new Item("259/fixed/advanced", "进阶专区", Kind.SPORT, null, "骑行必备及以下卡片", null));
        sections.add(new Section("sport-259", "sport", "骑行", sport_259));
        List<Item> sport_500001 = new ArrayList<>();
        sport_500001.add(new Item("tab/500001", "隐藏「推荐」分类标签", Kind.SPORT, null, null, null));
        sport_500001.add(new Item("500001/fixed/hide.sport.banner", "活动横幅", Kind.SPORT, "hide.sport.banner", null, null));
        sport_500001.add(new Item("500001/fixed/hide.sport.quick_entries", "快捷入口", Kind.SPORT, "hide.sport.quick_entries", null, null));
        sport_500001.add(new Item("500001/fixed/hide.sport.entry.golf", "高尔夫课", Kind.SPORT, "hide.sport.entry.golf", "快捷入口", null));
        sport_500001.add(new Item("500001/fixed/aerobic_rope", "有氧跳绳", Kind.SPORT, null, "快捷入口", null));
        sport_500001.add(new Item("500001/fixed/fitness_test", "达标自测", Kind.SPORT, null, "快捷入口", null));
        sport_500001.add(new Item("500001/fixed/hide.sport.entry.walk_run", "跑步健走", Kind.SPORT, "hide.sport.entry.walk_run", "快捷入口", null));
        sport_500001.add(new Item("500001/fixed/hide.sport.entry.traditional", "古法养生", Kind.SPORT, "hide.sport.entry.traditional", "快捷入口", null));
        sport_500001.add(new Item("500001/fixed/hide.sport.entry.muscle", "增肌塑形", Kind.SPORT, "hide.sport.entry.muscle", "快捷入口", null));
        sport_500001.add(new Item("500001/fixed/fat_burning", "燃脂瘦身", Kind.SPORT, null, "快捷入口", null));
        sport_500001.add(new Item("500001/fixed/hide.sport.entry.master_yoga", "大师瑜伽", Kind.SPORT, "hide.sport.entry.master_yoga", "快捷入口", null));
        sport_500001.add(new Item("500001/fixed/hide.sport.entry.dance", "热汗舞蹈", Kind.SPORT, "hide.sport.entry.dance", "快捷入口", null));
        sport_500001.add(new Item("500001/fixed/hide.sport.entry.muay_thai", "泰拳搏击", Kind.SPORT, "hide.sport.entry.muay_thai", "快捷入口", null));
        sport_500001.add(new Item("500001/fixed/hide.sport.entry.pilates", "普拉提课", Kind.SPORT, "hide.sport.entry.pilates", "快捷入口", null));
        sport_500001.add(new Item("500001/fixed/hide.sport.entry.stretch", "拉伸放松", Kind.SPORT, "hide.sport.entry.stretch", "快捷入口", null));
        sport_500001.add(new Item("500001/fixed/hide.sport.entry.cycling", "骑行课程", Kind.SPORT, "hide.sport.entry.cycling", "快捷入口", null));
        sport_500001.add(new Item("500001/fixed/hide.sport.entry.blue_star", "蓝星环游", Kind.SPORT, "hide.sport.entry.blue_star", "快捷入口", null));
        sport_500001.add(new Item("500001/fixed/hide.sport.entry.run_power", "跑力提升", Kind.SPORT, "hide.sport.entry.run_power", "快捷入口", null));
        sport_500001.add(new Item("500001/fixed/hide.sport.latest", "最新上线", Kind.SPORT, "hide.sport.latest", null, null));
        sport_500001.add(new Item("500001/fixed/hide.sport.today", "今日动一动", Kind.SPORT, "hide.sport.today", null, null));
        sport_500001.add(new Item("500001/fixed/hide.sport.more_courses", "更多好课", Kind.SPORT, "hide.sport.more_courses", null, null));
        sport_500001.add(new Item("500001/fixed/hide.sport.coaches", "明星教练", Kind.SPORT, "hide.sport.coaches", null, null));
        sections.add(new Section("sport-500001", "sport", "推荐", sport_500001));
        List<Item> sport_2 = new ArrayList<>();
        sport_2.add(new Item("tab/2", "隐藏「计划」分类标签", Kind.SPORT, null, null, null));
        sport_2.add(new Item("2/fixed/hide.sport.plan.cards", "计划卡片", Kind.SPORT, "hide.sport.plan.cards", null, null));
        sport_2.add(new Item("2/fixed/hide.sport.plan.weight", "智能体重管理", Kind.SPORT, "hide.sport.plan.weight", "计划卡片", null));
        sport_2.add(new Item("2/fixed/hide.sport.plan.training", "智能训练计划", Kind.SPORT, "hide.sport.plan.training", "计划卡片", null));
        sections.add(new Section("sport-2", "sport", "计划", sport_2));
        List<Item> sport_137 = new ArrayList<>();
        sport_137.add(new Item("tab/137", "隐藏「瑜伽」分类标签", Kind.SPORT, null, null, null));
        sport_137.add(new Item("137/fixed/my_yoga", "我的瑜伽课程", Kind.SPORT, null, null, null));
        sport_137.add(new Item("137/fixed/choose_course", "去选课按钮", Kind.SPORT, null, "我的瑜伽课程", null));
        sport_137.add(new Item("137/fixed/relax", "即刻舒缓放松", Kind.SPORT, null, null, null));
        sport_137.add(new Item("137/fixed/awaken", "唤醒身体活力", Kind.SPORT, null, null, null));
        sport_137.add(new Item("137/fixed/sleep", "练完睡个好觉", Kind.SPORT, null, null, null));
        sport_137.add(new Item("137/fixed/shape", "塑形气质提升", Kind.SPORT, null, null, null));
        sport_137.add(new Item("137/fixed/burn", "热辣高效瘦身", Kind.SPORT, null, null, null));
        sections.add(new Section("sport-137", "sport", "瑜伽", sport_137));
        List<Item> sport_10001 = new ArrayList<>();
        sport_10001.add(new Item("tab/10001", "隐藏「健身」分类标签", Kind.SPORT, null, null, null));
        sport_10001.add(new Item("10001/fixed/hide.sport.banner", "活动横幅", Kind.SPORT, "hide.sport.banner", null, null));
        sport_10001.add(new Item("10001/fixed/hide.sport.fitness.summary", "运动时长概览", Kind.SPORT, "hide.sport.fitness.summary", null, null));
        sport_10001.add(new Item("10001/fixed/all_courses", "全部课程按钮", Kind.SPORT, null, "运动时长概览", null));
        sport_10001.add(new Item("10001/fixed/hide.sport.fitness.my_courses", "我的健身课程", Kind.SPORT, "hide.sport.fitness.my_courses", null, null));
        sport_10001.add(new Item("10001/fixed/choose_course", "去选课按钮", Kind.SPORT, null, "我的健身课程", null));
        sport_10001.add(new Item("10001/fixed/hide.sport.fitness.weekly_plan", "一周五练计划", Kind.SPORT, "hide.sport.fitness.weekly_plan", null, null));
        sport_10001.add(new Item("10001/fixed/fat_loss_plans", "热门减脂计划", Kind.SPORT, null, null, null));
        sport_10001.add(new Item("10001/fixed/recommended", "推荐好课", Kind.SPORT, null, null, null));
        sport_10001.add(new Item("10001/fixed/fitness_plans", "健身计划", Kind.SPORT, null, null, null));
        sport_10001.add(new Item("10001/fixed/exercise_library", "动作库", Kind.SPORT, null, null, null));
        sections.add(new Section("sport-10001", "sport", "健身", sport_10001));
        List<Item> sport_286 = new ArrayList<>();
        sport_286.add(new Item("tab/286", "隐藏「高尔夫」分类标签", Kind.SPORT, null, null, null));
        sport_286.add(new Item("286/fixed/course_map", "球场地图", Kind.SPORT, null, null, null));
        sport_286.add(new Item("286/fixed/guide", "球场模式指南", Kind.SPORT, null, null, null));
        sport_286.add(new Item("286/fixed/pro_tips", "职业球手秘籍", Kind.SPORT, null, null, null));
        sections.add(new Section("sport-286", "sport", "高尔夫", sport_286));
        List<Item> sport_283 = new ArrayList<>();
        sport_283.add(new Item("tab/283", "隐藏「跳绳」分类标签", Kind.SPORT, null, null, null));
        sport_283.add(new Item("283/fixed/hide.sport.run.summary", "累计跳绳主卡", Kind.SPORT, null, null, null));
        sport_283.add(new Item("283/fixed/goal", "自由跳", Kind.SPORT, null, "累计跳绳主卡", null));
        sport_283.add(new Item("283/fixed/hide.sport.run.warmup", "热身", Kind.SPORT, null, "累计跳绳主卡", null));
        sport_283.add(new Item("283/fixed/hide.sport.run.begin", "开始", Kind.SPORT, null, "累计跳绳主卡", null));
        sport_283.add(new Item("283/fixed/rope_essentials", "跳绳必备", Kind.SPORT, null, null, null));
        sport_283.add(new Item("283/fixed/rope_challenges", "跳绳挑战", Kind.SPORT, null, null, null));
        sections.add(new Section("sport-283", "sport", "跳绳", sport_283));
        List<Item> device_0 = new ArrayList<>();
        device_0.add(new Item("hide.device.search", "右上角搜索", Kind.LAYOUT, null, null, null));
        device_0.add(new Item("hide.device.menu", "更多菜单", Kind.LAYOUT, null, null, null));
        device_0.add(new Item("hide.device.tab_switcher", "内置商城与顶部切换栏", Kind.LAYOUT, null, null, new String[]{"hide.device.store"}));
        device_0.add(new Item("hide.device.tab.store", "商城标签", Kind.LAYOUT, null, "内置商城与顶部切换栏", null));
        device_0.add(new Item("hide.device.tab.device", "设备标签", Kind.LAYOUT, null, "内置商城与顶部切换栏", null));
        sections.add(new Section("device-0", "device", "顶部与商城（开启即隐藏）", device_0));
        List<Item> device_1 = new ArrayList<>();
        device_1.add(new Item("hide.device.primary_card", "当前设备主卡", Kind.LAYOUT, null, null, null));
        device_1.add(new Item("hide.device.add_device", "添加设备占位卡", Kind.LAYOUT, null, "当前设备主卡", null));
        device_1.add(new Item("hide.device.device_list", "全部设备列表", Kind.LAYOUT, null, null, null));
        device_1.add(new Item("hide.device.my_watch", "我的手表", Kind.LAYOUT, null, null, null));
        device_1.add(new Item("hide.device.watch_faces", "表盘市场", Kind.LAYOUT, null, null, null));
        device_1.add(new Item("hide.device.functions", "常用功能", Kind.LAYOUT, null, null, null));
        device_1.add(new Item("hide.device.features", "特色功能", Kind.LAYOUT, null, null, null));
        device_1.add(new Item("hide.device.tips", "底部提示与设置", Kind.LAYOUT, null, null, null));
        device_1.add(new Item("hide.device.general_settings", "通用设置", Kind.LAYOUT, null, "底部提示与设置", null));
        device_1.add(new Item("hide.device.disconnect_protection", "手表防断连保护", Kind.LAYOUT, null, "底部提示与设置", null));
        sections.add(new Section("device-1", "device", "我的设备", device_1));
        List<Item> device_2 = new ArrayList<>();
        device_2.add(new Item("hide.device.auto_upgrade_prompt", "自动升级提示", Kind.LAYOUT, null, "顶部状态提示条", null));
        device_2.add(new Item("hide.device.nearby_permission_prompt", "附近设备权限提示", Kind.LAYOUT, null, "顶部状态提示条", null));
        device_2.add(new Item("hide.device.auto_switch_prompt", "自动切换提示", Kind.LAYOUT, null, "顶部状态提示条", null));
        device_2.add(new Item("hide.device.shared_prompt", "共享设备提示", Kind.LAYOUT, null, "顶部状态提示条", null));
        device_2.add(new Item("hide.device.recommended", "推荐设备", Kind.LAYOUT, null, "底部推荐与活动", null));
        device_2.add(new Item("hide.device.marketing", "活动横幅", Kind.LAYOUT, null, "底部推荐与活动", null));
        sections.add(new Section("device-2", "device", "提示与推广", device_2));
        List<Item> mine_0 = new ArrayList<>();
        mine_0.add(new Item("hide.mine.badges", "我的页红点与角标", Kind.LAYOUT, null, null, null));
        mine_0.add(new Item("hide.mine.messages", "消息图标", Kind.LAYOUT, null, "账号与会员", null));
        mine_0.add(new Item("hide.mine.account", "头像与资料", Kind.LAYOUT, null, "账号与会员", null));
        mine_0.add(new Item("hide.mine.vip", "会员横幅", Kind.LAYOUT, null, "账号与会员", null));
        mine_0.add(new Item("hide.mine.group", "我的群组", Kind.LAYOUT, null, "中部四宫格", null));
        mine_0.add(new Item("hide.mine.family", "家庭空间", Kind.LAYOUT, null, "中部四宫格", null));
        mine_0.add(new Item("hide.mine.annual_goal", "年度目标", Kind.LAYOUT, null, "中部四宫格", null));
        mine_0.add(new Item("hide.mine.reports", "周月年报", Kind.LAYOUT, null, "中部四宫格", null));
        mine_0.add(new Item("hide.mine.medals", "我的勋章", Kind.LAYOUT, null, "勋章与活动", null));
        mine_0.add(new Item("hide.mine.marketing", "中部活动横幅", Kind.LAYOUT, null, "勋章与活动", null));
        mine_0.add(new Item("hide.mine.achievements", "我的成就", Kind.LAYOUT, null, "数据与记录", null));
        mine_0.add(new Item("hide.mine.data", "我的数据", Kind.LAYOUT, null, "数据与记录", null));
        mine_0.add(new Item("hide.mine.courses_plans", "课程与计划", Kind.LAYOUT, null, "数据与记录", null));
        mine_0.add(new Item("hide.mine.activities", "我的活动", Kind.LAYOUT, null, "数据与记录", null));
        mine_0.add(new Item("hide.mine.routes", "我的路线", Kind.LAYOUT, null, "数据与记录", null));
        mine_0.add(new Item("hide.mine.profile", "个人资料", Kind.LAYOUT, null, "数据与记录", null));
        mine_0.add(new Item("hide.mine.orders", "我的订单", Kind.LAYOUT, null, "订单与服务", null));
        mine_0.add(new Item("hide.mine.assets_rewards", "我的资产", Kind.LAYOUT, null, "订单与服务", null));
        mine_0.add(new Item("hide.mine.ihealth_labs", "创新研究实验室", Kind.LAYOUT, null, "订单与服务", null));
        mine_0.add(new Item("hide.mine.settings", "设置", Kind.LAYOUT, null, "系统菜单", null));
        mine_0.add(new Item("hide.mine.privacy", "隐私管理", Kind.LAYOUT, null, "系统菜单", null));
        mine_0.add(new Item("hide.mine.help", "帮助与客服", Kind.LAYOUT, null, "系统菜单", null));
        mine_0.add(new Item("hide.mine.feedback", "问题与建议", Kind.LAYOUT, null, "系统菜单", null));
        mine_0.add(new Item("hide.mine.update", "检查更新", Kind.LAYOUT, null, "系统菜单", null));
        mine_0.add(new Item("hide.mine.about", "关于", Kind.LAYOUT, null, "系统菜单", null));
        sections.add(new Section("mine-0", "mine", "页面模块（开启即隐藏）", mine_0));
        List<Item> bottom_0 = new ArrayList<>();
        bottom_0.add(new Item("hide.bottom.badges", "底栏红点与角标", Kind.LAYOUT, null, "全软件红点与角标", null));
        sections.add(new Section("bottom-0", "bottom", "红点与角标（开启即隐藏）", bottom_0));
        List<Item> bottom_1 = new ArrayList<>();
        bottom_1.add(new Item("hide.bottom.health", "今日", Kind.LAYOUT, null, null, null));
        bottom_1.add(new Item("hide.bottom.sport", "运动", Kind.LAYOUT, null, null, null));
        bottom_1.add(new Item("hide.bottom.member", "会员", Kind.LAYOUT, null, null, null));
        bottom_1.add(new Item("hide.bottom.device", "设备", Kind.LAYOUT, null, null, null));
        bottom_1.add(new Item("hide.bottom.mine", "我的", Kind.LAYOUT, null, null, null));
        sections.add(new Section("bottom-1", "bottom", "底部导航栏", bottom_1));
        SECTIONS = List.copyOf(sections);
        Map<String, Kind> byKey = new LinkedHashMap<>();
        for (Section section : SECTIONS) {
            for (Item item : section.items) {
                byKey.putIfAbsent(item.key, item.kind);
                if (item.extraKeys != null) {
                    for (String extra : item.extraKeys) byKey.putIfAbsent(extra, item.kind);
                }
                if (item.legacyKey != null) byKey.putIfAbsent(item.legacyKey, Kind.LAYOUT);
            }
        }
        BY_KEY = Collections.unmodifiableMap(byKey);
    }

    private HealthTrimCatalog() { }

    /** All sections in display order. */
    public static List<Section> sections() { return SECTIONS; }

    /** Page identifiers used by {@link Section#page}. */
    public static List<String> pages() { return PAGES; }

    /** Sections belonging to one page, preserving catalog order. */
    public static List<Section> sectionsForPage(String page) {
        List<Section> result = new ArrayList<>();
        for (Section section : SECTIONS) if (section.page.equals(page)) result.add(section);
        return result;
    }

    /** True when the rule key is exposed as an individual trim item. */
    public static boolean isKnownKey(String key) { return key != null && BY_KEY.containsKey(key); }

    /** Rule kind for a known key, or null when unknown. */
    public static Kind kindOf(String key) { return key == null ? null : BY_KEY.get(key); }

    /** Human-readable page title for UI section headers. */
    public static String pageTitle(String page) {
        if (PAGE_HOME.equals(page)) return "今日页";
        if (PAGE_SPORT.equals(page)) return "运动页";
        if (PAGE_DEVICE.equals(page)) return "设备页";
        if (PAGE_MINE.equals(page)) return "我的页";
        if (PAGE_BOTTOM.equals(page)) return "底栏与红点";
        return page == null ? "" : page;
    }
}
