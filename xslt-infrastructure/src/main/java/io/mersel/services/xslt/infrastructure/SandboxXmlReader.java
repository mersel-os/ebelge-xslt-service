package io.mersel.services.xslt.infrastructure;

import io.mersel.services.xslt.infrastructure.security.SecurityEventType;
import io.mersel.services.xslt.infrastructure.security.SecurityEvents;
import net.sf.saxon.trans.XPathException;
import org.xml.sax.EntityResolver;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.DefaultHandler2;
import org.xml.sax.ext.EntityResolver2;
import org.xml.sax.helpers.XMLFilterImpl;

import javax.xml.XMLConstants;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@link XsltSandbox} içindeki XSLT ve XML'leri okuyan ayrıştırıcı.
 * <p>
 * Dosya sistemine ve ağa çıkmaz. Standart W3C DTD'leri ({@link BundledDtds}) uygulamayla gelen
 * kopyadan okunur, çünkü eski şablonlar {@code &nbsp;} gibi entity'leri XHTML DTD'sinden alır.
 * Diğer harici DTD'ler açılmaz: XSLT'de hata verir, girdi XML'inde yok sayılır. DTD'si okunmadığı için
 * tanımsız kalan bir entity metinden sessizce düşmez, ayrıştırma hatası olur.
 * Harici genel entity'ler ({@code <!ENTITY x SYSTEM "...">}) çözülmez, yerleri boş kalır.
 * <p>
 * Hata mesajları {@code X-Xslt-Custom-Error} header'ına taşındığı için ISO-8859-1 dışı karakter
 * (ı, ş, ğ, uzun tire) içermez; bkz. {@link XsltSandbox}.
 */
final class SandboxXmlReader extends XMLFilterImpl implements EntityResolver2 {

    /**
     * DTD okuma açıktır ki standart DTD'ler {@link #resolveEntity} ile verilebilsin. Resolver her isteği ya
     * paketten karşılar ya boş bırakır ya da reddeder. {@code FEATURE_SECURE_PROCESSING}, resolver'ın
     * karşılamadığı bir adrese erişimi ayrıca yasaklar ({@code accessExternalDTD} boş) ve genişlemeyi sınırlar.
     */
    private static final Map<String, Boolean> FEATURES = Map.of(
            XMLConstants.FEATURE_SECURE_PROCESSING, true,
            XsltSandbox.EXTERNAL_GENERAL_ENTITIES, false,
            XsltSandbox.EXTERNAL_PARAMETER_ENTITIES, true,
            XsltSandbox.LOAD_EXTERNAL_DTD, true);

    private static final List<String> ENTITY_LIMITS =
            List.of("JAXP00010001", "JAXP00010003", "JAXP00010004", "JAXP00010007");

    private final boolean rejectUnknownDtd;
    /** Bildirilen harici entity'ler: ad → adres. */
    private final Map<String, String> externalEntities = new HashMap<>();

    private SandboxXmlReader(XMLReader parser, boolean rejectUnknownDtd) throws SAXException {
        super(parser);
        this.rejectUnknownDtd = rejectUnknownDtd;
        parser.setProperty("http://xml.org/sax/properties/declaration-handler", new DefaultHandler2() {
            @Override
            public void externalEntityDecl(String name, String publicId, String systemId) {
                externalEntities.put(name, systemId);
            }
        });
    }

    /** XSLT için: pakette olmayan bir harici DTD'yi reddeder. */
    static XMLReader forStylesheet() {
        return create(true);
    }

    /** Girdi XML'i için: pakette olmayan bir harici DTD'yi açmadan yok sayar. */
    static XMLReader forDocument() {
        return create(false);
    }

    private static XMLReader create(boolean rejectUnknownDtd) {
        try {
            var factory = SAXParserFactory.newDefaultInstance();
            factory.setNamespaceAware(true);
            factory.setXIncludeAware(false);
            for (var feature : FEATURES.entrySet()) {
                factory.setFeature(feature.getKey(), feature.getValue());
            }
            return new SandboxXmlReader(factory.newSAXParser().getXMLReader(), rejectUnknownDtd);
        } catch (ParserConfigurationException | SAXException e) {
            throw new IllegalStateException("Güvenli XML ayrıştırıcısı oluşturulamadı", e);
        }
    }

    /** Saxon, yapılandırmasındaki özellikleri kendisine verilen ayrıştırıcıya da uygular; buradakiler değişmez. */
    @Override
    public void setFeature(String name, boolean value) throws SAXNotRecognizedException, SAXNotSupportedException {
        if (!FEATURES.containsKey(name)) {
            super.setFeature(name, value);
        }
    }

    /**
     * Çözümleme değiştirilemez; Saxon bunu buradan anlar. {@code null} dönülürse {@code parse-xml-fragment()}
     * kendi çözümleyicisini bu ayrıştırıcıya takmayı dener, başaramayınca baştan ayrıştırır.
     */
    @Override
    public EntityResolver getEntityResolver() {
        return this;
    }

    @Override
    public void setEntityResolver(EntityResolver resolver) {
        // Bilerek boş.
    }

    @Override
    public void parse(InputSource input) throws SAXException, IOException {
        externalEntities.clear();
        try {
            super.parse(input);
        } catch (SAXException e) {
            reportIfEntityBomb(e);
            throw e;
        }
    }

    @Override
    public InputSource getExternalSubset(String name, String baseUri) {
        return null;
    }

    @Override
    public InputSource resolveEntity(String publicId, String systemId) throws SAXException {
        return resolveEntity(null, publicId, null, systemId);
    }

    @Override
    public InputSource resolveEntity(String name, String publicId, String baseUri, String systemId)
            throws SAXException {
        InputSource bundled = BundledDtds.find(publicId, absolute(baseUri, systemId));
        if (bundled != null) {
            return bundled;
        }
        SecurityEvents.report(isExternalRead(systemId) ? SecurityEventType.XXE : SecurityEventType.UNKNOWN_DTD, systemId);
        if (rejectUnknownDtd) {
            throw rejected("Güvenlik: Harici DTD engellendi (XSLT sandbox): " + systemId);
        }
        // null dönülürse ayrıştırıcı adresi kendisi açmaya çalışır.
        var empty = new InputSource(new StringReader(""));
        empty.setSystemId(systemId);
        return empty;
    }

    @Override
    public void skippedEntity(String name) throws SAXException {
        if (!externalEntities.containsKey(name)) {
            throw rejected("Entity bildirimi bulunamadi (harici DTD okunmuyor): &" + name + ";");
        }
        SecurityEvents.report(SecurityEventType.XXE, externalEntities.get(name));
        super.skippedEntity(name);
    }

    /**
     * DTD'nin kendisi eski bir belgeden gelebilir. Parametre entity'si ({@code <!ENTITY % x SYSTEM "…">}) ve
     * açıkça {@code file:} ile verilen bir DTD ise sunucudaki bir kaynağı okutma denemesidir.
     */
    private boolean isExternalRead(String systemId) {
        // JDK ayrıştırıcısı resolver'a entity adını vermez; bildirimlerdeki adresle eşleştirilir.
        return systemId != null && (systemId.strip().toLowerCase(Locale.ROOT).startsWith("file:")
                || externalEntities.entrySet().stream()
                        .anyMatch(entity -> entity.getKey().startsWith("%") && systemId.equals(entity.getValue())));
    }

    /** JDK'nın entity genişleme sınırları: sayı, tek entity boyutu, toplam boyut ve yerleştirme sayısı. */
    private static void reportIfEntityBomb(SAXException e) {
        String message = e.getMessage();
        if (message != null && ENTITY_LIMITS.stream().anyMatch(message::contains)) {
            SecurityEvents.report(SecurityEventType.ENTITY_BOMB, "JDK entity sınırı");
        }
    }

    /**
     * Saxon, içinde kendi hata tipi olan bir {@link SAXException}'ı olduğu gibi iletir. Diğerlerinde mesaj
     * olarak, bütün isteklerin paylaştığı hata raporlayıcısındaki son hatayı kullanır: bu isteğe başka bir
     * isteğin hatası yazılırdı.
     */
    private static SAXException rejected(String message) {
        return new SAXException(new XPathException(message, "FODC0002"));
    }

    private static String absolute(String baseUri, String systemId) {
        if (baseUri == null || systemId == null) {
            return systemId;
        }
        try {
            return URI.create(baseUri).resolve(systemId).toString();
        } catch (IllegalArgumentException e) {
            return systemId;
        }
    }
}
