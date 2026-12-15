package io.mersel.services.xslt.web.infrastructure;

import jakarta.servlet.http.HttpServletRequest;

/**
 * İstemci IP adresini çözümler.
 * <p>
 * {@code behindProxy=false} (varsayılan): TCP bağlantısının uzak adresi kullanılır.
 * Header'lar tamamen yok sayılır — saldırganın sahte X-Forwarded-For ile
 * rate limiting'i atlatması engellenir.
 * <p>
 * {@code behindProxy=true}: Güvenilir reverse proxy arkasında çalışırken
 * X-Forwarded-For (ilk IP) → X-Real-IP → remoteAddr sırasıyla çözümlenir.
 */
public final class ClientIpResolver {

    private ClientIpResolver() {
    }

    public static String resolve(HttpServletRequest request, boolean behindProxy) {
        if (!behindProxy) {
            return request.getRemoteAddr();
        }
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            return xff.split(",")[0].trim();
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        return request.getRemoteAddr();
    }
}
