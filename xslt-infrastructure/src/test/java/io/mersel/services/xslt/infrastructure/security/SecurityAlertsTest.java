package io.mersel.services.xslt.infrastructure.security;

import io.mersel.services.xslt.infrastructure.config.SecurityAlertProperties;
import io.mersel.services.xslt.infrastructure.diagnostics.XsltMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@DisplayName("SecurityAlerts")
class SecurityAlertsTest {

    @Test
    @DisplayName("Slack ayarı olmadan metrik sayılır; bütün türler sıfırdan yayımlanır")
    void metricsWorkWithoutSlack() {
        var registry = new SimpleMeterRegistry();
        var alerts = new SecurityAlerts(new SecurityAlertProperties(), new XsltMetrics(registry), "");
        alerts.start();
        try {
            assertThat(registry.find("xslt_security_events_total").counters()).hasSize(SecurityEventType.values().length);
            SecurityEvents.report(SecurityEventType.XXE, "file:///etc/passwd");
        } finally {
            alerts.stop();
        }
        SecurityEvents.report(SecurityEventType.XXE, "file:///etc/passwd");

        // Durdurulduktan sonraki olay sayılmaz.
        assertThat(registry.get("xslt_security_events_total").tag("type", "XXE").tag("severity", "HIGH").counter().count())
                .isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://hooks.example/x", "hooks.slack.com/x", "https://", "bir sey", "file:///etc/passwd",
            "http://localhost.kotu.example/x"})
    @DisplayName("https olmayan webhook kabul edilmez, servis yine açılır")
    void invalidWebhookDisablesSlackOnly(String address) {
        assertThat(SecurityAlerts.parseWebhook(address)).isNull();

        var properties = new SecurityAlertProperties();
        properties.setWebhookUrl(address);
        var alerts = new SecurityAlerts(properties, new XsltMetrics(new SimpleMeterRegistry()), "");
        assertThatCode(alerts::start).doesNotThrowAnyException();
        alerts.stop();
    }

    @Test
    @DisplayName("https ve yerel http kabul edilir")
    void validWebhooks() {
        assertThat(SecurityAlerts.parseWebhook("https://hooks.slack.com/services/T/B/x")).isNotNull();
        assertThat(SecurityAlerts.parseWebhook("http://127.0.0.1:8080/x")).isNotNull();
    }
}
