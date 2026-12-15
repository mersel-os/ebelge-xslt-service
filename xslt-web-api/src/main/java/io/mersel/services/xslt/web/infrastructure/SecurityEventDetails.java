package io.mersel.services.xslt.web.infrastructure;

import io.mersel.services.xslt.infrastructure.security.SecurityEvents;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * İstekle gelen dosyaların, güvenlik olayına yazılacak kimlik bilgileri.
 * <p>
 * Belgenin içeriğinden yalnız biçimi sabit iki numara alınır (ETTN ve belge numarası); alıcı, satıcı ve
 * tutar gibi veriler yazılmaz. Değerler yalnızca istekte bir olay olursa okunur.
 */
public final class SecurityEventDetails {

    /** Numaraların arandığı baş kısım; imza bloğundan sonra, gömülü dosyalardan önce gelirler. */
    private static final int SEARCHED_BYTES = 256 * 1024;

    private static final Pattern ETTN = Pattern.compile(
            "<(?:[A-Za-z]++:)?UUID\\b[^>]*+>\\s*+([0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12})\\s*+<");
    private static final Pattern DOCUMENT_NUMBER = Pattern.compile(
            "<(?:[A-Za-z]++:)?ID\\b[^>]*+>\\s*+([A-Z0-9]{3}20[0-9]{11})\\s*+<");

    private SecurityEventDetails() {
    }

    public static void describeDocument(MultipartFile file) {
        describeFile("Belge dosyası", file);
        SecurityEvents.detail("Belge SHA-256", () -> SecurityEvents.sha256(read(file)));
        SecurityEvents.detail("ETTN", () -> find(ETTN, read(file)));
        SecurityEvents.detail("Belge no", () -> find(DOCUMENT_NUMBER, read(file)));
    }

    public static void describeFile(String name, MultipartFile file) {
        if (file != null && !file.isEmpty()) {
            SecurityEvents.detail(name, () -> file.getOriginalFilename() + " (" + file.getSize() + " bayt)");
        }
    }

    private static byte[] read(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new IllegalStateException("Belge okunamadı", e);
        }
    }

    static String find(Pattern pattern, byte[] content) {
        var matcher = pattern.matcher(
                new String(content, 0, Math.min(content.length, SEARCHED_BYTES), StandardCharsets.ISO_8859_1));
        return matcher.find() ? matcher.group(1) : null;
    }
}
