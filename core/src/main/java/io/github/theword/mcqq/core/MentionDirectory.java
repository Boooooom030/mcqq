package io.github.theword.mcqq.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

final class MentionDirectory {
    private final Map<String, Roster> learned = new LinkedHashMap<>();
    private final Map<String, ConfiguredScope> configured = new LinkedHashMap<>();

    MentionDirectory() {
    }

    static String scope(String appId, BridgeConfig.Target target) {
        return appId + "\n" + target.kind() + "\n" + target.conversationId();
    }

    synchronized void clearConfigured() {
        this.configured.clear();
    }

    synchronized void configure(String scope, String alias, String id) {
        if (scope == null || alias == null || id == null) {
            return;
        }
        String cleanAlias = cleanName(alias, 64);
        String cleanVal = cleanId(id);
        if (cleanAlias.isEmpty() || cleanVal == null) {
            return;
        }
        if (BridgeConfig.isQqNumber(cleanVal)) {
            this.configure(scope, new BridgeConfig.MentionEntry(cleanAlias, "", cleanVal, List.of()));
        } else if (BridgeConfig.isQqNumber(cleanAlias)) {
            this.configure(scope, new BridgeConfig.MentionEntry(cleanAlias, cleanVal, cleanAlias, List.of()));
        } else {
            this.configure(scope, new BridgeConfig.MentionEntry(cleanAlias, cleanVal, "", List.of()));
        }
    }

    synchronized void configure(String scope, BridgeConfig.MentionEntry rawEntry) {
        if (scope == null || rawEntry == null) {
            return;
        }
        String displayName = cleanName(rawEntry.name(), 64);
        String openid = cleanId(rawEntry.openid());
        String qq = cleanId(rawEntry.qq());
        if (displayName.isEmpty() || (openid == null && qq == null)) {
            return;
        }
        List<String> cleanAliases = new ArrayList<>();
        for (String rawAlias : rawEntry.aliases()) {
            String cleaned = cleanName(rawAlias, 64);
            if (!cleaned.isEmpty() && !normalise(cleaned).equals(normalise(displayName))) {
                cleanAliases.add(cleaned);
            }
        }
        ConfiguredEntry entry = new ConfiguredEntry(
            displayName,
            openid == null ? "" : openid,
            qq == null ? "" : qq,
            List.copyOf(cleanAliases)
        );
        ConfiguredScope scoped = this.configured.computeIfAbsent(scope, ignored -> new ConfiguredScope());
        scoped.entries.add(entry);
        indexConfigured(scoped, entry);
    }

    private static void indexConfigured(ConfiguredScope scoped, ConfiguredEntry entry) {
        scoped.byToken.put(normalise(entry.displayName()), entry);
        for (String alias : entry.aliases()) {
            scoped.byToken.put(normalise(alias), entry);
        }
        if (!entry.qq().isEmpty()) {
            scoped.byToken.put(normalise(entry.qq()), entry);
            if (!entry.openid().isEmpty()) {
                scoped.openidByQq.put(entry.qq(), entry.openid());
            }
        }
        if (!entry.openid().isEmpty()) {
            scoped.byToken.put(normalise(entry.openid()), entry);
            scoped.canonicalOpenidByLower.put(normalise(entry.openid()), entry.openid());
        }
    }

    synchronized void learn(String scope, String id, String... names) {
        if (scope == null || id == null) {
            return;
        }
        String cleanId = cleanId(id);
        if (cleanId == null) {
            return;
        }
        Roster roster = this.learned.computeIfAbsent(scope, ignored -> new Roster());
        roster.canonicalIdByLower.putIfAbsent(normalise(cleanId), cleanId);
        Set<String> idNames = roster.namesById.computeIfAbsent(cleanId, ignored -> new LinkedHashSet<>());
        for (String raw : names) {
            String display = cleanName(raw, 64);
            if (display.isEmpty()) {
                continue;
            }
            String key = normalise(display);
            roster.idsByName.computeIfAbsent(key, ignored -> new LinkedHashSet<>()).add(cleanId);
            roster.displayByNormName.putIfAbsent(key, display);
            idNames.add(display);
        }
    }

    synchronized Optional<String> find(String scope, String name) {
        return this.resolve(scope, name).map(Resolved::id);
    }

    synchronized Optional<Resolved> resolve(String scope, String token) {
        if (scope == null || token == null) {
            return Optional.empty();
        }
        String key = normalise(token);
        if (key.isEmpty()) {
            return Optional.empty();
        }

        ConfiguredScope scoped = this.configured.get(scope);
        Roster roster = this.learned.get(scope);

        // Priority 1: configured exact match (by name, alias, qq, or openid)
        if (scoped != null) {
            ConfiguredEntry entry = scoped.byToken.get(key);
            if (entry != null) {
                String resolvedOpenid = resolveOpenidForConfigured(entry, scoped, roster);
                if (!resolvedOpenid.isEmpty()) {
                    return Optional.of(new Resolved(resolvedOpenid, false));
                }
                if (!entry.qq().isEmpty()) {
                    return Optional.of(new Resolved(entry.qq(), true));
                }
            }
        }

        // Priority 2: learned exact match by nickname (if unambiguous)
        if (roster != null) {
            Set<String> ids = roster.idsByName.get(key);
            if (ids != null && ids.size() == 1) {
                return Optional.of(new Resolved(ids.iterator().next(), false));
            }
            // Priority 3: learned exact match by openid itself
            String canonicalId = roster.canonicalIdByLower.get(key);
            if (canonicalId != null) {
                return Optional.of(new Resolved(canonicalId, false));
            }
        }

        return Optional.empty();
    }

    private String resolveOpenidForConfigured(ConfiguredEntry entry, ConfiguredScope scoped, Roster roster) {
        if (!entry.openid().isEmpty()) {
            return entry.openid();
        }
        if (!entry.qq().isEmpty()) {
            String mapped = scoped.openidByQq.get(entry.qq());
            if (mapped != null && !mapped.isEmpty()) {
                return mapped;
            }
        }
        if (roster != null) {
            String byName = uniqueLearnedId(roster, entry.displayName());
            if (byName != null) {
                return byName;
            }
            for (String alias : entry.aliases()) {
                String byAlias = uniqueLearnedId(roster, alias);
                if (byAlias != null) {
                    return byAlias;
                }
            }
        }
        return "";
    }

    private static String uniqueLearnedId(Roster roster, String name) {
        Set<String> ids = roster.idsByName.get(normalise(name));
        return ids != null && ids.size() == 1 ? ids.iterator().next() : null;
    }

    synchronized List<String> names(String scope) {
        Set<String> tokens = new LinkedHashSet<>();
        ConfiguredScope scoped = this.configured.get(scope);
        if (scoped != null) {
            tokens.addAll(scoped.byToken.keySet());
        }
        Roster roster = this.learned.get(scope);
        if (roster != null) {
            tokens.addAll(roster.idsByName.keySet());
            tokens.addAll(roster.canonicalIdByLower.keySet());
        }
        List<String> sorted = new ArrayList<>(tokens);
        sorted.sort((a, b) -> {
            int length = Integer.compare(b.length(), a.length());
            return length != 0 ? length : a.compareTo(b);
        });
        return List.copyOf(sorted);
    }

    synchronized List<String> displayNames(String scope) {
        List<String> labels = new ArrayList<>();
        for (MemberInfo info : this.listMembers(scope)) {
            labels.add(info.displayName());
        }
        return List.copyOf(labels);
    }

    synchronized List<MemberInfo> listMembers(String scope) {
        List<MemberInfo> result = new ArrayList<>();
        Set<String> emittedOpenids = new LinkedHashSet<>();
        ConfiguredScope scoped = this.configured.get(scope);
        Roster roster = this.learned.get(scope);

        if (scoped != null) {
            for (ConfiguredEntry entry : scoped.entries) {
                String resolvedOpenid = resolveOpenidForConfigured(entry, scoped, roster);
                Set<String> extraAliases = new LinkedHashSet<>(entry.aliases());
                if (!resolvedOpenid.isEmpty() && roster != null) {
                    Set<String> learnedNames = roster.namesById.get(resolvedOpenid);
                    if (learnedNames != null) {
                        for (String ln : learnedNames) {
                            if (!normalise(ln).equals(normalise(entry.displayName()))) {
                                extraAliases.add(ln);
                            }
                        }
                    }
                }
                result.add(new MemberInfo(
                    entry.displayName(),
                    resolvedOpenid,
                    entry.qq(),
                    List.copyOf(extraAliases),
                    true
                ));
                if (!resolvedOpenid.isEmpty()) {
                    emittedOpenids.add(resolvedOpenid);
                }
            }
        }

        if (roster != null) {
            for (Map.Entry<String, Set<String>> entry : roster.namesById.entrySet()) {
                String openid = entry.getKey();
                if (emittedOpenids.contains(openid)) {
                    continue;
                }
                Set<String> names = entry.getValue();
                if (names.isEmpty()) {
                    continue;
                }
                // Pick the first unambiguous name if available; if all names for this openid are ambiguous,
                // it will be displayed in ambiguousDetails() with its openid.
                String primary = null;
                List<String> extra = new ArrayList<>();
                for (String n : names) {
                    if (!this.ambiguous(scope, n)) {
                        if (primary == null) {
                            primary = n;
                        } else {
                            extra.add(n);
                        }
                    }
                }
                if (primary == null) {
                    continue;
                }
                result.add(new MemberInfo(primary, openid, "", List.copyOf(extra), false));
                emittedOpenids.add(openid);
            }
        }

        return List.copyOf(result);
    }

    synchronized Map<String, List<String>> ambiguousDetails(String scope) {
        Map<String, List<String>> details = new LinkedHashMap<>();
        ConfiguredScope scoped = this.configured.get(scope);
        Roster roster = this.learned.get(scope);
        if (roster == null) {
            return details;
        }
        for (Map.Entry<String, Set<String>> entry : roster.idsByName.entrySet()) {
            if (entry.getValue().size() <= 1) {
                continue;
            }
            if (scoped != null && scoped.byToken.containsKey(entry.getKey())) {
                continue;
            }
            String display = roster.displayByNormName.getOrDefault(entry.getKey(), entry.getKey());
            details.put(display, List.copyOf(entry.getValue()));
        }
        return details;
    }

    synchronized List<String> ambiguousNames(String scope) {
        return List.copyOf(this.ambiguousDetails(scope).keySet());
    }

    synchronized boolean ambiguous(String scope, String name) {
        String key = normalise(name);
        ConfiguredScope scoped = this.configured.get(scope);
        if (scoped != null && scoped.byToken.containsKey(key)) {
            return false;
        }
        Roster roster = this.learned.get(scope);
        if (roster == null) {
            return false;
        }
        Set<String> ids = roster.idsByName.get(key);
        return ids != null && ids.size() > 1;
    }

    private static String cleanId(String id) {
        if (id == null) {
            return null;
        }
        String clean = id.trim();
        if (clean.isEmpty() || clean.length() > 256 || hasControl(clean)) {
            return null;
        }
        return clean;
    }

    private static String cleanName(String raw, int maxLength) {
        if (raw == null) {
            return "";
        }
        String display = raw.replaceAll("\\s+", " ").trim();
        return display.length() > maxLength || hasControl(display) ? "" : display;
    }

    static String normalise(String name) {
        return name == null ? "" : name.replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
    }

    private static boolean hasControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isISOControl(c) || c == '§') {
                return true;
            }
        }
        return false;
    }

    record Resolved(String id, boolean rawQqOnly) {
    }

    public record MemberInfo(
        String displayName,
        String openid,
        String qq,
        List<String> aliases,
        boolean configured
    ) {
    }

    private record ConfiguredEntry(String displayName, String openid, String qq, List<String> aliases) {
    }

    private static final class ConfiguredScope {
        final List<ConfiguredEntry> entries = new ArrayList<>();
        final Map<String, ConfiguredEntry> byToken = new LinkedHashMap<>();
        final Map<String, String> openidByQq = new LinkedHashMap<>();
        final Map<String, String> canonicalOpenidByLower = new LinkedHashMap<>();
    }

    private static final class Roster {
        final Map<String, Set<String>> namesById = new LinkedHashMap<>();
        final Map<String, Set<String>> idsByName = new LinkedHashMap<>();
        final Map<String, String> displayByNormName = new LinkedHashMap<>();
        final Map<String, String> canonicalIdByLower = new LinkedHashMap<>();
    }
}
