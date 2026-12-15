package io.mersel.services.xslt.infrastructure.security;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Engellenen tek bir davranış.
 *
 * @param time     olayın zamanı
 * @param type     olayın türü
 * @param target   istenen dosya, adres, değişken ya da sınıf; {@link SecurityEvents} tarafından kısaltılmıştır
 * @param request  olayı getiren HTTP isteği; istek dışında (açılış, reload) {@code null}
 * @param template olay sırasında kullanılan XSLT ya da Schematron; bilinmiyorsa {@code null}
 */
public record SecurityEvent(Instant time, SecurityEventType type, String target, Request request, Template template) {

    /**
     * Olayı getiren istek. Aynı isteğin bütün olayları bu nesneyi paylaşır; yanıt kodu gibi sonradan
     * belli olan ayrıntılar, bildirim gönderilene kadar eklenebilir.
     */
    public static final class Request {
        private final String id;
        private final String clientIp;
        private final String endpoint;
        private final Map<String, String> details = new LinkedHashMap<>();

        Request(String id, String clientIp, String endpoint) {
            this.id = id;
            this.clientIp = clientIp;
            this.endpoint = endpoint;
        }

        /** Çağıranın gönderdiği ya da servisin ürettiği istek numarası. */
        public String id() {
            return id;
        }

        public String clientIp() {
            return clientIp;
        }

        /** HTTP metodu ve yol. */
        public String endpoint() {
            return endpoint;
        }

        /** İsteğin diğer bilgileri (bağlantı adresi, istemci, belge, yanıt), eklendikleri sırayla. */
        public Map<String, String> details() {
            synchronized (details) {
                return new LinkedHashMap<>(details);
            }
        }

        void put(String name, String value) {
            synchronized (details) {
                details.put(name, value);
            }
        }
    }

    /**
     * @param source şablonun nereden geldiği
     * @param sha256 istekle ya da belgeyle gelen şablonun SHA-256 özeti (onaltılık); sunucudaki şablonlarda {@code null}
     * @param size   aynı şablonun bayt cinsinden boyutu; sunucudaki şablonlarda {@code 0}
     */
    public record Template(String source, String sha256, int size) {
    }

    public SecuritySeverity severity() {
        return type.severity();
    }

    /** Aynı denemenin tekrarlarını birleştiren anahtar. */
    String key() {
        return type.name() + '|' + target;
    }
}
