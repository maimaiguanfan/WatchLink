package io.github.watchlink.live;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** Correlates explicit pickup identities while keeping source lifecycle and native card identity separate. */
public final class LivePickupSources {
    private static final int MAX_ALIASES = 128;
    private static final class Alias {
        final String key;
        final Group group;
        LiveWindowPayload payload;
        long seen;
        Alias(LiveWindowPayload p, Group group, long now) {
            this.key = p.stableKey(); this.group = group; this.payload = p; this.seen = now;
        }
    }
    private static final class Group {
        final String identity;
        final String canonical;
        final Map<String, Alias> members = new LinkedHashMap<>();
        String owner;
        LiveWindowPayload last;
        boolean awaitingFresh;
        Group(String identity) { this.identity = identity; this.canonical = "pickup:" + identity; }
    }
    private final Map<String, Alias> aliases = new HashMap<>();
    private final Map<String, Group> groups = new HashMap<>();

    public static boolean eligible(LiveWindowPayload p) {
        return LiveWindowPayload.EVENT_PICK_UP.equals(p.eventType()) && !p.isGameFlashback()
                && (LiveWindowPayload.SOURCE_UMS.equals(p.source()) || LiveWindowPayload.SOURCE_DAEMON.equals(p.source()))
                && PickupIdentity.valid(p.pickupIdentity());
    }
    public boolean canTrack(String key) { return aliases.containsKey(key) || aliases.size() < 128; }
    public boolean contains(String rawKey) { return aliases.containsKey(rawKey); }
    public int groupCount() { return groups.size(); }

    public List<LiveWindowPayload> upsert(LiveWindowPayload p, long now) {
        List<LiveWindowPayload> result = new ArrayList<>();
        Alias a = aliases.get(p.stableKey());
        if (a != null && (!eligible(p) || !a.group.identity.equals(p.pickupIdentity()))) {
            result.addAll(remove(p.stableKey())); a = null;
        }
        if (!eligible(p) || (a == null && aliases.size() >= MAX_ALIASES)) {
            result.add(p); return result;
        }
        Group g;
        if (a == null) {
            g = groups.computeIfAbsent(p.pickupIdentity(), Group::new);
            a = new Alias(p, g, now); aliases.put(a.key, a); g.members.put(a.key, a);
        } else { g = a.group; a.payload = p; a.seen = now; }
        // Pin one presentation until its source disappears. Alternating source templates must not
        // cause the same pickup code to be re-rendered on every notification/snapshot cycle.
        if (g.owner == null || g.awaitingFresh) { g.owner = a.key; g.awaitingFresh = false; }
        result.add(render(g));
        return result;
    }

    private LiveWindowPayload render(Group g) {
        Alias selected = g.members.get(g.owner);
        if (selected == null) {
            selected = g.members.values().iterator().next();
            g.owner = selected.key;
        }
        g.last = selected.payload.withStableKey(g.canonical);
        return g.last;
    }

    public List<LiveWindowPayload> remove(String rawKey) {
        return removeMatching(a -> a.key.equals(rawKey));
    }

    public List<LiveWindowPayload> reconcile(String prefix, Set<String> present, boolean complete) {
        return complete ? removeMatching(a -> a.key.startsWith(prefix) && !present.contains(a.key)) : List.of();
    }

    public List<LiveWindowPayload> expire(long now, long maxAge) {
        return removeMatching(a -> now - a.seen >= maxAge);
    }

    private List<LiveWindowPayload> removeMatching(Predicate<Alias> predicate) {
        Map<String, Group> affected = new LinkedHashMap<>();
        aliases.values().removeIf(a -> {
            if (!predicate.test(a)) return false;
            a.group.members.remove(a.key); affected.put(a.group.identity, a.group); return true;
        });
        List<LiveWindowPayload> result = new ArrayList<>();
        for (Group g : affected.values()) {
            if (g.members.isEmpty()) {
                groups.remove(g.identity);
                result.add(g.last.withOperation(LiveWindowPayload.OP_CLOSE));
            } else if (!g.awaitingFresh) result.add(render(g));
        }
        return result;
    }

    /** Presence-only refresh never invents a display update from an unparseable source. */
    public String touch(String rawKey, long now) {
        Alias a = aliases.get(rawKey);
        if (a == null) return rawKey;
        a.seen = Math.max(a.seen, now); return a.group.canonical;
    }

    public void disconnected() {
        for (Group g : groups.values()) g.awaitingFresh = true;
    }
    public void clear() { aliases.clear(); groups.clear(); }
}
