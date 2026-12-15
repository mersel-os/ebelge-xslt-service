package io.mersel.services.xslt.infrastructure.security;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.mersel.services.xslt.infrastructure.diagnostics.XsltMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Güvenlik olaylarını Slack'e (ya da aynı biçimi kabul eden bir webhook'a) gönderir.
 * <p>
 * Olayı bildiren iş parçacığı yalnızca sınırlı bir kuyruğa yazar; gönderme tek bir arka plan iş
 * parçacığındadır. Slack yavaşlasa ya da kapalı olsa da istekler beklemez.
 * <ul>
 *   <li>Bir olay (tür + hedef) ilk görüldüğünde hemen bildirilir. Birkaç saniye içinde gelenler aynı mesajda toplanır.</li>
 *   <li>Tekrarları sayılır ve özet olarak gönderilir. Olay sürdükçe özetler seyrekleşir ({@link #interval}).
 *       Bir aralık boyunca hiç görülmezse sonraki deneme yeniden hemen bildirilir.</li>
 *   <li>Slack'e ulaşılamazsa olaylar bekletilir ve artan aralıklarla yeniden denenir.</li>
 * </ul>
 * Webhook adresi yetki taşır: log'a ve hata mesajına yazılmaz.
 */
final class SlackNotifier implements Consumer<SecurityEvent>, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(SlackNotifier.class);

    private static final int QUEUE_CAPACITY = 1000;
    static final int MAX_TRACKED_ALERTS = 1000;
    private static final int MAX_TRACKED_VALUES = 50;
    private static final int MAX_LISTED_ADDRESSES = 10;
    static final int MAX_ALERTS_PER_MESSAGE = 5;
    /** Slack sınırı 3000; kaçışlanmış en uzun satır ({@link SecurityEvents#MAX_TEXT_LENGTH} × 5) bunun altındadır. */
    static final int MAX_SECTION_LENGTH = 2900;
    /** Slack bir mesajda en çok 50 blok kabul eder; aşan ayrıntılar yalnız log'da kalır. */
    private static final int MAX_SECTIONS_PER_REQUEST = 8;

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration CLOSE_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration MAX_RETRY_DELAY = Duration.ofMinutes(10);

    /** Aynı anda gelen olayların tek mesajda toplanması ve iki mesaj arasındaki en kısa süre. */
    record Pace(Duration gather, Duration gap, Duration retry) {
        static final Pace DEFAULT = new Pace(Duration.ofSeconds(2), Duration.ofSeconds(10), Duration.ofSeconds(30));
    }

    private enum Delivery { SENT, RETRY, REJECTED }

    private final URI webhook;
    private final Set<SecurityEventType> types;
    private final String origin;
    private final Duration repeatInterval;
    private final XsltMetrics metrics;
    private final Pace pace;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper json = new ObjectMapper();
    private final Thread worker = new Thread(this::run, "security-slack");

    private final BlockingQueue<SecurityEvent> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final AtomicLong dropped = new AtomicLong();
    private volatile boolean closing;

    // Buradan sonrası yalnız gönderen iş parçacığından kullanılır.
    private final Map<String, Alert> alerts = new LinkedHashMap<>();
    private long nextSendAt = System.nanoTime();
    private long retryAfterNanos;
    private int failures;

    /**
     * @param types  gönderilecek olay türleri; diğerleri yok sayılır
     * @param origin mesajın altında görünen ortam, sürüm ve sunucu bilgisi
     */
    SlackNotifier(URI webhook, Set<SecurityEventType> types, String origin, Duration repeatInterval,
                  XsltMetrics metrics, Pace pace) {
        this.webhook = webhook;
        this.types = types;
        this.origin = origin;
        this.repeatInterval = repeatInterval;
        this.metrics = metrics;
        this.pace = pace;
        worker.setDaemon(true);
    }

    void start() {
        worker.start();
    }

    @Override
    public void accept(SecurityEvent event) {
        if (!types.contains(event.type())) {
            return;
        }
        if (!queue.offer(event)) {
            dropped.incrementAndGet();
        }
    }

    /** Bekleyen olayları son bir kez göndermeyi dener. */
    @Override
    public void close() {
        closing = true;
        worker.interrupt();
        try {
            worker.join(CLOSE_TIMEOUT);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void run() {
        while (!closing) {
            try {
                var event = queue.poll(untilNextWork(), TimeUnit.NANOSECONDS);
                if (event != null) {
                    track(event);
                    drainQueue();
                }
                sendDue(System.nanoTime(), false);
            } catch (InterruptedException e) {
                // close() uyandırır; döngü koşulu çıkışı belirler.
            } catch (RuntimeException e) {
                log.error("Slack bildirimi hazırlanamadı", e);
                nextSendAt = System.nanoTime() + pace.retry().toNanos();
            }
        }
        // close() göndermenin ortasında uyandırmış olabilir; işaret kalırsa son gönderim de yarıda kesilir.
        Thread.interrupted();
        try {
            drainQueue();
            while (sendDue(System.nanoTime(), true)) {
                // Bekleyen kalmayana kadar; süreyi close() sınırlar.
            }
        } catch (InterruptedException | RuntimeException e) {
            log.warn("Kapanışta bekleyen güvenlik bildirimleri gönderilemedi");
        }
    }

    private void drainQueue() {
        for (var event = queue.poll(); event != null; event = queue.poll()) {
            track(event);
        }
    }

    private void track(SecurityEvent event) {
        var alert = alerts.get(event.key());
        if (alert == null) {
            if (alerts.size() >= MAX_TRACKED_ALERTS && !evictBelow(event.severity())) {
                dropped.incrementAndGet();
                return;
            }
            long now = System.nanoTime();
            alert = new Alert(now);
            alerts.put(event.key(), alert);
            // İlk olay: aynı isteğin diğer olayları da gelsin diye kısa süre beklenir.
            nextSendAt = Math.max(nextSendAt, now + pace.gather().toNanos());
        }
        alert.add(event);
    }

    /**
     * Daha düşük seviyeli bir kaydı çıkararak yer açar: çok sayıda önemsiz olay üretmek, ardından gelen
     * ciddi bir denemenin bildirilmesini engelleyemez.
     */
    private boolean evictBelow(SecuritySeverity severity) {
        var lowest = alerts.entrySet().stream()
                .min(Comparator.comparing((Map.Entry<String, Alert> entry) -> entry.getValue().last.severity()))
                .filter(entry -> entry.getValue().last.severity().compareTo(severity) < 0);
        lowest.ifPresent(entry -> {
            dropped.addAndGet(entry.getValue().pending);
            alerts.remove(entry.getKey());
        });
        return lowest.isPresent();
    }

    /** Bir sonraki gönderim ya da temizlik zamanına kadar beklenecek süre. */
    private long untilNextWork() {
        long now = System.nanoTime();
        long earliest = TimeUnit.MINUTES.toNanos(1);
        for (var alert : alerts.values()) {
            long at = alert.pending > 0 ? Math.max(alert.dueAt, nextSendAt) : alert.dueAt;
            earliest = Math.min(earliest, at - now);
        }
        return Math.max(earliest, 0);
    }

    /**
     * Zamanı gelen olaylardan bir mesaj gönderir.
     *
     * @param everything kapanışta: zamanı gelmemiş olanlar da gönderilir
     * @return mesaj kabul edildiyse {@code true}
     */
    private boolean sendDue(long now, boolean everything) throws InterruptedException {
        alerts.values().removeIf(alert -> alert.pending == 0 && now - alert.dueAt >= 0);
        if (!everything && now - nextSendAt < 0) {
            return false;
        }
        var due = alerts.values().stream()
                .filter(alert -> alert.pending > 0 && (everything || now - alert.dueAt >= 0))
                .sorted(Comparator.comparing((Alert alert) -> alert.last.severity()).reversed())
                .toList();
        if (due.isEmpty()) {
            return false;
        }
        var included = due.subList(0, Math.min(due.size(), MAX_ALERTS_PER_MESSAGE));
        long lost = dropped.get();
        Delivery delivery = send(compose(included, due.size() - included.size(), lost));

        long after = System.nanoTime();
        if (delivery == Delivery.RETRY) {
            metrics.recordSecurityAlert("retry");
            failures++;
            long backoff = Math.min(pace.retry().toNanos() << Math.min(failures - 1, 10), MAX_RETRY_DELAY.toNanos());
            nextSendAt = after + Math.max(backoff, retryAfterNanos);
            return false;
        }
        metrics.recordSecurityAlert(delivery == Delivery.SENT ? "sent" : "rejected");
        failures = 0;
        dropped.addAndGet(-lost);
        nextSendAt = after + pace.gap().toNanos();
        for (var alert : included) {
            alert.reported(after, repeatInterval);
        }
        return delivery == Delivery.SENT;
    }

    private Delivery send(String body) throws InterruptedException {
        retryAfterNanos = 0;
        var request = HttpRequest.newBuilder(webhook)
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        try {
            var response = http.send(request, HttpResponse.BodyHandlers.discarding());
            int status = response.statusCode();
            if (status / 100 == 2) {
                return Delivery.SENT;
            }
            if (status == 429 || status >= 500) {
                retryAfterNanos = retryAfter(response);
                log.warn("Slack güvenlik bildirimini kabul etmedi (HTTP {}); yeniden denenecek", status);
                return Delivery.RETRY;
            }
            log.error("Slack güvenlik bildirimini reddetti (HTTP {}); XSLT_SECURITY_SLACK_WEBHOOK_URL değerini kontrol edin",
                    status);
            return Delivery.REJECTED;
        } catch (IOException e) {
            // Hata metni adresi taşıyabilir; yalnız türü yazılır.
            log.warn("Slack'e ulaşılamadı ({}); güvenlik bildirimi yeniden denenecek", e.getClass().getSimpleName());
            return Delivery.RETRY;
        }
    }

    private static long retryAfter(HttpResponse<?> response) {
        try {
            long seconds = response.headers().firstValueAsLong("Retry-After").orElse(0);
            return TimeUnit.SECONDS.toNanos(Math.clamp(seconds, 0, MAX_RETRY_DELAY.toSeconds()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ── Mesaj ───────────────────────────────────────────────────────

    private String compose(List<Alert> included, int remaining, long lost) {
        var highest = included.getFirst().last;
        String summary = included.size() == 1
                ? highest.severity().label() + ": " + highest.type().title()
                : included.size() + " güvenlik olayı, en yükseği " + highest.severity().label() + ": " + highest.type().title();

        // Aynı isteğin olayları birlikte yazılır; istek bilgileri bir kez geçer.
        var groups = new LinkedHashMap<Object, List<Alert>>();
        for (var alert : included) {
            Object group = alert.last.request() != null ? alert.last.request() : alert;
            groups.computeIfAbsent(group, g -> new ArrayList<>()).add(alert);
        }

        var blocks = new ArrayList<Map<String, Object>>();
        for (var group : groups.values()) {
            if (!blocks.isEmpty()) {
                blocks.add(Map.of("type", "divider"));
            }
            var lines = new ArrayList<String>();
            group.forEach(alert -> lines.addAll(describeEvent(alert)));
            lines.addAll(describeRequest(group.getFirst().last.request()));
            var sections = sections(lines);
            for (String text : sections.subList(0, Math.min(sections.size(), MAX_SECTIONS_PER_REQUEST))) {
                blocks.add(Map.of("type", "section", "text", markdown(text)));
            }
        }
        var footer = new StringBuilder(escape(origin));
        if (remaining > 0) {
            footer.append("\n").append(remaining).append(" farklı olay daha var, sonraki mesajda gelecek.");
        }
        if (lost > 0) {
            footer.append("\n").append(lost).append(" olay yoğunluk yüzünden buraya yazılamadı; tamamı servis log'unda.");
        }
        blocks.add(Map.of("type", "context", "elements", List.of(markdown(footer.toString()))));

        try {
            return json.writeValueAsString(Map.of(
                    "text", escape(icon(highest.severity()) + " " + summary + " (" + origin + ")"),
                    "blocks", blocks,
                    "unfurl_links", false,
                    "unfurl_media", false));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Slack mesajı oluşturulamadı", e);
        }
    }

    private static List<String> describeEvent(Alert alert) {
        var event = alert.last;
        var lines = new ArrayList<String>();
        lines.add(icon(event.severity()) + " *" + event.severity().label() + ": " + escape(event.type().title()) + "*");
        lines.add("• Hedef: " + code(event.target()));
        lines.add("• Tür: " + code(event.type().name()));
        // Slack zamanı okuyan kişinin saat diliminde gösterir.
        lines.add("• Zaman: <!date^" + event.time().getEpochSecond() + "^{date_num} {time_secs}|" + event.time() + ">");
        if (event.template() != null) {
            lines.add("• Şablon: " + escape(event.template().source()));
            if (event.template().sha256() != null) {
                lines.add("• Şablon içeriği: " + event.template().size() + " bayt, SHA-256 " + code(event.template().sha256()));
            }
        }
        if (alert.pending > 1 || alert.step > 0) {
            lines.add("• Tekrar: " + (alert.step > 0 ? "son bildirimden beri " : "") + "*" + alert.pending + " kez*"
                    + distinct(alert.templates, "şablon") + distinct(alert.addresses, "IP") + ". Ayrıntılar sonuncusuna ait.");
        }
        if (alert.addresses.size() > 1) {
            lines.add("• IP'ler: " + alert.addresses.stream().limit(MAX_LISTED_ADDRESSES)
                    .map(SlackNotifier::code).collect(Collectors.joining(", "))
                    + (alert.addresses.size() > MAX_LISTED_ADDRESSES ? " …" : ""));
        }
        return lines;
    }

    private static String distinct(Set<String> values, String noun) {
        if (values.size() < 2) {
            return "";
        }
        return ", " + values.size() + (values.size() == MAX_TRACKED_VALUES ? "+" : "") + " farklı " + noun;
    }

    private static List<String> describeRequest(SecurityEvent.Request request) {
        if (request == null) {
            return List.of("*İstek:* yok (servisin kendi yüklediği şablon ya da kural)");
        }
        var lines = new ArrayList<String>();
        lines.add("*İstek*");
        lines.add("• Uç: " + code(request.endpoint()));
        lines.add("• İstemci IP: " + code(request.clientIp()));
        lines.add("• İstek no: " + code(request.id()));
        var details = request.details();
        details.forEach((name, value) -> lines.add("• " + escape(name) + ": " + code(value)));
        if (!details.containsKey(SecurityEvents.RESPONSE_DETAIL)) {
            lines.add("• " + SecurityEvents.RESPONSE_DETAIL + ": istek hâlâ sürüyor");
        }
        return lines;
    }

    /** Satırları, Slack'in bölüm başına kabul ettiği uzunluğu aşmayan parçalara böler. */
    private static List<String> sections(List<String> lines) {
        var sections = new ArrayList<String>();
        var current = new StringBuilder();
        for (String line : lines) {
            if (!current.isEmpty() && current.length() + line.length() + 1 > MAX_SECTION_LENGTH) {
                sections.add(current.toString());
                current.setLength(0);
            }
            current.append(current.isEmpty() ? "" : "\n").append(line);
        }
        sections.add(current.toString());
        return sections;
    }

    private static Map<String, Object> markdown(String text) {
        return Map.of("type", "mrkdwn", "text", text);
    }

    private static String icon(SecuritySeverity severity) {
        return switch (severity) {
            case LOW -> "⚪";
            case MEDIUM -> "🟡";
            case HIGH -> "🔴";
            case CRITICAL -> "🚨";
        };
    }

    /** Slack'in özel karakterleri; {@code <!channel>} gibi bir bahsetme ya da sahte bağlantı üretilemez. */
    static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** Kod olarak gösterilen metinde biçimlendirme ve otomatik bağlantı çalışmaz. */
    private static String code(String text) {
        return "`" + escape(text.replace('`', '\'')) + "`";
    }

    /**
     * Aynı olayın {@code step} numaralı özetinden sonraki bekleme: her seferinde dört katı. Üst sınır düşük
     * seviyede bir gün (her gün kullanılan bir şablon kanalı doldurmasın), diğerlerinde bir saattir.
     */
    static Duration interval(Duration base, int step, SecuritySeverity severity) {
        Duration limit = severity == SecuritySeverity.LOW ? Duration.ofDays(1) : Duration.ofHours(1);
        Duration interval = base;
        for (int i = 0; i < step && interval.compareTo(limit) < 0; i++) {
            interval = interval.multipliedBy(4);
        }
        return interval.compareTo(limit) < 0 || step == 0 ? interval : limit.compareTo(base) > 0 ? limit : base;
    }

    /** Aynı olayın bildirilmemiş tekrarları. */
    private static final class Alert {
        private final Set<String> templates = new HashSet<>();
        private final Set<String> addresses = new LinkedHashSet<>();
        private SecurityEvent last;
        private long pending;
        private long dueAt;
        private int step;

        Alert(long dueAt) {
            this.dueAt = dueAt;
        }

        void add(SecurityEvent event) {
            last = event;
            pending++;
            if (event.template() != null && event.template().sha256() != null && templates.size() < MAX_TRACKED_VALUES) {
                templates.add(event.template().sha256());
            }
            if (event.request() != null && addresses.size() < MAX_TRACKED_VALUES) {
                addresses.add(event.request().clientIp());
            }
        }

        void reported(long now, Duration repeatInterval) {
            dueAt = now + interval(repeatInterval, step, last.severity()).toNanos();
            step++;
            pending = 0;
            templates.clear();
            addresses.clear();
        }
    }
}
