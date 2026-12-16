package io.mersel.services.xslt.web.controllers;

import io.mersel.services.xslt.application.enums.TransformType;
import io.mersel.services.xslt.application.interfaces.IXsltTransformer;
import io.mersel.services.xslt.application.interfaces.IXsltTransformer.TransformException;
import io.mersel.services.xslt.application.models.TransformRequest;
import io.mersel.services.xslt.application.models.TransformResult;
import io.mersel.services.xslt.infrastructure.diagnostics.XsltMetrics;
import io.mersel.services.xslt.infrastructure.security.SecurityEvents;
import io.mersel.services.xslt.web.dto.TransformRequestDto;
import io.mersel.services.xslt.web.infrastructure.HeaderValueSanitizer;
import io.mersel.services.xslt.web.infrastructure.SecurityEventDetails;
import io.mersel.services.xslt.web.infrastructure.XsltHeaders;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * XSLT dönüşüm endpoint'i.
 * <p>
 * Başarılı dönüşümde {@code text/html} body ile birlikte metadata'yı
 * {@code X-Xslt-*} response header'larında döner.
 * <p>
 * Hata durumunda RFC 7807 {@code application/problem+json} formatında yanıt döner.
 *
 * <h3>Başarılı Yanıt Örneği</h3>
 * <pre>
 * HTTP/1.1 200 OK
 * Content-Type: text/html; charset=utf-8
 * X-Xslt-Default-Used: false
 * X-Xslt-Duration-Ms: 145
 * X-Xslt-Watermark-Applied: true
 * X-Xslt-Output-Size: 45678
 *
 * &lt;html&gt;...&lt;/html&gt;
 * </pre>
 *
 * <h3>Özel XSLT Başarısız → Varsayılana Dönüş</h3>
 * <pre>
 * HTTP/1.1 200 OK
 * Content-Type: text/html; charset=utf-8
 * X-Xslt-Default-Used: true
 * X-Xslt-Custom-Error: XSLT compilation failed at line 42
 * X-Xslt-Duration-Ms: 230
 * </pre>
 */
@RestController
@RequestMapping("/v1")
@Tag(name = "Transform", description = "XSLT dönüşüm işlemleri (XML → HTML)")
public class TransformController {

    private static final Logger log = LoggerFactory.getLogger(TransformController.class);
    private static final MediaType TEXT_HTML_UTF8 = new MediaType("text", "html", StandardCharsets.UTF_8);
    private static final String VALID_TRANSFORM_TYPES = String.join(", ",
            Arrays.stream(TransformType.values()).map(Enum::name).toList());
    private static final int MAX_CUSTOM_ERROR_HEADER_LENGTH = 500;
    private static final int MAX_SECURITY_VIOLATIONS_HEADER_LENGTH = 1000;

    @Value("${xslt.limits.max-document-size-mb:${XSLT_MAX_DOCUMENT_SIZE_MB:100}}")
    private int maxDocumentSizeMb;

    private final IXsltTransformer xsltTransformer;
    private final XsltMetrics xsltMetrics;

    public TransformController(IXsltTransformer xsltTransformer, XsltMetrics xsltMetrics) {
        this.xsltTransformer = xsltTransformer;
        this.xsltMetrics = xsltMetrics;
    }

    @Operation(
            summary = "XSLT Dönüşüm",
            description = """
                    XML belgesini XSLT şablonu ile HTML'e dönüştürür.
                    
                    **Başarılı yanıt:** `200 OK` + `text/html` body + `X-Xslt-*` metadata header'ları.
                    
                    **Dönüşüm Tipleri:** INVOICE, ARCHIVE_INVOICE, DESPATCH_ADVICE, RECEIPT_ADVICE,
                    EMM, ESMM, ECHECK, EDOVIZ_ALIM, EDOVIZ_SATIM, EDEKONT, EGIDER_PUSULASI
                    
                    **XSLT Seçim Önceliği:**
                    1. `transformer` dosyası yüklendiyse → onu kullan
                    2. `useEmbeddedXslt=true` ve belgede gömülü XSLT varsa → belgeden çıkar ve kullan
                    3. Hiçbiri yoksa → varsayılan XSLT şablonu
                    
                    Gömülü XSLT, UBL-TR belgelerindeki `AdditionalDocumentReference/EmbeddedDocumentBinaryObject`
                    içinden `.xslt` uzantılı dosya olarak çıkarılır. Başarısız olursa varsayılana geri dönülür.
                    """,
            responses = {
                    @ApiResponse(
                            responseCode = "200",
                            description = "Dönüşüm başarılı — ham HTML içerik",
                            content = @Content(mediaType = "text/html"),
                            headers = {
                                    @Header(name = "X-Xslt-Default-Used", description = "Varsayılan XSLT kullanıldı mı", schema = @Schema(type = "boolean")),
                                    @Header(name = "X-Xslt-Embedded-Used", description = "Belgeden çıkarılan gömülü XSLT kullanıldı mı", schema = @Schema(type = "boolean")),
                                    @Header(name = "X-Xslt-Custom-Error", description = "Özel/gömülü XSLT hata mesajı (varsa). En fazla 500 karakter, ISO-8859-1: ü/ç/ö korunur; ı/ş/ğ/İ i/s/g/I, uzun tire '-', karşılığı olmayan karakter '?' olur.", schema = @Schema(type = "string")),
                                    @Header(name = "X-Xslt-Duration-Ms", description = "İşlem süresi (ms)", schema = @Schema(type = "integer")),
                                    @Header(name = "X-Xslt-Watermark-Applied", description = "Filigran uygulandı mı", schema = @Schema(type = "boolean")),
                                    @Header(name = "X-Xslt-Output-Size", description = "Çıktı boyutu (byte)", schema = @Schema(type = "integer")),
                                    @Header(name = "X-Xslt-Scripts-Removed", description = "Güvenlik nedeniyle kaldırılan script sayısı", schema = @Schema(type = "integer")),
                                    @Header(name = "X-Xslt-Security-Violations", description = "Tespit edilen güvenlik ihlalleri (virgülle ayrılmış). Yoksa ihlal tespit edilmemiş demektir. En fazla 1000 karakter, X-Xslt-Custom-Error ile aynı ISO-8859-1 kuralları geçerli.", schema = @Schema(type = "string"))
                            }
                    ),
                    @ApiResponse(responseCode = "400", description = "Geçersiz istek (eksik dosya, geçersiz tip)", content = @Content(mediaType = "application/problem+json")),
                    @ApiResponse(responseCode = "422", description = "Dönüşüm başarısız (XML dönüştürülemedi)", content = @Content(mediaType = "application/problem+json"))
            }
    )
    @PostMapping(value = "/transform", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<byte[]> transform(
            @ModelAttribute @Valid TransformRequestDto requestDto) throws IOException, TransformException {

        // ── Girdi doğrulama ────────────────────────────────────────────
        if (requestDto.getDocument() == null || requestDto.getDocument().isEmpty()) {
            throw new IllegalArgumentException("XML belgesi boş olamaz");
        }
        if (requestDto.getDocument().getSize() > maxDocumentSizeMb * 1024L * 1024L) {
            throw new IllegalArgumentException(
                    "Belge boyutu çok büyük: " + (requestDto.getDocument().getSize() / (1024 * 1024))
                            + " MB. Maksimum izin verilen: " + maxDocumentSizeMb + " MB");
        }

        TransformType transformType;
        try {
            transformType = TransformType.valueOf(requestDto.getTransformType());
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new IllegalArgumentException(
                    "Geçersiz dönüşüm tipi: " + requestDto.getTransformType()
                            + ". Geçerli değerler: " + VALID_TRANSFORM_TYPES);
        }

        boolean hasCustomXslt = requestDto.getTransformer() != null && !requestDto.getTransformer().isEmpty();
        if (hasCustomXslt && requestDto.getTransformer().getSize() > 10L * 1024 * 1024) {
            throw new IllegalArgumentException(
                    "XSLT şablonu çok büyük: " + (requestDto.getTransformer().getSize() / (1024 * 1024))
                            + " MB. Maksimum izin verilen: 10 MB");
        }
        boolean useEmbedded = Boolean.TRUE.equals(requestDto.getUseEmbeddedXslt());

        log.info("Dönüşüm isteği — Tip: {}, Özel XSLT: {}, Gömülü XSLT: {}, Filigran: {}",
                transformType, hasCustomXslt, useEmbedded, requestDto.getWatermarkText() != null);

        // ── Güvenlik olayı olursa yazılacak bilgiler ───────────────────
        SecurityEvents.detail("Dönüşüm tipi", transformType::name);
        SecurityEventDetails.describeDocument(requestDto.getDocument());
        SecurityEventDetails.describeFile("XSLT dosyası", requestDto.getTransformer());

        // ── İstek modeli oluştur ───────────────────────────────────────
        var request = new TransformRequest();
        request.setTransformType(transformType);
        request.setDocument(requestDto.getDocument().getBytes());
        request.setWatermarkText(requestDto.getWatermarkText());
        request.setUseEmbeddedXslt(useEmbedded);

        if (hasCustomXslt) {
            request.setTransformer(requestDto.getTransformer().getBytes());
        }

        // ── Dönüşüm (TransformException fırlarsa GlobalExceptionHandler yakalar) ──
        TransformResult result = xsltTransformer.transform(request);

        SecurityEvents.detail("Sonuç", () -> result.isDefaultXslUsed()
                ? "HTML varsayılan şablonla üretildi" + (result.getCustomXsltError() != null ? ", gönderilen şablon reddedildi" : "")
                : result.isEmbeddedXsltUsed() ? "HTML gömülü şablonla üretildi" : "HTML gönderilen şablonla üretildi");

        int outputSize = result.getHtmlContent() != null ? result.getHtmlContent().length : 0;
        xsltMetrics.recordTransform(
                transformType.name(),
                hasCustomXslt,
                result.isDefaultXslUsed(),
                result.getDurationMs(),
                outputSize);

        // Gömülü XSLT kullanım metrikleri
        if (useEmbedded) {
            xsltMetrics.recordEmbeddedXslt(result.isEmbeddedXsltUsed() ? "success" : "not_found");
        }

        log.info("Dönüşüm tamamlandı — Varsayılan: {}, Gömülü: {}, Süre: {} ms, Boyut: {} byte",
                result.isDefaultXslUsed(), result.isEmbeddedXsltUsed(), result.getDurationMs(),
                outputSize);

        // ── HTTP yanıtı oluştur ────────────────────────────────────────
        var headers = new HttpHeaders();
        headers.setContentType(TEXT_HTML_UTF8);
        headers.set(XsltHeaders.DEFAULT_USED, String.valueOf(result.isDefaultXslUsed()));
        headers.set(XsltHeaders.EMBEDDED_USED, String.valueOf(result.isEmbeddedXsltUsed()));
        headers.set(XsltHeaders.DURATION_MS, String.valueOf(result.getDurationMs()));
        headers.set(XsltHeaders.WATERMARK_APPLIED, String.valueOf(result.isWatermarkApplied()));
        headers.set(XsltHeaders.OUTPUT_SIZE, String.valueOf(result.getHtmlContent().length));
        headers.set(XsltHeaders.SCRIPTS_REMOVED, String.valueOf(result.getRemovedScriptCount()));

        // Güvenlik ihlalleri — tüketici incelesin diye.
        // Serbest metin header'ları HeaderValueSanitizer'dan geçer: CRLF temizlenir
        // (HTTP Response Splitting) ve ISO-8859-1 dışı karakterler sadeleştirilir;
        // aksi halde Tomcat "ı", "ş", "ğ" içeren header'ı yanıttan tamamen düşürür.
        if (!result.getSecurityViolations().isEmpty()) {
            String violations = String.join(", ", result.getSecurityViolations());
            headers.set(XsltHeaders.SECURITY_VIOLATIONS,
                    HeaderValueSanitizer.sanitize(violations, MAX_SECURITY_VIOLATIONS_HEADER_LENGTH));
        }

        // Dinamik CSP — izin verilen scriptlerin hash'leri ile
        headers.set("Content-Security-Policy", buildTransformCsp(result.getAllowedScriptHashes()));

        if (result.getCustomXsltError() != null) {
            headers.set(XsltHeaders.CUSTOM_ERROR,
                    HeaderValueSanitizer.sanitize(result.getCustomXsltError(), MAX_CUSTOM_ERROR_HEADER_LENGTH));
        }

        return new ResponseEntity<>(result.getHtmlContent(), headers, HttpStatus.OK);
    }

    /**
     * Transform yanıtları için dinamik CSP header'ı oluşturur.
     * <p>
     * Çift katmanlı savunma: script içeriği sanitize edilmiş olsa bile,
     * CSP seviyesinde ağ erişimi ve form submit tamamen engellenir.
     *
     * @param scriptHashes izin verilen script'lerin Base64-encoded SHA-256 hash'leri
     * @return CSP header değeri
     */
    static String buildTransformCsp(List<String> scriptHashes) {
        String scriptSrc;
        if (scriptHashes == null || scriptHashes.isEmpty()) {
            scriptSrc = "script-src 'none'";
        } else {
            scriptSrc = scriptHashes.stream()
                    .map(h -> "'sha256-" + h + "'")
                    .collect(Collectors.joining(" ", "script-src ", ""));
        }

        return String.join("; ",
                "sandbox allow-scripts allow-modals",
                "base-uri 'none'",
                "default-src 'none'",
                scriptSrc,
                "style-src 'self' 'unsafe-inline'",
                "img-src 'self' data: https:",
                "font-src 'self' data:",
                "connect-src 'none'",
                "form-action 'none'",
                "frame-src 'none'",
                "object-src 'none'"
        );
    }
}
