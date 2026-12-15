package io.mersel.services.xslt.infrastructure.security;

import java.util.Locale;
import java.util.regex.Pattern;

import static io.mersel.services.xslt.infrastructure.security.SecuritySeverity.CRITICAL;
import static io.mersel.services.xslt.infrastructure.security.SecuritySeverity.HIGH;
import static io.mersel.services.xslt.infrastructure.security.SecuritySeverity.LOW;
import static io.mersel.services.xslt.infrastructure.security.SecuritySeverity.MEDIUM;
import static io.mersel.services.xslt.infrastructure.security.SecurityTopic.ADMIN;
import static io.mersel.services.xslt.infrastructure.security.SecurityTopic.HTML;
import static io.mersel.services.xslt.infrastructure.security.SecurityTopic.TEMPLATE;
import static io.mersel.services.xslt.infrastructure.security.SecurityTopic.TRAFFIC;
import static io.mersel.services.xslt.infrastructure.security.SecurityTopic.XML;

/**
 * Servisin engellediği davranışlar.
 * <p>
 * Olay, bir şeyin engellendiğini söyler; saldırı olduğunu söylemez. Düşük seviyedekiler sıradan bir
 * şablondan da gelebilir (örneğin sayfaya bir CDN script'i ekleyen tasarım).
 */
public enum SecurityEventType {

    EXTERNAL_SCRIPT(LOW, HTML, "Harici script çıktıdan kaldırıldı"),
    SCRIPT_API(LOW, HTML, "İzin verilmeyen script çıktıdan kaldırıldı"),
    ACTIVE_HTML(LOW, HTML, "Etkin HTML içeriği çıktıdan kaldırıldı"),
    UNKNOWN_DTD(LOW, XML, "Bilinmeyen harici DTD açılmadı"),
    DOCTYPE_REJECTED(LOW, XML, "DOCTYPE içeren belge reddedildi"),
    UNRESOLVED_RESOURCE(LOW, TEMPLATE, "Şablonun istediği ek dosya açılmadı"),
    RATE_LIMITED(LOW, TRAFFIC, "İstek sınırı aşıldı"),
    ADMIN_UNAUTHORIZED(LOW, ADMIN, "Yönetici ucuna yetkisiz istek reddedildi"),

    ENVIRONMENT_READ(MEDIUM, TEMPLATE, "Ortam değişkeni okuma engellendi"),
    JVM_PROPERTY_READ(MEDIUM, TEMPLATE, "Java özelliği okuma engellendi"),
    ADMIN_LOGIN_FAILED(MEDIUM, ADMIN, "Hatalı yönetici girişi"),

    FILE_READ(HIGH, TEMPLATE, "Dosya okuma engellendi"),
    NETWORK_ACCESS(HIGH, TEMPLATE, "Ağ erişimi engellendi"),
    FILE_WRITE(HIGH, TEMPLATE, "Dosyaya yazma engellendi"),
    XXE(HIGH, XML, "XML içinden harici kaynak okuma engellendi (XXE)"),
    ENTITY_BOMB(HIGH, XML, "Aşırı entity genişlemesi durduruldu"),
    FORBIDDEN_FUNCTION(HIGH, TEMPLATE, "Kapalı fonksiyon çağrısı engellendi"),
    PATH_TRAVERSAL(HIGH, ADMIN, "Asset dizini dışına çıkma engellendi"),
    ADMIN_LOGIN_LOCKED(HIGH, ADMIN, "Yönetici girişi geçici olarak kilitli"),

    JAVA_CODE(CRITICAL, TEMPLATE, "Java sınıfı yükleme engellendi"),
    REPEATED_ATTEMPTS(CRITICAL, TRAFFIC, "Aynı adresten art arda yüksek seviye deneme");

    private static final Pattern SCHEME = Pattern.compile("^([a-zA-Z][a-zA-Z0-9+.-]+):");

    private final SecuritySeverity severity;
    private final SecurityTopic topic;
    private final String title;

    SecurityEventType(SecuritySeverity severity, SecurityTopic topic, String title) {
        this.severity = severity;
        this.topic = topic;
        this.title = title;
    }

    public SecuritySeverity severity() {
        return severity;
    }

    public SecurityTopic topic() {
        return topic;
    }

    public String title() {
        return title;
    }

    /**
     * Engellenen bir okuma isteğinin türünü adresinden çıkarır. Göreli bir ad ({@code xsl:import href="ortak.xsl"})
     * çoğunlukla eksik gönderilmiş bir şablondur, dosya sistemini okuma denemesi sayılmaz.
     */
    public static SecurityEventType ofRead(String uri) {
        if (uri == null || uri.isBlank()) {
            return UNRESOLVED_RESOURCE;
        }
        String address = uri.strip();
        var scheme = SCHEME.matcher(address);
        if (!scheme.find()) {
            boolean absolute = address.startsWith("/") || address.startsWith("\\") || address.matches("^[a-zA-Z]:.*");
            return absolute || address.contains("..") ? FILE_READ : UNRESOLVED_RESOURCE;
        }
        return switch (scheme.group(1).toLowerCase(Locale.ROOT)) {
            case "file", "jar", "classpath" -> FILE_READ;
            case "data", "urn", "about" -> UNRESOLVED_RESOURCE;
            default -> NETWORK_ACCESS;
        };
    }
}
