package io.mersel.services.xslt.infrastructure.security;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.mersel.services.xslt.infrastructure.diagnostics.XsltMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** Gerçek Slack'e istek gitmez; webhook bu makinedeki bir HTTP sunucusudur. */
@DisplayName("SlackNotifier")
class SlackNotifierTest {

    private static final String SECRET_PATH = "/services/T000/B000/GIZLI-WEBHOOK";
    private static final Set<SecurityEventType> ALL = EnumSet.allOf(SecurityEventType.class);
    private static final Duration LONG = Duration.ofHours(1);
    private static final SlackNotifier.Pace FAST =
            new SlackNotifier.Pace(Duration.ofMillis(50), Duration.ofMillis(1), Duration.ofMillis(100));

    private final List<JsonNode> received = new CopyOnWriteArrayList<>();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();
    private volatile int status = 200;
    private volatile CountDownLatch gate = new CountDownLatch(0);
    private HttpServer server;
    private SlackNotifier notifier;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            var body = new ObjectMapper().readTree(exchange.getRequestBody());
            try {
                gate.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            received.add(body);
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.start();
        logged.start();
        ((Logger) LoggerFactory.getLogger(SlackNotifier.class)).addAppender(logged);
    }

    @AfterEach
    void stop() {
        gate.countDown();
        if (notifier != null) {
            notifier.close();
        }
        server.stop(0);
        ((Logger) LoggerFactory.getLogger(SlackNotifier.class)).detachAppender(logged);
        assertThat(logged.list).extracting(ILoggingEvent::getFormattedMessage)
                .noneMatch(message -> message.contains("GIZLI-WEBHOOK"));
    }

    private SlackNotifier start(Set<SecurityEventType> types, Duration repeat) {
        notifier = new SlackNotifier(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + SECRET_PATH),
                types, "Ortam: test", repeat, new XsltMetrics(registry), FAST);
        notifier.start();
        return notifier;
    }

    @Test
    @DisplayName("mesaj olayın, şablonun ve isteğin bütün bilgilerini taşır")
    void messageContainsEverything() {
        var request = new SecurityEvent.Request("istek-42", "10.1.2.3", "POST /v1/transform");
        request.put("X-Forwarded-For", "203.0.113.9, 10.1.2.3");
        request.put("User-Agent", "istemci/2.1");
        request.put("ETTN", "0b7c1f2e-1111-4222-8333-123456789abc");
        request.put("Yanıt", "HTTP 422, 12 ms");
        start(ALL, LONG).accept(new SecurityEvent(Instant.parse("2026-01-02T03:04:05Z"), SecurityEventType.FILE_READ,
                "file:///etc/passwd", request, new SecurityEvent.Template("istekle gönderilen XSLT", "ab12", 345)));

        await().until(() -> received.size() == 1);
        assertThat(text(received.getFirst())).contains(
                "Yüksek: Dosya okuma engellendi", "`file:///etc/passwd`", "`FILE_READ`", "2026-01-02T03:04:05Z",
                "istekle gönderilen XSLT", "345 bayt", "`ab12`",
                "`POST /v1/transform`", "`10.1.2.3`", "`istek-42`", "X-Forwarded-For: `203.0.113.9, 10.1.2.3`",
                "User-Agent: `istemci/2.1`", "ETTN: `0b7c1f2e-1111-4222-8333-123456789abc`", "Yanıt: `HTTP 422, 12 ms`",
                "Ortam: test");
        assertThat(received.getFirst().get("text").asText()).contains("Dosya okuma engellendi");
        assertThat(registry.counter("xslt_security_alerts_total", "result", "sent").count()).isEqualTo(1);
    }

    @Test
    @DisplayName("yanıtı henüz belli olmayan istek sürüyor diye yazılır")
    void runningRequestIsMarked() {
        start(ALL, LONG).accept(event(SecurityEventType.FILE_READ, "file:///a"));

        await().until(() -> received.size() == 1);
        assertThat(text(received.getFirst())).contains("istek hâlâ sürüyor");
    }

    @Test
    @DisplayName("aynı isteğin olayları tek mesajda, istek bilgileri bir kez yazılır")
    void eventsOfOneRequestAreGrouped() {
        var request = new SecurityEvent.Request("istek-1", "10.0.0.1", "POST /v1/transform");
        start(ALL, LONG);
        for (String target : List.of("file:///a", "file:///b", "file:///c")) {
            notifier.accept(new SecurityEvent(Instant.now(), SecurityEventType.FILE_READ, target, request, null));
        }

        await().until(() -> received.size() == 1);
        assertThat(text(received.getFirst())).contains("file:///a", "file:///b", "file:///c")
                .containsOnlyOnce("istek-1");
    }

    @Test
    @DisplayName("tekrarlar sayılıp özet olarak gönderilir")
    void repeatsAreSummarized() {
        start(ALL, Duration.ofMillis(400)).accept(event(SecurityEventType.FILE_READ, "file:///a"));
        await().until(() -> received.size() == 1);
        assertThat(text(received.getFirst())).doesNotContain("Tekrar");

        for (int i = 0; i < 240; i++) {
            notifier.accept(new SecurityEvent(Instant.now(), SecurityEventType.FILE_READ, "file:///a",
                    new SecurityEvent.Request("r" + i, "10.0.0." + i % 3, "POST /"),
                    new SecurityEvent.Template("x", "sha" + i % 2, 1)));
        }
        await().until(() -> received.size() == 2);

        assertThat(text(received.get(1))).contains("son bildirimden beri *240 kez*", "2 farklı şablon", "3 farklı IP",
                "`10.0.0.0`, `10.0.0.1`, `10.0.0.2`");
    }

    @Test
    @DisplayName("özet aralığı dört katına çıkar; düşük seviyede bir güne, diğerlerinde bir saate kadar")
    void repeatIntervalGrows() {
        var base = Duration.ofMinutes(5);
        assertThat(List.of(0, 1, 2, 10)).map(step -> SlackNotifier.interval(base, step, SecuritySeverity.HIGH))
                .containsExactly(base, Duration.ofMinutes(20), Duration.ofHours(1), Duration.ofHours(1));
        assertThat(List.of(0, 2, 3, 10)).map(step -> SlackNotifier.interval(base, step, SecuritySeverity.LOW))
                .containsExactly(base, Duration.ofMinutes(80), Duration.ofMinutes(320), Duration.ofDays(1));
        // Üst sınırdan uzun bir ayar kısaltılmaz.
        assertThat(SlackNotifier.interval(Duration.ofHours(3), 4, SecuritySeverity.HIGH)).isEqualTo(Duration.ofHours(3));
    }

    @Test
    @DisplayName("seçilmeyen türler gönderilmez")
    void unselectedTypesAreIgnored() {
        start(EnumSet.of(SecurityEventType.JAVA_CODE), LONG);
        notifier.accept(event(SecurityEventType.EXTERNAL_SCRIPT, "https://cdn.example"));
        notifier.accept(event(SecurityEventType.JAVA_CODE, "java.util.Timer"));

        await().until(() -> received.size() == 1);
        assertThat(text(received.getFirst())).contains("java.util.Timer").doesNotContain("cdn.example");
    }

    @Test
    @DisplayName("istekten gelen metin Slack'te bahsetme, bağlantı ya da biçim üretemez")
    void untrustedTextIsEscaped() {
        var request = new SecurityEvent.Request("1", "ip", "GET /");
        request.put("User-Agent", "<https://kotu.example|tıkla> `*kalın*` &");
        start(ALL, LONG).accept(new SecurityEvent(Instant.now(), SecurityEventType.FILE_READ, "<!channel> `x`", request, null));

        await().until(() -> received.size() == 1);
        assertThat(text(received.getFirst()))
                .contains("`&lt;!channel&gt; 'x'`", "`&lt;https://kotu.example|tıkla&gt; '*kalın*' &amp;`")
                .doesNotContain("<!channel>", "<https://kotu");
    }

    @Test
    @DisplayName("Slack'e ulaşılamazsa olay kaybolmaz, yeniden denenir")
    void failuresAreRetried() {
        status = 503;
        start(ALL, LONG).accept(event(SecurityEventType.FILE_READ, "file:///a"));
        await().until(() -> received.size() >= 2);
        status = 200;
        int failed = received.size();

        await().until(() -> received.size() > failed);
        assertThat(text(received.getLast())).contains("file:///a");
        assertThat(registry.counter("xslt_security_alerts_total", "result", "retry").count()).isPositive();
    }

    @Test
    @DisplayName("geçersiz webhook (404) için aynı mesaj yeniden denenmez, sonraki olay denenir")
    void rejectedMessageIsNotRetried() throws InterruptedException {
        status = 404;
        start(ALL, LONG).accept(event(SecurityEventType.FILE_READ, "file:///a"));
        await().until(() -> received.size() == 1);
        Thread.sleep(400);
        assertThat(received).hasSize(1);

        notifier.accept(event(SecurityEventType.FILE_READ, "file:///b"));
        await().until(() -> received.size() == 2);
        assertThat(logged.list).extracting(ILoggingEvent::getFormattedMessage)
                .anyMatch(message -> message.contains("HTTP 404") && message.contains("XSLT_SECURITY_SLACK_WEBHOOK_URL"));
    }

    @Test
    @DisplayName("yanıt vermeyen Slack olayı bildireni bekletmez; taşan olaylar sayıyla bildirilir")
    void slowSlackDoesNotBlock() {
        gate = new CountDownLatch(1);
        start(ALL, LONG).accept(event(SecurityEventType.FILE_READ, "file:///ilk"));
        await().pollDelay(Duration.ofMillis(200)).until(() -> true);

        long start = System.nanoTime();
        for (int i = 0; i < 20_000; i++) {
            notifier.accept(event(SecurityEventType.FILE_READ, "file:///" + i));
        }
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));

        gate.countDown();
        await().until(() -> received.size() >= 2);
        assertThat(received).anySatisfy(message -> assertThat(text(message)).contains("olay yoğunluk yüzünden"));
    }

    @Test
    @DisplayName("çok sayıda düşük seviyeli olay, ardından gelen ciddi olayın bildirilmesini engellemez")
    void floodOfMinorEventsCannotHideASevereOne() throws InterruptedException {
        // Slack kabul etmediği sürece olaylar birikir ve izlenen olay sınırı dolar.
        status = 503;
        start(ALL, LONG);
        for (int i = 0; i < SlackNotifier.MAX_TRACKED_ALERTS + 200; i++) {
            notifier.accept(event(SecurityEventType.EXTERNAL_SCRIPT, "https://" + i + ".example"));
            if (i % 200 == 199) {
                Thread.sleep(50); // gönderen iş parçacığı kuyruğu boşaltsın
            }
        }
        notifier.accept(event(SecurityEventType.JAVA_CODE, "java.lang.Runtime"));
        status = 200;

        await().until(() -> received.stream().anyMatch(message -> text(message).contains("java.lang.Runtime")));
    }

    @Test
    @DisplayName("çok sayıda farklı olay mesajlara bölünür; hiçbir bölüm Slack sınırını aşmaz")
    void largeBatchesAreSplit() {
        start(ALL, LONG);
        for (int i = 0; i < 12; i++) {
            var request = new SecurityEvent.Request("r" + i, "ip", "GET /");
            for (int j = 0; j < 12; j++) {
                request.put("Başlık " + j, "&".repeat(SecurityEvents.MAX_TEXT_LENGTH));
            }
            notifier.accept(new SecurityEvent(Instant.now(), SecurityEventType.FILE_READ, i + "&".repeat(290), request, null));
        }

        await().until(() -> received.size() == 3);
        assertThat(received).allSatisfy(message -> {
            assertThat(message.get("blocks").size()).isLessThanOrEqualTo(50);
            assertThat(message.get("blocks")).filteredOn(block -> block.has("text"))
                    .allSatisfy(block -> assertThat(block.at("/text/text").asText().length()).isLessThanOrEqualTo(3000));
        });
        assertThat(text(received.getFirst())).contains("7 farklı olay daha var");
    }

    @Test
    @DisplayName("kapanışta bekleyen bütün olaylar gönderilir")
    void pendingEventsAreFlushedOnClose() {
        var slow = new SlackNotifier.Pace(Duration.ofMinutes(5), Duration.ofMinutes(5), Duration.ofMinutes(5));
        notifier = new SlackNotifier(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + SECRET_PATH),
                ALL, "Ortam: test", LONG, new XsltMetrics(registry), slow);
        notifier.start();
        for (int i = 0; i < 7; i++) {
            notifier.accept(event(SecurityEventType.FILE_READ, "file:///" + i));
        }

        notifier.close();

        assertThat(received.stream().map(SlackNotifierTest::text).collect(Collectors.joining()))
                .contains("file:///0", "file:///1", "file:///2", "file:///3", "file:///4", "file:///5", "file:///6");
    }

    private static SecurityEvent event(SecurityEventType type, String target) {
        return new SecurityEvent(Instant.now(), type, target, new SecurityEvent.Request("1", "10.0.0.1", "POST /"), null);
    }

    /** Mesajın bloklarındaki bütün metin. */
    private static String text(JsonNode message) {
        return StreamSupport.stream(message.get("blocks").spliterator(), false)
                .map(block -> block.has("text") ? block.at("/text/text").asText() : block.at("/elements/0/text").asText())
                .collect(Collectors.joining("\n"));
    }
}
