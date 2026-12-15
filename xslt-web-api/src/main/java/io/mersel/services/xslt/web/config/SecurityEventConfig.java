package io.mersel.services.xslt.web.config;

import io.mersel.services.xslt.infrastructure.security.SecurityEvents;
import io.mersel.services.xslt.web.infrastructure.ClientIpResolver;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Güvenlik olaylarına isteğin bilgilerini bağlar: kim, nereden, hangi uca, hangi yanıtla.
 * <p>
 * İstemci adresi rate limiting ile aynı kurala göre belirlenir ({@code xslt.rate-limit.behind-proxy}).
 * Proxy başlıkları o ayardan bağımsız olarak ham haliyle de yazılır; istemci bunları uydurabilir.
 */
@Configuration
public class SecurityEventConfig {

    @Bean
    FilterRegistrationBean<SecurityEventFilter> securityEventFilter(
            @Value("${xslt.rate-limit.behind-proxy:false}") boolean behindProxy) {
        var bean = new FilterRegistrationBean<>(new SecurityEventFilter(behindProxy));
        bean.addUrlPatterns("/v1/*");
        // Rate limit filtresinden önce: istek sınırı da bir olaydır.
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return bean;
    }

    static class SecurityEventFilter extends OncePerRequestFilter {

        /** Çağıranın verebileceği istek numaraları, öncelik sırasıyla. */
        private static final List<String> REQUEST_ID_HEADERS = List.of("X-Request-Id", "X-Correlation-Id");
        private static final Pattern REQUEST_ID = Pattern.compile("[A-Za-z0-9._:/+=-]{1,128}");

        /** Olduğu gibi yazılan başlıklar. Authorization ve Cookie bilerek yoktur. */
        private static final List<String> REPORTED_HEADERS = List.of(
                "X-Forwarded-For", "X-Real-IP", "Forwarded", "Via", "User-Agent", "Host", "X-Forwarded-Host",
                "Accept-Language", "traceparent");
        /** Adres taşıyan başlıklar; sorgu değerleri gizlenir. */
        private static final List<String> REPORTED_ADDRESS_HEADERS = List.of("Origin", "Referer");

        private static final Set<String> AUTHORIZATION_SCHEMES = Set.of("basic", "bearer", "digest", "negotiate");

        private final boolean behindProxy;

        SecurityEventFilter(boolean behindProxy) {
            this.behindProxy = behindProxy;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                        FilterChain filterChain) throws ServletException, IOException {
            long start = System.nanoTime();
            try (var scope = SecurityEvents.openRequest(requestId(request),
                    ClientIpResolver.resolve(request, behindProxy),
                    request.getMethod() + " " + request.getRequestURI())) {
                describe(request);
                boolean completed = false;
                try {
                    filterChain.doFilter(request, response);
                    completed = true;
                } finally {
                    String status = completed ? "HTTP " + response.getStatus() : "hata ile kesildi";
                    long durationMs = (System.nanoTime() - start) / 1_000_000;
                    SecurityEvents.detail(SecurityEvents.RESPONSE_DETAIL, () -> status + ", " + durationMs + " ms");
                }
            }
        }

        private static String requestId(HttpServletRequest request) {
            for (String header : REQUEST_ID_HEADERS) {
                String value = request.getHeader(header);
                if (value != null && REQUEST_ID.matcher(value).matches()) {
                    return value;
                }
            }
            return UUID.randomUUID().toString();
        }

        private static void describe(HttpServletRequest request) {
            SecurityEvents.detail("Bağlantı adresi", () -> request.getRemoteAddr() + ":" + request.getRemotePort());
            for (String header : REPORTED_HEADERS) {
                SecurityEvents.detail(header, () -> request.getHeader(header));
            }
            for (String header : REPORTED_ADDRESS_HEADERS) {
                SecurityEvents.detail(header, () -> {
                    String value = request.getHeader(header);
                    return value == null ? null : SecurityEvents.describe(value);
                });
            }
            SecurityEvents.detail("İçerik", () -> {
                if (request.getContentType() == null) {
                    return null;
                }
                // multipart sınır metni atılır
                String type = request.getContentType().split(";")[0];
                return request.getContentLengthLong() < 0 ? type : type + ", " + request.getContentLengthLong() + " bayt";
            });
            SecurityEvents.detail("Yetkilendirme", () -> {
                String value = request.getHeader("Authorization");
                if (value == null) {
                    return "yok";
                }
                // Şema adı olmadan gönderilen bir değer anahtarın kendisi olabilir; yalnız bilinen adlar yazılır.
                String scheme = value.split(" ")[0];
                return (AUTHORIZATION_SCHEMES.contains(scheme.toLowerCase(Locale.ROOT)) ? scheme : "var") + " (değeri yazılmaz)";
            });
        }
    }
}
