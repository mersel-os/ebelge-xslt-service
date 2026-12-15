package io.mersel.services.xslt.web.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.event.KeyValuePair;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("JsonLineEncoder")
class JsonLineEncoderTest {

    private final Logger logger = new LoggerContext().getLogger("io.mersel.services.xslt.infrastructure.SaxonXsltTransformer");

    @Test
    @DisplayName("istekten gelen metin kayda alan ya da satır ekleyemez")
    void messageCannotInjectFields() throws Exception {
        String injected = "hata\",\"level\":\"INFO\",\"x\":\"\n{\"level\":\"INFO\",\"message\":\"sahte\"}";

        String line = encode(event("Yüklenen XSLT başarısız: " + injected, null));

        assertThat(line).endsWith("\n");
        assertThat(line.strip()).doesNotContain("\n");
        JsonNode json = new ObjectMapper().readTree(line);
        assertThat(json.get("level").asText()).isEqualTo("WARN");
        assertThat(json.get("message").asText()).isEqualTo("Yüklenen XSLT başarısız: " + injected);
    }

    @Test
    @DisplayName("alan adları ve biçimleri önceki desenle aynıdır")
    void fieldsMatchThePreviousPattern() throws Exception {
        JsonNode json = new ObjectMapper().readTree(encode(event("merhaba", null)));

        assertThat(json.fieldNames()).toIterable().containsExactly("timestamp", "level", "logger", "thread", "message");
        assertThat(json.get("timestamp").asText()).matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}[+-]\\d{4}");
        assertThat(json.get("logger").asText()).isEqualTo("i.m.s.x.i.SaxonXsltTransformer");
    }

    @Test
    @DisplayName("ek alanlar ve hata izi aynı satırda yazılır")
    void keyValuesAndExceptionsStayOnOneLine() throws Exception {
        var event = event("olay", new IllegalStateException("neden\nikinci satır"));
        event.addKeyValuePair(new KeyValuePair("securityEvent", "XXE"));
        event.addKeyValuePair(new KeyValuePair("requestDetails", Map.of("User-Agent", "a\"b")));

        String line = encode(event);

        assertThat(line.strip()).doesNotContain("\n");
        JsonNode json = new ObjectMapper().readTree(line);
        assertThat(json.get("securityEvent").asText()).isEqualTo("XXE");
        assertThat(json.at("/requestDetails/User-Agent").asText()).isEqualTo("a\"b");
        assertThat(json.get("exception").asText()).contains("IllegalStateException: neden", "JsonLineEncoderTest");
    }

    private LoggingEvent event(String message, Throwable error) {
        return new LoggingEvent(getClass().getName(), logger, Level.WARN, message, error, null);
    }

    private static String encode(LoggingEvent event) {
        return new String(new JsonLineEncoder().encode(event), StandardCharsets.UTF_8);
    }
}
