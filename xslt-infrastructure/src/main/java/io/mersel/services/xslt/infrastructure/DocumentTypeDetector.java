package io.mersel.services.xslt.infrastructure;

import io.mersel.services.xslt.application.enums.DocumentType;
import io.mersel.services.xslt.application.interfaces.DocumentTypeDetectionException;
import io.mersel.services.xslt.application.interfaces.IDocumentTypeDetector;
import io.mersel.services.xslt.infrastructure.security.SecurityEventType;
import io.mersel.services.xslt.infrastructure.security.SecurityEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * SAX tabanlı XML belge türü tespit implementasyonu.
 * <p>
 * Performans için full DOM parse yapmaz — sadece root element, namespace URI,
 * namespace prefix, e-Defter belgelerinde {@code xbrli:context id} attribute'ı ve
 * e-Arşiv raporlarında {@code baslik}'tan sonraki içerik elementi okunur.
 * <p>
 * Tespit kuralları:
 * <ul>
 *   <li>UBL-TR namespace ({@code urn:oasis:...:*-2}) → root element adına göre belge türü</li>
 *   <li>e-Arşiv namespace ({@code http://earsiv.efatura.gov.tr}) → {@code eArsivVeri} kökü
 *       EARCHIVE_DATA; diğer köklerde {@code baslik}'tan sonraki içerik elementine göre rapor
 *       ailesi, tanınmayan içerikte EARCHIVE_REPORT</li>
 *   <li>e-Defter namespace ({@code http://www.edefter.gov.tr}) + prefix "edefter" → root element ve context id'ye göre</li>
 *   <li>e-Envanter namespace ({@code http://www.edefter.gov.tr}) + prefix "envanter" → root element'e göre</li>
 * </ul>
 */
@Service
public class DocumentTypeDetector implements IDocumentTypeDetector {

    private static final Logger log = LoggerFactory.getLogger(DocumentTypeDetector.class);

    /** Harici entity bildirimi; grup: adres. */
    private static final Pattern EXTERNAL_ENTITY = Pattern.compile(
            "<!ENTITY\\s++(?:%\\s++)?+\\S++\\s++(?:SYSTEM|PUBLIC\\s++(?:\"[^\"]*+\"|'[^']*+'))\\s++[\"']([^\"']*+)");

    // ── Namespace sabitleri ──
    private static final String NS_EDEFTER = "http://www.edefter.gov.tr";
    private static final String NS_EARCHIVE = "http://earsiv.efatura.gov.tr";
    /** Genel e-Arşiv paketindeki {@code eArsivVeri.xsd} kökü (serbest meslek makbuzu verisi). */
    private static final String EARCHIVE_DATA_ROOT = "eArsivVeri";
    private static final String NS_UBL_PREFIX = "urn:oasis:names:specification:ubl:schema:xsd:";

    // ── UBL-TR root element → DocumentType eşlemesi ──
    private static final Map<String, DocumentType> UBL_ROOT_MAP = Map.of(
            "Invoice", DocumentType.INVOICE,
            "CreditNote", DocumentType.CREDIT_NOTE,
            "DespatchAdvice", DocumentType.DESPATCH_ADVICE,
            "ReceiptAdvice", DocumentType.RECEIPT_ADVICE,
            "ApplicationResponse", DocumentType.APPLICATION_RESPONSE
    );

    /**
     * eArsivRaporu içerik elementi → rapor ailesi eşlemesi.
     * <p>
     * GİB bu ürünleri kendi paketlerindeki {@code eArsiv.xsd} ile yayınlıyor; şemalar
     * aynı namespace'te aynı kök elementi farklı içerik modelleriyle tanımladığı için
     * birleştirilemez. Listede olmayan içerik elementleri (fatura, mustahsilMakbuz,
     * serbestMeslekMakbuz, mRapor, ymRapor) genel e-Arşiv paketi şemasına düşer.
     * e-Adisyon da genel XSD kullanır; uyumsuz Schematron'u atlamak için ayrı türdür.
     * <p>
     * {@code bankReceipt} genel pakette de tanımlı ama içerik modeli e-Dekont paketindeki
     * sürümden farklı. GİB'in e-Dekont rapor örnekleri paket sürümüne uyduğu ve o sürüm
     * belirgin biçimde daha kapsamlı olduğu için ürün paketi şeması esas alınır.
     */
    private static final Map<String, DocumentType> EARCHIVE_CONTENT_MAP = Map.of(
            "adisyon", DocumentType.EARCHIVE_REPORT_EADISYON,
            "adisyonIptal", DocumentType.EARCHIVE_REPORT_EADISYON,
            "belge", DocumentType.EARCHIVE_REPORT_EDOVIZ,
            "belgeIptal", DocumentType.EARCHIVE_REPORT_EDOVIZ,
            "bankReceipt", DocumentType.EARCHIVE_REPORT_EDEKONT,
            "bankReceiptIptal", DocumentType.EARCHIVE_REPORT_EDEKONT,
            "eGiderPusulasi", DocumentType.EARCHIVE_REPORT_EGIDER_PUSULASI,
            "eGiderPusulasiIptal", DocumentType.EARCHIVE_REPORT_EGIDER_PUSULASI
    );

    // ── e-Defter / e-Envanter context id sabitleri ──
    private static final String CONTEXT_JOURNAL = "journal_context";
    private static final String CONTEXT_LEDGER = "ledger_context";
    private static final String CONTEXT_ASSETS = "assets_context";

    @Override
    public DocumentType detect(byte[] xmlContent) throws DocumentTypeDetectionException {
        if (xmlContent == null || xmlContent.length == 0) {
            throw new DocumentTypeDetectionException("XML içeriği boş");
        }

        try {
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(true);
            // XXE koruma
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);

            SAXParser parser = factory.newSAXParser();
            var handler = new DetectionHandler();

            try {
                parser.parse(new ByteArrayInputStream(xmlContent), handler);
            } catch (DetectionCompleteException e) {
                // Normal akış — parse erken durduruldu, sonuç handler'da
            }

            DocumentType result = handler.getDetectedType();
            if (result == null) {
                throw new DocumentTypeDetectionException(
                        "Belge türü tespit edilemedi. Tanınmayan namespace veya root element: "
                                + "namespace=" + handler.getRootNamespace()
                                + ", prefix=" + handler.getRootPrefix()
                                + ", localName=" + handler.getRootLocalName(),
                        handler.getRootNamespace(), handler.getRootLocalName());
            }

            log.debug("Belge türü tespit edildi: {} (namespace={}, root={})",
                    result, handler.getRootNamespace(), handler.getRootLocalName());
            return result;

        } catch (DocumentTypeDetectionException e) {
            throw e;
        } catch (Exception e) {
            reportIfDoctype(e, xmlContent);
            throw new DocumentTypeDetectionException("XML parse hatası: " + e.getMessage(), e);
        }
    }

    /** DOCTYPE yüzünden reddedilen belgeyi kaydeder; harici entity bildiriyorsa XXE denemesi sayılır. */
    private static void reportIfDoctype(Exception e, byte[] xmlContent) {
        if (e.getMessage() == null || !e.getMessage().contains("disallow-doctype-decl")) {
            return;
        }
        String prolog = new String(xmlContent, 0, Math.min(xmlContent.length, 64 * 1024), StandardCharsets.ISO_8859_1);
        var entity = EXTERNAL_ENTITY.matcher(prolog);
        if (entity.find()) {
            SecurityEvents.report(SecurityEventType.XXE, entity.group(1));
        } else {
            SecurityEvents.report(SecurityEventType.DOCTYPE_REJECTED, "<!DOCTYPE>");
        }
    }

    /**
     * Kökü, belgenin geri kalanına ve namespace önekine bakılmadan yerleşik bir türe çözülen
     * belgeleri tanır: UBL-TR namespace'inde tanınan kök adları ve e-Arşiv namespace'indeki tüm
     * kökler. Özel belge türü tanımlarının bu köklerle çakışmasını engellemek için kullanılır
     * (yerleşik tespit önce çalıştığı için böyle bir tanım hiç uygulanmaz). Önek veya bağlama göre
     * çözülen e-Defter kökleri dahil değildir.
     */
    static boolean isBuiltInRoot(String namespace, String localName) {
        return resolveRootOnly(namespace, localName) != null;
    }

    /**
     * Yalnız namespace ve yerel addan çözülen yerleşik tür; e-Arşiv raporlarında içerik
     * elementine bakılmadan önceki genel rapor türü.
     */
    private static DocumentType resolveRootOnly(String namespace, String localName) {
        // UBL-TR namespace
        if (namespace != null && namespace.startsWith(NS_UBL_PREFIX)) {
            return UBL_ROOT_MAP.get(localName);
        }

        // e-Arşiv namespace: eArsivVeri ayrı bir kök ve şemadır; diğer kökler rapor ailesidir.
        if (NS_EARCHIVE.equals(namespace)) {
            return EARCHIVE_DATA_ROOT.equals(localName)
                    ? DocumentType.EARCHIVE_DATA
                    : DocumentType.EARCHIVE_REPORT;
        }
        return null;
    }

    // ── SAX Handler ─────────────────────────────────────────────────

    /**
     * Parse'ı erken durdurmak için kullanılan sentinel exception.
     * Tüm gerekli bilgi toplandığında fırlatılır.
     */
    private static class DetectionCompleteException extends SAXException {
        DetectionCompleteException() {
            super("Detection complete");
        }
    }

    /**
     * SAX ContentHandler — root element bilgisi ve e-Defter context id'sini toplar.
     */
    private static class DetectionHandler extends DefaultHandler {

        private DocumentType detectedType;

        private String rootNamespace;
        private String rootPrefix;
        private String rootLocalName;

        // e-Defter defter root'u için context id aranıyor mu?
        private boolean searchingForContextId = false;
        // e-Arşiv raporunda ürün ailesini belirleyen içerik elementi aranıyor mu?
        private boolean searchingForEarchiveContent = false;
        private int depth = 0;

        DocumentType getDetectedType() {
            return detectedType;
        }

        String getRootNamespace() {
            return rootNamespace;
        }

        String getRootPrefix() {
            return rootPrefix;
        }

        String getRootLocalName() {
            return rootLocalName;
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes)
                throws SAXException {

            depth++;

            // İlk element = root element
            if (depth == 1) {
                rootNamespace = uri;
                rootLocalName = localName;

                // Prefix'i qName'den çıkar (ör: "edefter:defter" → "edefter")
                int colonIdx = qName.indexOf(':');
                rootPrefix = (colonIdx > 0) ? qName.substring(0, colonIdx) : "";

                detectedType = resolveFromRoot(uri, rootPrefix, localName);

                // e-Arşiv raporlarında ürün ailesi kök elementten anlaşılmaz: GİB her ürün
                // paketinde aynı eArsivRaporu kökünü farklı bir eArsiv.xsd ile yayınlıyor.
                // Ayrım baslik'tan sonraki içerik elementiyle yapılır; genel rapor türü
                // fallback olarak kalır.
                if (detectedType == DocumentType.EARCHIVE_REPORT) {
                    searchingForEarchiveContent = true;
                    return; // Parse'a devam et
                }

                // e-Defter "defter" ve "berat" root'larında context id araması gerekiyor.
                // "berat" için: GIB hem e-Defter beratını hem envanter beratını
                // edefter:berat root'u ile yayınlıyor, ayrım context id ile yapılır.
                if (detectedType == null && NS_EDEFTER.equals(uri) && "edefter".equals(rootPrefix)
                        && ("defter".equals(localName) || "berat".equals(localName))) {
                    searchingForContextId = true;
                    return; // Parse'a devam et
                }

                if (detectedType != null) {
                    throw new DetectionCompleteException();
                }

                // Tanınmayan — parse'a devam edip bağlam aranmayacak
                if (!searchingForContextId) {
                    throw new DetectionCompleteException();
                }
            }

            // e-Arşiv rapor ailesi araması: baslik'tan sonraki ilk içerik elementi belirleyici
            if (searchingForEarchiveContent && depth == 2) {
                if ("baslik".equals(localName)) {
                    return; // Başlığı (imza bölümü dahil) atla
                }
                DocumentType contentType = EARCHIVE_CONTENT_MAP.get(localName);
                if (contentType != null) {
                    detectedType = contentType;
                }
                throw new DetectionCompleteException();
            }

            // e-Defter/envanter context id araması: xbrli:context elementini bul
            if (searchingForContextId && "context".equals(localName)) {
                String id = attributes.getValue("id");
                if ("defter".equals(rootLocalName)) {
                    // edefter:defter → yevmiye veya kebir
                    if (CONTEXT_JOURNAL.equals(id)) {
                        detectedType = DocumentType.EDEFTER_YEVMIYE;
                        throw new DetectionCompleteException();
                    } else if (CONTEXT_LEDGER.equals(id)) {
                        detectedType = DocumentType.EDEFTER_KEBIR;
                        throw new DetectionCompleteException();
                    }
                } else if ("berat".equals(rootLocalName)) {
                    // edefter:berat → context id'ye göre envanter veya e-defter beratı
                    if (CONTEXT_ASSETS.equals(id)) {
                        detectedType = DocumentType.ENVANTER_BERAT;
                        throw new DetectionCompleteException();
                    } else if (CONTEXT_JOURNAL.equals(id) || CONTEXT_LEDGER.equals(id)) {
                        detectedType = DocumentType.EDEFTER_BERAT;
                        throw new DetectionCompleteException();
                    }
                }
            }
        }

        @Override
        public void endElement(String uri, String localName, String qName) throws SAXException {
            depth--;
        }

        /**
         * Root element bilgisinden belge türünü çözümler.
         * e-Defter "defter" root'u hariç — o context id gerektirir.
         */
        private DocumentType resolveFromRoot(String namespace, String prefix, String localName) {
            // UBL-TR ve e-Arşiv namespace'leri: önekten bağımsız
            if ((namespace != null && namespace.startsWith(NS_UBL_PREFIX)) || NS_EARCHIVE.equals(namespace)) {
                return resolveRootOnly(namespace, localName);
            }

            // e-Defter / e-Envanter namespace
            if (NS_EDEFTER.equals(namespace)) {
                if ("edefter".equals(prefix)) {
                    return resolveEdefter(localName);
                }
                if ("envanter".equals(prefix)) {
                    return resolveEnvanter(localName);
                }
            }

            return null;
        }

        /**
         * edefter: prefix'li root element'ten belge türünü çözümler.
         * "defter" ve "berat" root'ları null döner — context id araması gerekir.
         * (GIB hem e-Defter hem envanter beratını edefter:berat olarak yayınlıyor.)
         */
        private DocumentType resolveEdefter(String localName) {
            return switch (localName) {
                case "defterRaporu" -> DocumentType.EDEFTER_RAPOR;
                case "berat" -> null;  // context id gerekli — assets_context = envanter beratı
                case "defter" -> null; // context id gerekli — journal/ledger_context
                default -> null;
            };
        }

        /**
         * envanter: prefix'li root element'ten belge türünü çözümler.
         */
        private DocumentType resolveEnvanter(String localName) {
            return switch (localName) {
                case "defter" -> DocumentType.ENVANTER_DEFTER;
                case "berat" -> DocumentType.ENVANTER_BERAT;
                default -> null;
            };
        }
    }
}
