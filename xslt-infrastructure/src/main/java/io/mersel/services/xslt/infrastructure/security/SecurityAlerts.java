package io.mersel.services.xslt.infrastructure.security;

import io.mersel.services.xslt.infrastructure.config.SecurityAlertProperties;
import io.mersel.services.xslt.infrastructure.diagnostics.XsltMetrics;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * {@link SecurityEvents} dinleyicilerini uygulama yaşam döngüsüne bağlar: metrik, art arda deneme tespiti
 * ve webhook verildiyse Slack. Geçersiz adres, seviye ya da konu adı servisi durdurmaz, loglanır.
 */
@Component
public class SecurityAlerts {

    private static final Logger log = LoggerFactory.getLogger(SecurityAlerts.class);

    private final SecurityAlertProperties properties;
    private final XsltMetrics metrics;
    private final List<Consumer<SecurityEvent>> listeners = new ArrayList<>();
    private final String version;
    private SlackNotifier slack;

    /** @param version çalışan sürüm; Spring Boot JAR bildiriminden doldurur, geliştirmede boştur */
    public SecurityAlerts(SecurityAlertProperties properties, XsltMetrics metrics,
                          @Value("${spring.application.version:}") String version) {
        this.properties = properties;
        this.metrics = metrics;
        this.version = version;
    }

    @PostConstruct
    void start() {
        for (var type : SecurityEventType.values()) {
            // Sayaç sıfırdan başlamazsa Prometheus ilk olayı artış olarak görmez.
            metrics.registerSecurityEvent(type.name(), type.severity().name());
        }
        listeners.add(event -> metrics.recordSecurityEvent(event.type().name(), event.severity().name()));

        slack = createSlackNotifier();
        if (slack != null) {
            slack.start();
            listeners.add(slack);
        }
        // Son sırada: ürettiği olay, onu tetikleyen olaydan sonra bildirilsin.
        listeners.add(new RepeatedAttemptDetector());
        listeners.forEach(SecurityEvents::addListener);
    }

    @PreDestroy
    void stop() {
        listeners.forEach(SecurityEvents::removeListener);
        if (slack != null) {
            slack.close();
        }
    }

    private SlackNotifier createSlackNotifier() {
        String address = properties.getWebhookUrl() == null ? "" : properties.getWebhookUrl().strip();
        if (address.isEmpty()) {
            log.info("Güvenlik olayları: log ve metrik açık, Slack kapalı (XSLT_SECURITY_SLACK_WEBHOOK_URL boş)");
            return null;
        }
        URI webhook = parseWebhook(address);
        if (webhook == null) {
            log.error("XSLT_SECURITY_SLACK_WEBHOOK_URL geçerli bir https adresi değil; Slack bildirimi KAPALI");
            return null;
        }
        var selection = SlackSelection.of(properties.getMinSeverity(), properties.getInclude(), properties.getExclude());
        for (String problem : selection.problems()) {
            log.warn("xslt.security.slack ayarında tanınmayan değer yok sayıldı — {}", problem);
        }
        Duration repeat = properties.getRepeatInterval();
        if (repeat == null || repeat.isNegative() || repeat.isZero()) {
            log.warn("XSLT_SECURITY_SLACK_REPEAT_INTERVAL pozitif olmalı; 5 dakika kullanılıyor");
            repeat = Duration.ofMinutes(5);
        }
        log.info("Güvenlik olayları: log, metrik ve Slack açık — Slack'e gidecekler: {}", selection.types());
        return new SlackNotifier(webhook, selection.types(), origin(properties.getLabel(), version), repeat, metrics,
                SlackNotifier.Pace.DEFAULT);
    }

    private static String origin(String label, String version) {
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            host = "bilinmeyen";
        }
        return (label == null || label.isBlank() ? "" : "Ortam: " + SecurityEvents.clean(label.strip()) + " | ")
                + "Servis: mersel-xslt-service" + (version == null || version.isBlank() ? "" : " " + version)
                + " | Sunucu: " + host;
    }

    /** Adres gizli bilgi taşıdığı için geçersizse nedeni değeriyle loglanmaz. Düz http yalnız yerel adreste kabul edilir. */
    static URI parseWebhook(String address) {
        try {
            var uri = URI.create(address);
            boolean local = "localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost());
            boolean accepted = "https".equalsIgnoreCase(uri.getScheme())
                    || local && "http".equalsIgnoreCase(uri.getScheme());
            return accepted && uri.getHost() != null ? uri : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
