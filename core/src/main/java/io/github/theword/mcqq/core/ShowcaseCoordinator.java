package io.github.theword.mcqq.core;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Coordinates server-side Showcaser text events with client-rendered item/fluid icon PNGs so
 * both text and item image are delivered to QQ in ONE single message ({@code msg_type=7}).
 *
 * <p>If no icon arrives within {@code waitMillis} (e.g. player doesn't have the companion
 * client mod or Showcaser shared a resource without an icon), automatically falls back to
 * emitting the text-only showcase message so nothing is ever lost.
 */
final class ShowcaseCoordinator implements AutoCloseable {
    static final long DEFAULT_WAIT_MILLIS = 2500L;

    @FunctionalInterface
    interface Emitter {
        void emit(String playerName, String summary, byte[] imageBytes);
    }

    private final long waitMillis;
    private final Emitter emitter;
    private final ScheduledExecutorService scheduler;
    private final Map<String, Deque<PendingShowcase>> pendingByPlayer = new ConcurrentHashMap<>();

    ShowcaseCoordinator(long waitMillis, Emitter emitter) {
        this.waitMillis = Math.max(50L, waitMillis);
        this.emitter = emitter;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "mcqq-showcase-wait");
            thread.setDaemon(true);
            return thread;
        });
    }

    void submit(String playerName, String summary) {
        submit(playerName, summary, "");
    }

    void submit(String playerName, String summary, String enchantSuffix) {
        String key = normalizeKey(playerName);
        if (key.isEmpty()) {
            this.emitter.emit(playerName, summary, null);
            return;
        }
        PendingShowcase entry = new PendingShowcase(key, playerName, summary, enchantSuffix == null ? "" : enchantSuffix);
        Deque<PendingShowcase> queue = this.pendingByPlayer.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        synchronized (queue) {
            // Keep queue bounded in case of anomalous bursts
            while (queue.size() >= 8) {
                PendingShowcase dropped = queue.pollFirst();
                if (dropped != null && dropped.claim()) {
                    dropped.cancelTimeout();
                    this.emitter.emit(dropped.playerName, dropped.summary, null);
                }
            }
            queue.addLast(entry);
        }
        entry.timeoutFuture = this.scheduler.schedule(() -> onTimeout(entry), this.waitMillis, TimeUnit.MILLISECONDS);
    }

    boolean supplyImage(String playerName, String displayName, String localizedSummary, byte[] imageBytes) {
        if (imageBytes == null || imageBytes.length == 0) {
            return false;
        }
        PendingShowcase matched = claimOldest(normalizeKey(playerName));
        if (matched == null && displayName != null && !displayName.isBlank()) {
            matched = claimOldest(normalizeKey(displayName));
        }
        if (matched == null) {
            return false;
        }
        matched.cancelTimeout();
        String mergedSummary = mergeShowcaseSummary(matched.summary, localizedSummary, matched.enchantSuffix);
        byte[] copy = Arrays.copyOf(imageBytes, imageBytes.length);
        this.emitter.emit(matched.playerName, mergedSummary, copy);
        return true;
    }

    private PendingShowcase claimOldest(String key) {
        if (key.isEmpty()) {
            return null;
        }
        Deque<PendingShowcase> queue = this.pendingByPlayer.get(key);
        if (queue == null) {
            return null;
        }
        synchronized (queue) {
            while (!queue.isEmpty()) {
                PendingShowcase candidate = queue.pollFirst();
                if (candidate != null && candidate.claim()) {
                    if (queue.isEmpty()) {
                        this.pendingByPlayer.remove(key, queue);
                    }
                    return candidate;
                }
            }
            if (queue.isEmpty()) {
                this.pendingByPlayer.remove(key, queue);
            }
        }
        return null;
    }

    private void onTimeout(PendingShowcase entry) {
        if (!entry.claim()) {
            return;
        }
        Deque<PendingShowcase> queue = this.pendingByPlayer.get(entry.key);
        if (queue != null) {
            synchronized (queue) {
                queue.remove(entry);
                if (queue.isEmpty()) {
                    this.pendingByPlayer.remove(entry.key, queue);
                }
            }
        }
        this.emitter.emit(entry.playerName, entry.summary, null);
    }

    /**
     * Merges a client-localized item name (e.g. {@code "[钻石剑]"}) with the server's structural
     * summary (preserving prefixes like {@code "配方 "}, {@code "流体 "}, {@code "AE2库存 "}, {@code "任务 "}
     * and explicit enchantment suffixes — WITHOUT misclassifying modded item names like
     * {@code "Energy Cube (Ultimate)"} as enchantments).
     */
    static String mergeShowcaseSummary(String serverSummary, String localizedSummary) {
        return mergeShowcaseSummary(serverSummary, localizedSummary, "");
    }

    static String mergeShowcaseSummary(String serverSummary, String localizedSummary, String explicitEnchantSuffix) {
        String srv = serverSummary == null ? "" : serverSummary.trim();
        String loc = cleanLocalized(localizedSummary);
        if (loc.isEmpty()) {
            return srv;
        }
        if (srv.isEmpty()) {
            return loc;
        }

        int openBracket = srv.indexOf('[');
        String prefix = openBracket > 0 ? srv.substring(0, openBracket) : "";

        String normalizedLoc = (loc.startsWith("[") && loc.endsWith("]"))
            ? loc
            : "[" + loc + "]";

        String enchants = explicitEnchantSuffix == null ? "" : explicitEnchantSuffix.trim();
        if (!enchants.isEmpty() && !normalizedLoc.contains("(")) {
            String padded = enchants.startsWith(" ") ? enchants : " " + enchants;
            normalizedLoc = normalizedLoc.substring(0, normalizedLoc.length() - 1) + padded + "]";
        }
        return prefix + normalizedLoc;
    }

    private static String cleanLocalized(String raw) {
        if (raw == null) {
            return "";
        }
        return raw
            .replace("\u200c", "")
            .replace("\u200a", "")
            .replaceAll("§.", "")
            .replace("§", "")
            .replaceAll("\\s+", " ")
            .trim();
    }

    private static String normalizeKey(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replaceAll("§.", "").replace("§", "").trim().toLowerCase(Locale.ROOT);
    }

    @Override
    public void close() {
        this.scheduler.shutdownNow();
        this.pendingByPlayer.clear();
    }

    private static final class PendingShowcase {
        final String key;
        final String playerName;
        final String summary;
        final String enchantSuffix;
        final AtomicBoolean claimed = new AtomicBoolean(false);
        volatile ScheduledFuture<?> timeoutFuture;

        PendingShowcase(String key, String playerName, String summary, String enchantSuffix) {
            this.key = key;
            this.playerName = playerName;
            this.summary = summary;
            this.enchantSuffix = enchantSuffix;
        }

        boolean claim() {
            return this.claimed.compareAndSet(false, true);
        }

        void cancelTimeout() {
            ScheduledFuture<?> f = this.timeoutFuture;
            if (f != null) {
                f.cancel(false);
            }
        }
    }
}
