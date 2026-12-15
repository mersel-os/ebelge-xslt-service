package io.mersel.services.xslt.infrastructure.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Aynı adresten kısa sürede birden çok <em>farklı</em> yüksek seviye deneme gelirse
 * {@link SecurityEventType#REPEATED_ATTEMPTS} olayı üretir.
 * <p>
 * Aynı denemenin tekrarı sayılmaz: harici adres isteyen bozuk bir şablonla kesilen her fatura aynı olayı üretir.
 */
final class RepeatedAttemptDetector implements Consumer<SecurityEvent> {

    static final int THRESHOLD = 5;
    static final Duration WINDOW = Duration.ofMinutes(10);

    /** Adres → penceredeki farklı olaylar. Süre ilk olaydan başlar. */
    private final Cache<String, Set<String>> attempts = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterWrite(WINDOW)
            .build();

    @Override
    public void accept(SecurityEvent event) {
        if (event.request() == null || event.severity().compareTo(SecuritySeverity.HIGH) < 0
                || event.type() == SecurityEventType.REPEATED_ATTEMPTS) {
            return;
        }
        Set<String> distinct = attempts.get(event.request().clientIp(), ip -> new HashSet<>());
        boolean reached;
        synchronized (distinct) {
            // Eşikten sonrası tutulmaz: pencere başına tek olay üretilir, küme büyümez.
            reached = distinct.size() < THRESHOLD && distinct.add(event.key()) && distinct.size() == THRESHOLD;
        }
        if (reached) {
            SecurityEvents.report(SecurityEventType.REPEATED_ATTEMPTS, event.request().clientIp());
        }
    }
}
