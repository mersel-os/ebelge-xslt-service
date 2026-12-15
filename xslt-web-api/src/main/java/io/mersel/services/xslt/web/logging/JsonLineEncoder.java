package io.mersel.services.xslt.web.logging;

import ch.qos.logback.classic.pattern.TargetLengthBasedClassNameAbbreviator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.encoder.EncoderBase;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Her log kaydını tek satırlık geçerli bir JSON nesnesi olarak yazar.
 * <p>
 * Alanlar: {@code timestamp}, {@code level}, {@code logger}, {@code thread}, {@code message}, varsa kaydın
 * ek alanları (güvenlik olayları) ve {@code exception}. Önceki desen mesajı kaçışlamadan JSON'a
 * yerleştiriyordu: içinde tırnak ya da satır sonu geçen bir hata metni satırı bozuyor, istekten gelen bir
 * metin kayda sahte alan ekleyebiliyordu.
 */
public class JsonLineEncoder extends EncoderBase<ILoggingEvent> {

    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSZ");

    private final ObjectMapper json = new ObjectMapper();
    private final TargetLengthBasedClassNameAbbreviator abbreviator = new TargetLengthBasedClassNameAbbreviator(36);

    @Override
    public byte[] headerBytes() {
        return null;
    }

    @Override
    public byte[] footerBytes() {
        return null;
    }

    @Override
    public byte[] encode(ILoggingEvent event) {
        var line = new ByteArrayOutputStream(256);
        try (JsonGenerator generator = json.createGenerator(line)) {
            generator.writeStartObject();
            generator.writeStringField("timestamp",
                    TIMESTAMP.format(Instant.ofEpochMilli(event.getTimeStamp()).atZone(ZoneId.systemDefault())));
            generator.writeStringField("level", event.getLevel().toString());
            generator.writeStringField("logger", abbreviator.abbreviate(event.getLoggerName()));
            generator.writeStringField("thread", event.getThreadName());
            generator.writeStringField("message", event.getFormattedMessage());
            if (event.getKeyValuePairs() != null) {
                for (var pair : event.getKeyValuePairs()) {
                    generator.writeObjectField(pair.key, pair.value);
                }
            }
            if (event.getThrowableProxy() != null) {
                generator.writeStringField("exception", ThrowableProxyUtil.asString(event.getThrowableProxy()));
            }
            generator.writeEndObject();
            generator.writeRaw('\n');
        } catch (IOException e) {
            // Belleğe yazılıyor; yalnız bir ek alanın çevrilememesiyle oluşabilir.
            addError("Log kaydı JSON'a çevrilemedi", e);
            return "{\"level\":\"ERROR\",\"message\":\"Log kaydı yazılamadı\"}\n".getBytes(StandardCharsets.UTF_8);
        }
        return line.toByteArray();
    }
}
