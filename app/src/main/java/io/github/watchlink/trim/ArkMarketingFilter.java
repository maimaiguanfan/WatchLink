package io.github.watchlink.trim;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;

import static io.github.watchlink.trim.DetailSettings.Rule.*;

final class ArkMarketingFilter {
    private static final String ENGINE = "com.huawei.hwarkuix.";
    private static final String HEART_POSITION = "4005";
    private static final String MOOD_POSITION = "4007";

    private final DetailSettings settings;

    ArkMarketingFilter(DetailSettings settings) {
        this.settings = settings;
    }

    void install(XposedInterface framework, ClassLoader loader) {
        hookPayload(framework, loader, ENGINE + "oHBrigdePlugin.healthBridge.XNetworkBridge",
                "getData", int.class, String.class);
        hookPayload(framework, loader, ENGINE + "oHBrigdePlugin.health.NetworkClient",
                "getData", int.class, String.class);
        hookPayload(framework, loader, ENGINE + "oHProEngine.OHProBridgePlugin",
                "ohProOnSuccess", long.class, Object.class);
    }

    private void hookPayload(XposedInterface framework, ClassLoader loader, String owner,
                             String name, Class<?>... parameters) {
        try {
            Method method = Class.forName(owner, false, loader).getDeclaredMethod(name, parameters);
            XposedInterface.HookBuilder builder = framework.hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE);
            if (framework.getApiVersion() >= XposedInterface.API_102) {
                builder.setId("healthdetails:" + owner + ":" + name);
            }
            builder.intercept(chain -> {
                Object payload = chain.getArg(1);
                Object filtered = filterPayload(payload);
                if (payload == filtered) return chain.proceed();
                Object[] args = chain.getArgs().toArray();
                args[1] = filtered;
                return chain.proceed(args);
            });
        } catch (ReflectiveOperationException error) {
            TrimLog.failure("ARK_HOOK_" + name, error);
        }
    }

    private Object filterPayload(Object payload) {
        if (!(payload instanceof String) && !(payload instanceof JSONObject)) return payload;
        String text = payload.toString();
        if (text.length() > 2_000_000 || !text.contains("resultInfo")
                || (!text.contains(HEART_POSITION) && !text.contains(MOOD_POSITION))) return payload;
        try {
            JSONObject document = new JSONObject(text);
            if (!filter(document, 0)) return payload;
            return payload instanceof JSONObject ? document : document.toString();
        } catch (JSONException malformed) {
            return payload;
        }
    }

    private boolean filter(JSONObject document, int level) throws JSONException {
        JSONObject positions = document.optJSONObject("resultInfo");
        boolean modified = false;
        if (positions != null) {
            modified = filterPosition(positions, HEART_POSITION);
            modified = filterPosition(positions, MOOD_POSITION) || modified;
        }
        // Cache and response envelopes can carry their own result and a data body.
        if (level >= 2) return modified;
        Object nested = document.opt("data");
        if (nested instanceof JSONObject) return filter((JSONObject) nested, level + 1) || modified;
        if (nested instanceof String && ((String) nested).contains("resultInfo")) {
            try {
                JSONObject body = new JSONObject((String) nested);
                if (filter(body, level + 1)) {
                    document.put("data", body.toString());
                    return true;
                }
            } catch (JSONException malformedBody) {
                // Keep the existing body while applying the verified outer positions.
            }
        }
        return modified;
    }

    private boolean filterPosition(JSONObject positions, String id) throws JSONException {
        JSONObject position = positions.optJSONObject(id);
        JSONArray cards = position == null ? null : position.optJSONArray("resources");
        if (cards == null || cards.length() == 0) return false;
        boolean mood = MOOD_POSITION.equals(id);
        JSONArray kept = new JSONArray();
        for (int i = 0; i < cards.length(); i++) {
            Object card = cards.opt(i);
            if (!(card instanceof JSONObject)) {
                kept.put(card);
                continue;
            }
            JSONObject cardObj = (JSONObject) card;
            DetailSettings.Rule rule = mood ? moodRule(cardObj) : heartRule(cardObj);
            if (!settings.hides(rule)) kept.put(cardObj);
        }
        if (kept.length() == cards.length()) return false;
        position.put("resources", kept);
        TrimLog.mark("ARK_FILTERED_" + id + "_" + (cards.length() - kept.length()));
        return true;
    }

    private static DetailSettings.Rule moodRule(JSONObject card) {
        String raw = card.optString("resourceName") + "\n" + card.optString("content") + "\n" + card.toString();
        String lower = raw.toLowerCase(java.util.Locale.ROOT);
        if (raw.contains("创新研究") || raw.contains("健康研究") || raw.contains("研究")
                || lower.contains("hiresearch") || lower.contains("research")) {
            return MOOD_RESEARCH;
        }
        return MOOD_TAIL;
    }

    private static DetailSettings.Rule heartRule(JSONObject card) {
        String titleData = card.optString("resourceName") + "\n" + card.optString("content");
        if (titleData.contains("心脏健康指南")) return HEART_GUIDE;
        if (titleData.contains("调息")) return HEART_BREATH;
        if (titleData.contains("远程守护")) return HEART_GUARD;
        if (titleData.contains("健康研究")) return HEART_RESEARCH;
        return HEART_OTHER;
    }
}
