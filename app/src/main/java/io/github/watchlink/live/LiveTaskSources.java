package io.github.watchlink.live;

import java.util.*;
import java.util.function.Predicate;

/** Explicit task identity across channels; never deduplicate an entire application or event type. */
public final class LiveTaskSources {
    private record Alias(LiveWindowPayload payload, String identity, long seen) {}
    private final Map<String, Alias> aliases = new LinkedHashMap<>();
    private final Map<String, LiveWindowPayload> selected = new HashMap<>();
    private final Set<String> awaitingFresh = new HashSet<>();
    public static boolean eligible(LiveWindowPayload p) {
        return !p.isGameFlashback() && !"DELIVERY".equals(p.businessKind())
                && !LivePickupSources.eligible(p) && !p.taskIdentity().isEmpty()
                && ("UMS".equals(p.source()) || "DAEMON".equals(p.source()));
    }
    private static String identity(LiveWindowPayload p) {
        return DeliveryIdentity.digest(p.packageName() + '\0' + p.businessKind() + '\0' + p.taskIdentity());
    }
    public boolean contains(String key) { return aliases.containsKey(key); }
    public List<LiveWindowPayload> upsert(LiveWindowPayload p, long now) {
        List<LiveWindowPayload> out = new ArrayList<>();
        Alias old = aliases.get(p.stableKey());
        String id = identity(p);
        if (old != null && (!eligible(p) || !old.identity.equals(id))) { out.addAll(remove(p.stableKey())); old = null; }
        if (!eligible(p) || old == null && aliases.size() >= 128) { out.add(p); return out; }
        aliases.put(p.stableKey(), new Alias(p, id, now));
        // An unchanged alternate template is presence, not a newer update.
        if (!selected.containsKey(id) || awaitingFresh.remove(id)
                || old != null && !old.payload.contentFingerprint().equals(p.contentFingerprint()))
            selected.put(id, p.withStableKey("task:" + id));
        out.add(selected.get(id)); return out;
    }
    public String touch(String key, long now) {
        Alias a = aliases.get(key); if (a == null) return key;
        aliases.put(key, new Alias(a.payload, a.identity, Math.max(a.seen, now))); return "task:" + a.identity;
    }
    public List<LiveWindowPayload> remove(String key) { return removeMatching(e -> e.getKey().equals(key)); }
    public List<LiveWindowPayload> reconcile(String prefix, Set<String> present, boolean complete) {
        return complete ? removeMatching(e -> e.getKey().startsWith(prefix) && !present.contains(e.getKey())) : List.of();
    }
    public List<LiveWindowPayload> expire(long now, long age) { return removeMatching(e -> now - e.getValue().seen >= age); }
    private List<LiveWindowPayload> removeMatching(Predicate<Map.Entry<String, Alias>> predicate) {
        Set<String> affected = new HashSet<>();
        aliases.entrySet().removeIf(e -> { if (!predicate.test(e)) return false; affected.add(e.getValue().identity); return true; });
        List<LiveWindowPayload> out = new ArrayList<>();
        for (String id : affected) if (aliases.values().stream().noneMatch(a -> a.identity.equals(id))) {
            LiveWindowPayload last = selected.remove(id); awaitingFresh.remove(id);
            if (last != null) out.add(last.withOperation(LiveWindowPayload.OP_CLOSE));
        }
        return out;
    }
    public void disconnected() { awaitingFresh.addAll(selected.keySet()); }
    public void clear() { aliases.clear(); selected.clear(); awaitingFresh.clear(); }
}
