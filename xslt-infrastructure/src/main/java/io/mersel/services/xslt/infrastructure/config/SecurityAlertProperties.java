package io.mersel.services.xslt.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Engellenen davranışların Slack'e bildirilmesi ({@code xslt.security.slack}).
 * <ul>
 *   <li>{@code webhook-url} — Slack incoming webhook adresi; boşsa bildirim kapalıdır. Gizli bilgidir, loglanmaz</li>
 *   <li>{@code min-severity} — bildirilecek en düşük seviye: LOW, MEDIUM, HIGH, CRITICAL; OFF ise yalnız
 *       {@code include} listesi bildirilir (varsayılan: LOW)</li>
 *   <li>{@code include} — seviyesine bakılmadan bildirilecek konu ya da olay türleri, virgülle ayrılmış</li>
 *   <li>{@code exclude} — hiç bildirilmeyecek konu ya da olay türleri, virgülle ayrılmış; {@code include}'a üstün gelir</li>
 *   <li>{@code label} — mesajda görünen ortam adı, örneğin {@code prod}; boşsa yalnız sunucu adı yazılır</li>
 *   <li>{@code repeat-interval} — aynı olayın tekrarları için ilk özet aralığı (varsayılan: 5 dakika).
 *       Süre olarak okunamayan bir değerle uygulama başlamaz</li>
 * </ul>
 */
@ConfigurationProperties(prefix = "xslt.security.slack")
public class SecurityAlertProperties {

    private String webhookUrl = "";
    private String minSeverity = "LOW";
    private String include = "";
    private String exclude = "";
    private String label = "";
    private Duration repeatInterval = Duration.ofMinutes(5);

    public String getWebhookUrl() {
        return webhookUrl;
    }

    public void setWebhookUrl(String webhookUrl) {
        this.webhookUrl = webhookUrl;
    }

    public String getMinSeverity() {
        return minSeverity;
    }

    public void setMinSeverity(String minSeverity) {
        this.minSeverity = minSeverity;
    }

    public String getInclude() {
        return include;
    }

    public void setInclude(String include) {
        this.include = include;
    }

    public String getExclude() {
        return exclude;
    }

    public void setExclude(String exclude) {
        this.exclude = exclude;
    }

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }

    public Duration getRepeatInterval() {
        return repeatInterval;
    }

    public void setRepeatInterval(Duration repeatInterval) {
        this.repeatInterval = repeatInterval;
    }
}
