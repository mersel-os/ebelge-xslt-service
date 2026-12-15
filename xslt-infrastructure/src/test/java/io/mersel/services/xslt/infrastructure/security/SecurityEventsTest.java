package io.mersel.services.xslt.infrastructure.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@DisplayName("SecurityEvents")
class SecurityEventsTest {

    private final List<SecurityEvent> events = new CopyOnWriteArrayList<>();
    private final Consumer<SecurityEvent> listener = events::add;

    @BeforeEach
    void listen() {
        SecurityEvents.addListener(listener);
    }

    @AfterEach
    void stopListening() {
        SecurityEvents.removeListener(listener);
    }

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource(delimiter = '|', value = {
            "file:///etc/passwd | FILE_READ", "/etc/passwd | FILE_READ", "C:\\windows\\win.ini | FILE_READ",
            "\\\\sunucu\\paylasim | FILE_READ", "../../etc/passwd | FILE_READ", "jar:file:/app.jar!/x | FILE_READ",
            "http://169.254.169.254/ | NETWORK_ACCESS", "HTTPS://a.example | NETWORK_ACCESS", "ftp://a.example/x | NETWORK_ACCESS",
            "gopher://a | NETWORK_ACCESS", "ortak.xsl | UNRESOLVED_RESOURCE", "alt/ortak.xsl | UNRESOLVED_RESOURCE",
            "'' | UNRESOLVED_RESOURCE", "data:text/xml,x | UNRESOLVED_RESOURCE", "urn:x:y | UNRESOLVED_RESOURCE"})
    @DisplayName("okumanın türü adresinden çıkarılır")
    void readTypeComesFromTheAddress(String address, SecurityEventType expected) {
        assertThat(SecurityEventType.ofRead(address)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource(delimiter = '|', value = {
            "http://a.example/x/y?vkn=1234567890&b=2#z | http://a.example/x/y?vkn=…&b=…",
            "http://kullanici:parola@a.example:8080/x | http://…@a.example:8080/x",
            "https://a.example?1234567890 | https://a.example?…",
            "file:///etc/passwd | file:///etc/passwd",
            "java.util.Timer | java.util.Timer"})
    @DisplayName("adresteki sorgu değerleri ve kullanıcı bilgisi gizlenir")
    void queryValuesAndCredentialsAreHidden(String target, String expected) {
        assertThat(SecurityEvents.describe(target)).isEqualTo(expected);
    }

    @Test
    @DisplayName("satır sonu ve yön değiştirme karakterleri kayda girmez, uzun metin kesilir")
    void controlCharactersAreRemoved() {
        assertThat(SecurityEvents.clean("a\r\n{\"level\":\"INFO\"}\u202E\u2028b")).isEqualTo("a  {\"level\":\"INFO\"}  b");
        assertThat(SecurityEvents.clean("x".repeat(5000))).hasSize(SecurityEvents.MAX_TEXT_LENGTH + 1).endsWith("…");
        assertThat(SecurityEvents.describe(" ")).isEqualTo("(boş)");
    }

    @Test
    @DisplayName("olay isteğin ve şablonun bilgilerini taşır")
    void eventCarriesRequestAndTemplate() {
        try (var request = SecurityEvents.openRequest("no-1", "10.0.0.7", "POST /v1/transform")) {
            SecurityEvents.detail("User-Agent", () -> "istemci/1.0");
            SecurityEvents.detail("Boş", () -> null);
            SecurityEvents.detail("Bozuk", () -> {
                throw new IllegalStateException("okunamadı");
            });
            try (var template = SecurityEvents.openTemplate("istekle gönderilen XSLT", "abc".getBytes())) {
                SecurityEvents.report(SecurityEventType.FILE_READ, "file:///etc/passwd");
            }
            SecurityEvents.detail(SecurityEvents.RESPONSE_DETAIL, () -> "HTTP 200");
        }

        var event = events.getFirst();
        assertThat(event.severity()).isEqualTo(SecuritySeverity.HIGH);
        assertThat(event.request().id()).isEqualTo("no-1");
        assertThat(event.request().clientIp()).isEqualTo("10.0.0.7");
        assertThat(event.request().endpoint()).isEqualTo("POST /v1/transform");
        // Olaydan sonra belli olan yanıt da görünür; okunamayan ayrıntı olayı engellemez.
        assertThat(event.request().details()).containsExactly(
                java.util.Map.entry("User-Agent", "istemci/1.0"), java.util.Map.entry("Yanıt", "HTTP 200"));
        assertThat(event.template().sha256())
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThat(event.template().size()).isEqualTo(3);
    }

    @Test
    @DisplayName("olay yoksa ayrıntılar hiç hesaplanmaz")
    void detailsAreLazy() {
        var computed = new AtomicInteger();
        try (var request = SecurityEvents.openRequest("1", "ip", "GET /")) {
            SecurityEvents.detail("Özet", () -> "x" + computed.incrementAndGet());
        }
        assertThat(computed).hasValue(0);
    }

    @Test
    @DisplayName("aynı istekteki tekrar bir kez, farklı olaylar sınır kadar kaydedilir")
    void repeatsWithinARequestAreCollapsed() {
        try (var request = SecurityEvents.openRequest("1", "ip", "GET /")) {
            for (int i = 0; i < 1000; i++) {
                SecurityEvents.report(SecurityEventType.FILE_READ, "file:///a");
            }
            assertThat(events).hasSize(1);
            for (int i = 0; i < 1000; i++) {
                SecurityEvents.report(SecurityEventType.FILE_READ, "file:///b" + i);
            }
        }
        assertThat(events).hasSize(SecurityEvents.MAX_EVENTS_PER_REQUEST);

        // Sonraki istek sıfırdan başlar.
        try (var request = SecurityEvents.openRequest("2", "ip", "GET /")) {
            SecurityEvents.report(SecurityEventType.FILE_READ, "file:///a");
        }
        assertThat(events.getLast().request().id()).isEqualTo("2");
    }

    @Test
    @DisplayName("istek kapanınca bilgisi sonraki olaya taşınmaz")
    void contextDoesNotLeak() {
        try (var request = SecurityEvents.openRequest("1", "ip", "GET /");
             var template = SecurityEvents.openTemplate("şablon")) {
            assertThat(events).isEmpty();
        }
        SecurityEvents.report(SecurityEventType.FILE_READ, "file:///a");

        assertThat(events.getFirst().request()).isNull();
        assertThat(events.getFirst().template()).isNull();
    }

    @Test
    @DisplayName("hata veren dinleyici çağıranı ve diğer dinleyicileri etkilemez")
    void listenerFailureIsContained() {
        Consumer<SecurityEvent> broken = event -> {
            throw new IllegalStateException("bozuk dinleyici");
        };
        SecurityEvents.removeListener(listener);
        SecurityEvents.addListener(broken);
        SecurityEvents.addListener(listener);
        try {
            assertThatCode(() -> SecurityEvents.report(SecurityEventType.XXE, null)).doesNotThrowAnyException();
            assertThat(events).hasSize(1);
        } finally {
            SecurityEvents.removeListener(broken);
        }
    }

    @Test
    @DisplayName("aynı adresten 5 farklı yüksek seviye deneme kritik olay üretir; aynı denemenin tekrarı üretmez")
    void repeatedDistinctAttemptsEscalate() {
        var detector = new RepeatedAttemptDetector();
        SecurityEvents.addListener(detector);
        try {
            for (int i = 0; i < 50; i++) {
                attempt("10.0.0.1", "http://kapali.example/ortak.xsl");
            }
            for (int i = 0; i < 4; i++) {
                attempt("10.0.0.2", "file:///" + i);
            }
            assertThat(events).extracting(SecurityEvent::type).doesNotContain(SecurityEventType.REPEATED_ATTEMPTS);

            for (int i = 4; i < 20; i++) {
                attempt("10.0.0.2", "file:///" + i);
            }
            assertThat(events).filteredOn(event -> event.type() == SecurityEventType.REPEATED_ATTEMPTS)
                    .singleElement()
                    .satisfies(event -> assertThat(event.target()).isEqualTo("10.0.0.2"));
        } finally {
            SecurityEvents.removeListener(detector);
        }
    }

    private static void attempt(String ip, String target) {
        try (var request = SecurityEvents.openRequest("1", ip, "POST /v1/transform")) {
            SecurityEvents.reportRead(target);
        }
    }
}
