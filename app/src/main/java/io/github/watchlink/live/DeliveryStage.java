package io.github.watchlink.live;

/** Conservative current-state phrases. ETA and future-tense promises are not completion evidence. */
public final class DeliveryStage {
    private DeliveryStage() {}
    private static final String[][] STAGES = {
            {"商家已接单", "等待商家接单"},
            {"商家正在备餐", "正在备餐", "备餐中", "商家正在制作", "商家正在出餐", "商家已出餐",
                    "商家已备好餐", "餐品制作中", "等待配送"},
            {"骑手已取餐", "骑手正在取餐"},
            {"骑手正在送货", "骑手正在配送", "骑手配送中", "正在配送", "配送中", "正在派送", "正在为您配送"},
            {"骑手即将到达", "骑手已到达", "骑手已到楼下"},
            {"已送达", "配送完成", "订单已完成"}
    };

    public static int of(String text) {
        if (text == null || text.length() > 160) return 0;
        int found = 0;
        for (int i = 0; i < STAGES.length; i++) {
            for (String phrase : STAGES[i]) {
                if (text.contains(phrase)) {
                    if (found != 0 && found != i + 1) return 0; // history/timeline, not one current state
                    found = i + 1;
                    break;
                }
            }
        }
        return found;
    }
    public static int of(LiveWindowPayload p) {
        return Math.max(Math.max(of(p.title()), of(p.text())),
                Math.max(of(p.capsuleTitle()), of(p.capsuleContent())));
    }
    public static String currentText(String... candidates) {
        String selected = "";
        int stage = 0;
        for (String candidate : candidates) {
            if (candidate == null || candidate.isBlank()) continue;
            int next = of(candidate);
            if (selected.isEmpty() || next > stage) { selected = candidate; stage = next; }
        }
        return selected;
    }
}
