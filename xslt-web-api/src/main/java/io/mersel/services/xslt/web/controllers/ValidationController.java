package io.mersel.services.xslt.web.controllers;

import io.mersel.services.xslt.application.enums.DocumentType;
import io.mersel.services.xslt.application.enums.SchemaValidationType;
import io.mersel.services.xslt.application.enums.SchematronValidationType;
import io.mersel.services.xslt.application.interfaces.DocumentTypeDetectionException;
import io.mersel.services.xslt.application.interfaces.ICustomDocumentTypeRegistry;
import io.mersel.services.xslt.application.interfaces.IDocumentTypeDetector;
import io.mersel.services.xslt.application.interfaces.ISchemaValidator;
import io.mersel.services.xslt.application.interfaces.ISchematronValidator;
import io.mersel.services.xslt.application.interfaces.IValidationProfileService;
import io.mersel.services.xslt.application.models.CustomDocumentType;
import io.mersel.services.xslt.application.models.DocumentTypeMapping;
import io.mersel.services.xslt.application.models.SchematronCustomAssertion;
import io.mersel.services.xslt.application.models.SchematronError;
import io.mersel.services.xslt.application.models.SuppressionResult;
import io.mersel.services.xslt.application.models.ValidationResponse;
import io.mersel.services.xslt.application.models.XsdOverride;
import io.mersel.services.xslt.application.models.XsltServiceResponse;
import io.mersel.services.xslt.infrastructure.diagnostics.XsltMetrics;
import io.mersel.services.xslt.infrastructure.security.SecurityEvents;
import io.mersel.services.xslt.web.dto.ValidationRequestDto;
import io.mersel.services.xslt.web.infrastructure.SecurityEventDetails;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.*;

/**
 * XML doğrulama endpoint'i.
 * <p>
 * XML belge türünü otomatik tespit eder ve uygun XSD + Schematron doğrulaması uygular.
 * Tek zorunlu parametre: XML belgesi ({@code source}).
 * <p>
 * Profil tabanlı bastırma (suppression) desteği ile belirli doğrulama hatalarının
 * filtrelenmesini sağlar.
 */
@RestController
@RequestMapping("/v1")
@Tag(name = "Validation", description = "XML Schema ve Schematron doğrulama işlemleri")
public class ValidationController {

    private static final Logger log = LoggerFactory.getLogger(ValidationController.class);

    @Value("${xslt.limits.max-validation-size-mb:${XSLT_MAX_VALIDATION_SIZE_MB:100}}")
    private int maxValidationSizeMb;

    private final IDocumentTypeDetector documentTypeDetector;
    private final ISchemaValidator schemaValidator;
    private final ISchematronValidator schematronValidator;
    private final IValidationProfileService profileService;
    private final ICustomDocumentTypeRegistry customDocumentTypes;
    private final XsltMetrics xsltMetrics;
    private final ObjectMapper objectMapper;

    public ValidationController(IDocumentTypeDetector documentTypeDetector,
                                ISchemaValidator schemaValidator,
                                ISchematronValidator schematronValidator,
                                IValidationProfileService profileService,
                                ICustomDocumentTypeRegistry customDocumentTypes,
                                XsltMetrics xsltMetrics,
                                ObjectMapper objectMapper) {
        this.documentTypeDetector = documentTypeDetector;
        this.schemaValidator = schemaValidator;
        this.schematronValidator = schematronValidator;
        this.profileService = profileService;
        this.customDocumentTypes = customDocumentTypes;
        this.xsltMetrics = xsltMetrics;
        this.objectMapper = objectMapper;
    }

    @Operation(
            summary = "XML Doğrulama (Otomatik Tespit)",
            description = """
                    XML belgesinin türünü otomatik tespit eder ve uygun Schema (XSD) + Schematron kurallarına göre doğrular.
                    
                    **Desteklenen Belge Türleri:**
                    - UBL-TR: Invoice, CreditNote, DespatchAdvice, ReceiptAdvice, ApplicationResponse
                    - e-Arşiv: EArchive Report
                    - e-Defter: Yevmiye, Kebir, Berat, Rapor
                    - e-Envanter: Defter, Berat
                    
                    **Otomatik Tespit:** Belge türü XML namespace, root element ve e-Defter belgelerinde xbrli:context id bilgisinden tespit edilir.

                    **Özel Belge Türleri:** Kök elementi tanınmayan belgeler, asset dizinindeki `custom-document-types.yml` tanımlarıyla (namespace + root element) eşleşirse tanımdaki XSD ve opsiyonel Schematron ile doğrulanır; `detectedDocumentType` tanımın `id` değeridir.

                    **Profil Desteği:** `profile` parametresi ile önceden tanımlı bastırma profili uygulanabilir.
                    """
    )
    @PostMapping(value = "/validate", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<XsltServiceResponse<ValidationResponse>> validate(
            @ModelAttribute @Valid ValidationRequestDto requestDto) throws IOException {

        // ── Input doğrulama ──
        if (requestDto.getSource() == null || requestDto.getSource().isEmpty()) {
            return ResponseEntity.badRequest().body(XsltServiceResponse.error("XML belgesi boş olamaz"));
        }
        if (requestDto.getSource().getSize() > maxValidationSizeMb * 1024L * 1024L) {
            return ResponseEntity.badRequest().body(XsltServiceResponse.error(
                    "Belge boyutu çok büyük: " + (requestDto.getSource().getSize() / (1024 * 1024))
                            + " MB. Maksimum izin verilen: " + maxValidationSizeMb + " MB"));
        }

        // Güvenlik olayı olursa yazılacak bilgiler
        SecurityEventDetails.describeDocument(requestDto.getSource());
        SecurityEvents.detail("Doğrulama profili", requestDto::getProfile);

        byte[] source = requestDto.getSource().getBytes();
        var response = new ValidationResponse();

        // ── Belge türü tespiti ──
        // Yerleşik kurallar önceliklidir; tanınmayan kök, asset dizinindeki özel tanımlarla eşleştirilir.
        String detectedType;
        String schemaKey;
        String xsdPath;
        SchematronValidationType schematronType;
        SchemaValidationType schemaType = null;
        CustomDocumentType customType = null;
        try {
            DocumentType documentType = documentTypeDetector.detect(source);

            // Eşleştirme tablosundan XSD ve Schematron tiplerini çöz
            schemaType = DocumentTypeMapping.SCHEMA_MAP.get(documentType);
            if (schemaType == null) {
                return ResponseEntity.badRequest().body(XsltServiceResponse.error(
                        "Tespit edilen belge türü için doğrulama eşleştirmesi bulunamadı: " + documentType));
            }
            schematronType = DocumentTypeMapping.SCHEMATRON_MAP.get(documentType);
            detectedType = documentType.name();
            schemaKey = schemaType.name();
            xsdPath = DocumentTypeMapping.XSD_PATH_MAP.get(documentType);
        } catch (DocumentTypeDetectionException e) {
            customType = e.getRootLocalName() != null
                    ? customDocumentTypes.findByRoot(e.getRootNamespace(), e.getRootLocalName()).orElse(null)
                    : null;
            if (customType == null) {
                log.warn("Belge türü tespit edilemedi: {}", e.getMessage());
                return ResponseEntity.badRequest().body(XsltServiceResponse.error(
                        "Belge türü tespit edilemedi: " + e.getMessage()));
            }
            detectedType = customType.id();
            schemaKey = customType.id();
            xsdPath = customType.xsdPath();
            schematronType = customType.schematronType();
        }

        // ── Tespit bilgilerini response'a yaz ──
        response.setDetectedDocumentType(detectedType);
        response.setAppliedXsd(fileName(xsdPath));
        response.setAppliedXsdPath(xsdPath);
        if (schematronType != null) {
            response.setAppliedSchematron(schematronType.name());
            response.setAppliedSchematronPath(DocumentTypeMapping.SCHEMATRON_PATH_MAP.get(schematronType));
        }

        log.info("Doğrulama isteği — Tespit: {}{}, XSD: {}, SCH: {}, Profil: {}, Parametre: {}",
                detectedType, customType != null ? " (özel)" : "", schemaKey, schematronType,
                requestDto.getProfile(),
                requestDto.getParameters() != null ? requestDto.getParameters() : "yok");

        // Metrics
        xsltMetrics.recordValidation(schemaKey, schematronType != null ? schematronType.name() : "SKIPPED");

        // Ad-hoc bastırma kurallarını parse et
        List<String> additionalSuppressions = parseSuppressions(requestDto.getSuppressions());
        String profileName = requestDto.getProfile();

        // Aktif doğrulama tiplerini topla (scope filtresi için)
        Set<String> activeTypes = new LinkedHashSet<>();
        activeTypes.add(schemaKey);
        if (schematronType != null) activeTypes.add(schematronType.name());

        // ── Schema (XSD) doğrulama ──
        try {
            // Profil bazlı XSD override'larını çözümle
            List<XsdOverride> xsdOverrides = profileService.resolveXsdOverrides(profileName, schemaKey);

            List<String> schemaErrors = customType != null
                    ? schemaValidator.validateCustom(source, customType.id(), xsdOverrides, profileName)
                    : schemaValidator.validate(source, schemaType, xsdOverrides, profileName);

            // XSD bastırma uygula (scope-aware)
            List<String> activeSchemaErrors = profileService.applyXsdSuppressions(
                    schemaErrors, profileName, additionalSuppressions, activeTypes);
            response.setSchemaValidationErrors(activeSchemaErrors);
            response.setValidSchema(activeSchemaErrors.isEmpty());
        } catch (Exception e) {
            response.setValidSchema(false);
            response.setSchemaValidationErrors(List.of("XSD doğrulama hatası: " + e.getMessage()));
        }

        if (schematronType == null) {
            // Uyumlu Schematron bulunmayan raporlarda yalnızca XSD sonucu belirleyicidir.
            response.setValidSchematron(true);
            response.setSchematronValidationErrors(List.of());
        } else {
            // ── Schematron parametreleri ──
            Map<String, String> schematronParameters = parseParameters(requestDto.getParameters());

            // ── Schematron doğrulama ──
            try {
                // Orijinal dosya adı — e-Defter Schematron base-uri() kontrolü için gerekli
                String sourceFileName = requestDto.getSource().getOriginalFilename();

                // Profil bazlı özel Schematron kurallarını çözümle
                List<SchematronCustomAssertion> customSchematronRules = profileService.resolveSchematronRules(
                        profileName, schematronType.name());

                List<SchematronError> rawSchematronErrors = schematronValidator.validate(
                        source, schematronType, sourceFileName,
                        customSchematronRules, profileName, schematronParameters);

                // Schematron bastırma uygula (scope-aware)
                SuppressionResult suppressionResult = profileService.applySchematronSuppressions(
                        rawSchematronErrors, profileName, additionalSuppressions, activeTypes);

                response.setSchematronValidationErrors(suppressionResult.activeErrors());
                response.setValidSchematron(suppressionResult.activeErrors().isEmpty());

                // Bastırma bilgisi — profil veya ek kurallar uygulandıysa ekle
                if ((profileName != null && !profileName.isBlank()) || !additionalSuppressions.isEmpty()) {
                    response.setSuppressionInfo(buildSuppressionInfo(suppressionResult, rawSchematronErrors.size()));
                }

            } catch (Exception e) {
                response.setValidSchematron(false);
                response.setSchematronValidationErrors(List.of(
                        new SchematronError(null, null, "Schematron doğrulama hatası: " + e.getMessage())));
            }

        }

        log.info("Doğrulama tamamlandı — Tür: {}, Schema: {}, Schematron: {}{}",
                detectedType,
                response.isValidSchema() ? "Geçerli" : "Geçersiz",
                response.isValidSchematron() ? "Geçerli" : "Geçersiz",
                profileName != null ? " (profil: " + profileName + ")" : "");

        int schemaErrors = response.getSchemaValidationErrors() != null ? response.getSchemaValidationErrors().size() : 0;
        int schematronErrors = response.getSchematronValidationErrors() != null ? response.getSchematronValidationErrors().size() : 0;
        xsltMetrics.recordValidationErrors(schemaErrors, schematronErrors);

        // Belge tipi bazlı doğrulama dağılımı
        boolean overallValid = response.isValidSchema() && response.isValidSchematron();
        xsltMetrics.recordDocumentTypeValidation(detectedType, overallValid);

        // Profil kullanım metrikleri
        if (profileName != null && !profileName.isBlank()) {
            int suppressedCount = response.getSuppressionInfo() != null
                    ? ((Number) response.getSuppressionInfo().getOrDefault("suppressedCount", 0)).intValue()
                    : 0;
            xsltMetrics.recordProfileUsage(profileName, suppressedCount);
        }

        return ResponseEntity.ok(XsltServiceResponse.success(response));
    }

    private static String fileName(String path) {
        if (path == null) return null;
        int idx = path.lastIndexOf('/');
        return idx >= 0 ? path.substring(idx + 1) : path;
    }

    /**
     * JSON array formatındaki parametre stringini {@code Map<String, String>} olarak parse eder.
     * <p>
     * Beklenen format: {@code [{"key":"param1","value":"val1"},{"key":"param2","value":"val2"}]}
     *
     * @return Parse edilen parametre map'i; boş veya geçersiz ise boş map
     */
    private Map<String, String> parseParameters(String parametersJson) {
        if (parametersJson == null || parametersJson.isBlank()) {
            return Map.of();
        }
        try {
            List<Map<String, String>> entries = objectMapper.readValue(
                    parametersJson, new TypeReference<>() {});
            if (entries.size() > 50) {
                log.warn("Parametre sayısı sınırı aşıldı: {} (max: 50)", entries.size());
                return Map.of();
            }
            var result = new LinkedHashMap<String, String>();
            for (var entry : entries) {
                String key = entry.get("key");
                String value = entry.get("value");
                if (key != null && !key.isBlank()) {
                    result.put(key, value != null ? value : "");
                }
            }
            return result;
        } catch (Exception e) {
            log.warn("Parametre JSON parse hatası: {}", e.getMessage());
            return Map.of();
        }
    }

    /**
     * Virgülle ayrılmış bastırma kurallarını parse eder.
     */
    private List<String> parseSuppressions(String suppressions) {
        if (suppressions == null || suppressions.isBlank()) {
            return List.of();
        }
        return Arrays.stream(suppressions.split(","))
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .filter(s -> s.length() <= 500) // Kural uzunluk sınırı (XPath test ifadeleri uzun olabilir)
                .toList();
    }

    /**
     * Bastırma bilgisi haritasını oluşturur.
     */
    private Map<String, Object> buildSuppressionInfo(SuppressionResult result, int totalRawErrors) {
        var info = new LinkedHashMap<String, Object>();
        info.put("profile", result.profileName());
        info.put("totalRawErrors", totalRawErrors);
        info.put("suppressedCount", result.suppressedCount());
        info.put("suppressedErrors", result.suppressedErrors());
        return info;
    }
}
