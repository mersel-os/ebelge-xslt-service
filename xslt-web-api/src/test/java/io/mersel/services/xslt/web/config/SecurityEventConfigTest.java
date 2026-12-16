package io.mersel.services.xslt.web.config;

import io.mersel.services.xslt.infrastructure.diagnostics.XsltMetrics;
import io.mersel.services.xslt.infrastructure.security.SecurityEvent;
import io.mersel.services.xslt.infrastructure.security.SecurityEventType;
import io.mersel.services.xslt.infrastructure.security.SecurityEvents;
import io.mersel.services.xslt.web.infrastructure.SecurityEventDetails;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Güvenlik olaylarının istek bilgisi")
class SecurityEventConfigTest {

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

    private static final FilterChain BLOCKED_READ = (request, response) -> {
        SecurityEvents.report(SecurityEventType.FILE_READ, "file:///etc/passwd");
        ((MockHttpServletResponse) response).setStatus(422);
    };

    @Test
    @DisplayName("IP, proxy ve istemci başlıkları, yanıt yazılır; token ve çerez yazılmaz")
    void requestIsDescribed() throws Exception {
        var request = request();
        request.addHeader("X-Request-Id", "etv2-7f3a");
        request.addHeader("X-Forwarded-For", "203.0.113.9, 10.0.0.1");
        request.addHeader("User-Agent", "istemci/2.1");
        request.addHeader("Referer", "https://panel.example/fatura?token=GIZLI-TOKEN");
        request.addHeader("Authorization", "Bearer GIZLI-TOKEN");
        request.addHeader("Cookie", "oturum=GIZLI-TOKEN");

        run(false, request, BLOCKED_READ);

        var captured = events.getFirst().request();
        assertThat(captured.id()).isEqualTo("etv2-7f3a");
        assertThat(captured.clientIp()).isEqualTo("10.9.8.7");
        assertThat(captured.endpoint()).isEqualTo("POST /v1/transform");
        assertThat(captured.details())
                .containsEntry("Bağlantı adresi", "10.9.8.7:5555")
                .containsEntry("X-Forwarded-For", "203.0.113.9, 10.0.0.1")
                .containsEntry("User-Agent", "istemci/2.1")
                .containsEntry("Referer", "https://panel.example/fatura?token=…")
                .containsEntry("Yetkilendirme", "Bearer (değeri yazılmaz)")
                .hasEntrySatisfying("Yanıt", value -> assertThat(value).startsWith("HTTP 422, "));
        assertThat(captured.details().toString()).doesNotContain("GIZLI-TOKEN");
    }

    @Test
    @DisplayName("şema adı olmadan gönderilen yetkilendirme değeri yazılmaz")
    void bareAuthorizationValueIsHidden() throws Exception {
        var request = request();
        request.addHeader("Authorization", "GIZLI-TOKEN");

        run(false, request, BLOCKED_READ);

        assertThat(events.getFirst().request().details()).containsEntry("Yetkilendirme", "var (değeri yazılmaz)");
    }

    @Test
    @DisplayName("proxy arkasında istemci IP'si X-Forwarded-For'dan alınır")
    void clientIpBehindProxy() throws Exception {
        var request = request();
        request.addHeader("X-Forwarded-For", "203.0.113.9, 10.0.0.1");

        run(true, request, BLOCKED_READ);

        assertThat(events.getFirst().request().clientIp()).isEqualTo("203.0.113.9");
    }

    @Test
    @DisplayName("geçersiz istek numarası kullanılmaz, yenisi üretilir")
    void invalidRequestIdIsReplaced() throws Exception {
        var request = request();
        request.addHeader("X-Request-Id", "a\" sahte | ip: 1.1.1.1");

        run(false, request, BLOCKED_READ);

        assertThat(events.getFirst().request().id()).matches("[0-9a-f-]{36}");
    }

    @Test
    @DisplayName("istek hatayla kesilse de bilgisi sonraki isteğe taşınmaz")
    void contextIsClearedOnFailure() {
        assertThatThrownBy(() -> run(false, request(), (request, response) -> {
            throw new IllegalStateException("hata");
        })).isInstanceOf(IllegalStateException.class);

        SecurityEvents.report(SecurityEventType.FILE_READ, "file:///a");
        assertThat(events.getFirst().request()).isNull();
    }

    @Test
    @DisplayName("belgeden yalnız ETTN ve belge numarası alınır")
    void documentIsIdentified() throws Exception {
        var document = new MockMultipartFile("document", "fatura.xml", "text/xml", """
                <Invoice xmlns:cbc="urn:c"><cbc:CustomizationID>TR1.2</cbc:CustomizationID>
                <cbc:ID>ABC2026000000123</cbc:ID><cbc:UUID>0B7C1F2E-1111-4222-8333-123456789ABC</cbc:UUID>
                <cbc:Name>GIZLI-ALICI</cbc:Name></Invoice>""".getBytes(StandardCharsets.UTF_8));

        run(false, request(), (request, response) -> {
            SecurityEventDetails.describeDocument(document);
            SecurityEvents.report(SecurityEventType.XXE, "file:///etc/passwd");
        });

        var details = events.getFirst().request().details();
        assertThat(details).containsEntry("ETTN", "0B7C1F2E-1111-4222-8333-123456789ABC")
                .containsEntry("Belge no", "ABC2026000000123")
                .containsEntry("Belge dosyası", "fatura.xml (" + document.getSize() + " bayt)")
                .containsKey("Belge SHA-256");
        assertThat(details.toString()).doesNotContain("GIZLI-ALICI");
    }

    @Test
    @DisplayName("hatalı giriş, kilitlenme ve yetkisiz yönetici isteği kaydedilir; parola yazılmaz")
    void adminEvents() throws Exception {
        var auth = new AuthService(new XsltMetrics(new SimpleMeterRegistry()), new MockEnvironment());
        ReflectionTestUtils.setField(auth, "adminUsername", "yonetici");
        ReflectionTestUtils.setField(auth, "adminPassword", "dogru");
        ReflectionTestUtils.setField(auth, "tokenExpiryHours", 1);
        ReflectionTestUtils.setField(auth, "tokenCacheMaxSize", 10);
        auth.init();

        assertThat(auth.login("yonetici", "dogru")).isNotNull();
        assertThat(events).isEmpty();
        for (int i = 0; i < 6; i++) {
            auth.login("yonetici", "GIZLI-PAROLA");
        }
        new AdminAuthInterceptor(auth).preHandle(new MockHttpServletRequest("POST", "/v1/admin/assets/reload"),
                new MockHttpServletResponse(), null);

        assertThat(events).extracting(SecurityEvent::type).containsExactly(
                SecurityEventType.ADMIN_LOGIN_FAILED, SecurityEventType.ADMIN_LOGIN_FAILED, SecurityEventType.ADMIN_LOGIN_FAILED,
                SecurityEventType.ADMIN_LOGIN_FAILED, SecurityEventType.ADMIN_LOGIN_FAILED,
                SecurityEventType.ADMIN_LOGIN_LOCKED, SecurityEventType.ADMIN_UNAUTHORIZED);
        assertThat(events.toString()).doesNotContain("GIZLI-PAROLA");
        assertThat(events.getLast().target()).isEqualTo("POST /v1/admin/assets/reload (token yok)");
    }

    @Test
    @DisplayName("istek sınırı pencere başına bir kez kaydedilir")
    void rateLimitIsRecordedOnce() throws Exception {
        var filter = new RateLimitConfig.RateLimitFilter(true, 2, 2, false, new XsltMetrics(new SimpleMeterRegistry()));
        for (int i = 0; i < 10; i++) {
            run(false, request(), (request, response) -> filter.doFilter(request, response, (a, b) -> { }));
        }

        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.type()).isEqualTo(SecurityEventType.RATE_LIMITED);
            assertThat(event.request().clientIp()).isEqualTo("10.9.8.7");
        });
    }

    private static MockHttpServletRequest request() {
        var request = new MockHttpServletRequest("POST", "/v1/transform");
        request.setRemoteAddr("10.9.8.7");
        request.setRemotePort(5555);
        return request;
    }

    private static void run(boolean behindProxy, MockHttpServletRequest request, FilterChain chain) throws Exception {
        new SecurityEventConfig.SecurityEventFilter(behindProxy).doFilter(request, new MockHttpServletResponse(), chain);
    }
}
