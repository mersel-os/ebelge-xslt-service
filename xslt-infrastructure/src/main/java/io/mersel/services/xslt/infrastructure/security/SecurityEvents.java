package io.mersel.services.xslt.infrastructure.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Engellenen davranışların tek kayıt noktası.
 * <p>
 * Engelin uygulandığı yerden çağrılır; bu yüzden şablon hatayı {@code xsl:try} ile gizlese ya da engel
 * hiç hata üretmese de (ortam değişkeni boş döner, harici entity boş kalır) olay kaydedilir. Her olay
 * log'a yazılır, ardından {@link #addListener dinleyicilere} (metrik, Slack) verilir.
 * <p>
 * Sandbox kodu Saxon'un geri çağırmalarından oluştuğu ve istek bilgisine ulaşamadığı için sınıf statiktir;
 * isteğin ve şablonun bilgisi iş parçacığına bağlı tutulur.
 * <p>
 * Kayda parola, token ve belge içeriği girmez. Bir şablon belgedeki veriyi ağ adresine ekleyebildiğinden
 * ({@code doc(concat('http://…?vkn=', …))}) adreslerdeki sorgu değerleri gizlenir.
 */
public final class SecurityEvents {

    private static final Logger log = LoggerFactory.getLogger(SecurityEvents.class);

    static final int MAX_TEXT_LENGTH = 300;

    /** İsteğin sonunda eklenen ayrıntının adı (durum kodu ve süre); yoksa istek hâlâ sürüyordur. */
    public static final String RESPONSE_DETAIL = "Yanıt";

    /** Tek istekte ayrı ayrı kaydedilen en çok farklı olay; kalanı isteğin sonunda sayı olarak yazılır. */
    static final int MAX_EVENTS_PER_REQUEST = 20;

    private static final Pattern NETWORK_ADDRESS = Pattern.compile(
            "^((?:jar:)?[a-zA-Z][a-zA-Z0-9+.-]*)://([^/?#]+)([^?#]*)(?:\\?([^#]*))?(?:#.*)?$", Pattern.DOTALL);

    private static final List<Consumer<SecurityEvent>> LISTENERS = new CopyOnWriteArrayList<>();
    private static final ThreadLocal<Context> CURRENT = new ThreadLocal<>();

    private SecurityEvents() {
    }

    /** İş parçacığına bağlanan bilgiyi geri alır. */
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }

    /** Bu iş parçacığındaki olayları, kapatılana kadar verilen HTTP isteğine bağlar. */
    public static Scope openRequest(String id, String clientIp, String endpoint) {
        return open(new Context(new SecurityEvent.Request(clean(id), clean(clientIp), clean(endpoint))));
    }

    /**
     * Açık isteğe, olaylarla birlikte yazılacak bir ayrıntı ekler. Değer yalnızca istekte bir olay olursa
     * hesaplanır; boş ya da {@code null} değer yazılmaz. Açık istek yoksa etkisizdir.
     */
    public static void detail(String name, Supplier<String> value) {
        Context context = CURRENT.get();
        if (context != null && context.request != null) {
            context.addDetail(name, value);
        }
    }

    /** @see #openTemplate(String, byte[]) */
    public static Scope openTemplate(String source) {
        return openTemplate(source, null);
    }

    /**
     * Bundan sonraki olayları verilen şablona bağlar. Bir istek açıksa şablon, isteğin sonuna ya da başka
     * bir şablon açılana kadar geçerlidir: üretilen HTML'in temizlenmesi de o şablona yazılır.
     *
     * @param content istekle ya da belgeyle gelen şablonun içeriği; parmak izi için kullanılır, kaydedilmez
     */
    public static Scope openTemplate(String source, byte[] content) {
        Context context = CURRENT.get();
        if (context != null) {
            context.use(source, content);
            return () -> { };
        }
        context = new Context(null);
        context.use(source, content);
        return open(context);
    }

    private static Scope open(Context context) {
        Context previous = CURRENT.get();
        CURRENT.set(context);
        return () -> {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
            if (context.suppressed > 0) {
                log.warn("Aynı istekte {} güvenlik olayı daha engellendi (tekrarlar ve ilk {} farklı olaydan sonrası){}",
                        context.suppressed, MAX_EVENTS_PER_REQUEST,
                        context.request != null ? " | no: " + context.request.id() : "");
            }
        };
    }

    /** Engellenen bir okumayı, türünü adresinden çıkararak kaydeder. */
    public static void reportRead(String uri) {
        report(SecurityEventType.ofRead(uri), uri);
    }

    /**
     * Olayı kaydeder. Aynı istekteki tekrarlar bir kez kaydedilir. Hiçbir durumda hata fırlatmaz:
     * kayıt ya da bildirim sorunu dönüşümü etkilemez.
     */
    public static void report(SecurityEventType type, String target) {
        try {
            String shown = describe(target);
            Context context = CURRENT.get();
            if (context != null && !context.isNew(type, shown)) {
                return;
            }
            var event = new SecurityEvent(Instant.now(), type, shown,
                    context != null ? context.request() : null,
                    context != null ? context.template() : null);
            write(event);
            for (var listener : LISTENERS) {
                notify(listener, event);
            }
        } catch (RuntimeException e) {
            log.error("Güvenlik olayı kaydedilemedi: {}", type, e);
        }
    }

    public static void addListener(Consumer<SecurityEvent> listener) {
        LISTENERS.add(listener);
    }

    public static void removeListener(Consumer<SecurityEvent> listener) {
        LISTENERS.remove(listener);
    }

    private static void notify(Consumer<SecurityEvent> listener, SecurityEvent event) {
        try {
            listener.accept(event);
        } catch (RuntimeException e) {
            log.error("Güvenlik olayı dinleyicisi hata verdi: {}", event.type(), e);
        }
    }

    private static void write(SecurityEvent event) {
        var message = new StringBuilder("Güvenlik olayı: ").append(event.type().title())
                .append(" | tür: ").append(event.type())
                .append(" | seviye: ").append(event.severity())
                .append(" | hedef: ").append(event.target());
        var entry = log.atWarn()
                .addKeyValue("securityEvent", event.type().name())
                .addKeyValue("securitySeverity", event.severity().name())
                .addKeyValue("securityTarget", event.target());
        if (event.template() != null) {
            message.append(" | şablon: ").append(event.template().source());
            entry = entry.addKeyValue("templateSource", event.template().source());
            if (event.template().sha256() != null) {
                message.append(" (").append(event.template().size()).append(" bayt, sha256:")
                        .append(event.template().sha256()).append(")");
                entry = entry.addKeyValue("templateSha256", event.template().sha256());
            }
        }
        if (event.request() != null) {
            var details = event.request().details();
            message.append(" | istek: ").append(event.request().endpoint())
                    .append(" | no: ").append(event.request().id())
                    .append(" | ip: ").append(event.request().clientIp());
            details.forEach((name, value) -> message.append(" | ").append(name).append(": ").append(value));
            entry = entry.addKeyValue("endpoint", event.request().endpoint())
                    .addKeyValue("requestId", event.request().id())
                    .addKeyValue("clientIp", event.request().clientIp())
                    .addKeyValue("requestDetails", details);
        }
        entry.log("{}", message);
    }

    /**
     * Hedefi kayda uygun hale getirir: ağ adresindeki kullanıcı bilgisi ve sorgu değerleri gizlenir,
     * metin temizlenip kısaltılır.
     */
    public static String describe(String target) {
        if (target == null || target.isBlank()) {
            return "(boş)";
        }
        var address = NETWORK_ADDRESS.matcher(target.strip());
        if (!address.matches()) {
            return clean(target.strip());
        }
        String authority = address.group(2);
        int user = authority.lastIndexOf('@');
        String server = user < 0 ? authority : "…@" + authority.substring(user + 1);
        String query = address.group(4) == null ? "" : "?" + Arrays.stream(address.group(4).split("&"))
                .limit(20)
                .map(parameter -> parameter.contains("=") ? parameter.substring(0, parameter.indexOf('=') + 1) + "…" : "…")
                .collect(Collectors.joining("&"));
        return clean(address.group(1) + "://" + server + address.group(3) + query);
    }

    /** Kontrol ve biçim karakterlerini (satır sonu, yön değiştirme işaretleri) boşluğa çevirir, uzun metni keser. */
    public static String clean(String text) {
        if (text == null) {
            return "-";
        }
        int[] codePoints = text.codePoints().limit(MAX_TEXT_LENGTH + 1L).toArray();
        var cleaned = new StringBuilder();
        for (int i = 0; i < Math.min(codePoints.length, MAX_TEXT_LENGTH); i++) {
            cleaned.appendCodePoint(switch (Character.getType(codePoints[i])) {
                case Character.CONTROL, Character.FORMAT, Character.SURROGATE,
                     Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> ' ';
                default -> codePoints[i];
            });
        }
        return codePoints.length > MAX_TEXT_LENGTH ? cleaned.append('…').toString() : cleaned.toString();
    }

    /** İçeriğin onaltılık SHA-256 özeti. */
    public static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }

    /** Bir isteğin ya da istek dışı bir derlemenin bilgisi; yalnız kendi iş parçacığından kullanılır. */
    private static final class Context {
        private final SecurityEvent.Request request;
        private final Map<String, Supplier<String>> details = new LinkedHashMap<>();
        private final Set<String> seen = new HashSet<>();
        private int suppressed;
        private String source;
        private byte[] content;
        private SecurityEvent.Template template;

        Context(SecurityEvent.Request request) {
            this.request = request;
        }

        void use(String source, byte[] content) {
            this.source = source;
            this.content = content;
            this.template = null;
        }

        void addDetail(String name, Supplier<String> value) {
            details.put(name, value);
            if (!seen.isEmpty()) {
                // İstekte bir olay oldu: bildirim henüz gitmediyse bu bilgiyi de taşısın.
                resolveDetails();
            }
        }

        private void resolveDetails() {
            details.forEach((name, supplier) -> {
                try {
                    String value = supplier.get();
                    if (value != null && !value.isBlank()) {
                        request.put(name, clean(value));
                    }
                } catch (RuntimeException e) {
                    log.debug("Güvenlik olayı ayrıntısı okunamadı: {}", name, e);
                }
            });
            details.clear();
        }

        boolean isNew(SecurityEventType type, String target) {
            String key = type.name() + '|' + target;
            if (seen.contains(key) || seen.size() >= MAX_EVENTS_PER_REQUEST) {
                suppressed++;
                return false;
            }
            return seen.add(key);
        }

        SecurityEvent.Request request() {
            if (request != null) {
                resolveDetails();
            }
            return request;
        }

        /** Parmak izi yalnız bir olay olduğunda hesaplanır. */
        SecurityEvent.Template template() {
            if (template == null && source != null) {
                template = content == null
                        ? new SecurityEvent.Template(clean(source), null, 0)
                        : new SecurityEvent.Template(clean(source), sha256(content), content.length);
            }
            return template;
        }
    }
}
