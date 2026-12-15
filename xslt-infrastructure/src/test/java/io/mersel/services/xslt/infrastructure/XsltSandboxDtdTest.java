package io.mersel.services.xslt.infrastructure;

import io.mersel.services.xslt.application.enums.TransformType;
import io.mersel.services.xslt.application.interfaces.IXsltTransformer.TransformException;
import io.mersel.services.xslt.application.models.TransformRequest;
import io.mersel.services.xslt.application.models.TransformResult;
import io.mersel.services.xslt.infrastructure.SaxonXsltTransformerSandboxTest.ConnectionCounter;
import io.mersel.services.xslt.infrastructure.diagnostics.XsltMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import net.sf.saxon.s9api.Processor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import javax.xml.transform.stream.StreamSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * XSLT ve girdi XML'indeki harici DTD'lerin sandbox'taki davranışı: standart W3C DTD'leri paketteki
 * kopyadan okunur, diğerleri hiç açılmaz ve tanımsız kalan bir entity çıktıdan sessizce düşmez.
 */
@DisplayName("XSLT sandbox harici DTD")
class XsltSandboxDtdTest {

    private static final String SECRET = "DTD-GIZLI-4c1d";
    private static final String DEFAULT_OUTPUT = "VARSAYILAN-SABLON";
    private static final String TEMPLATE_PATH = "default_transformers/eInvoice_Base.xslt";
    private static final String NBSP = " ";

    private static final String XHTML_TRANSITIONAL =
            "PUBLIC \"-//W3C//DTD XHTML 1.0 Transitional//EN\" \"http://www.w3.org/TR/xhtml1/DTD/xhtml1-transitional.dtd\"";

    enum StylesheetPath { CUSTOM, DEFAULT }

    @TempDir
    Path tempDir;

    // ── Paketteki standart DTD'ler ─────────────────────────────────

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
            "-//W3C//DTD XHTML 1.0 Transitional//EN | http://www.w3.org/TR/xhtml1/DTD/xhtml1-transitional.dtd",
            "-//W3C//DTD XHTML 1.0 Strict//EN       | http://www.w3.org/TR/xhtml1/DTD/xhtml1-strict.dtd",
            "-//W3C//DTD XHTML 1.0 Frameset//EN     | http://www.w3.org/TR/xhtml1/DTD/xhtml1-frameset.dtd",
            "-//W3C//DTD XHTML 1.1//EN              | http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd"})
    @DisplayName("XHTML DTD'sindeki entity'ler metinde ve öznitelikte korunur")
    void xhtmlEntitiesAreKept(String publicId, String systemId) throws Exception {
        String xslt = stylesheet("<!DOCTYPE xsl:stylesheet PUBLIC \"" + publicId + "\" \"" + systemId + "\">",
                "<p title=\"X&nbsp;Y&uuml;Z\">[A&nbsp;B&copy;C&uuml;D&euro;E]</p>");

        for (var path : StylesheetPath.values()) {
            var result = transform(path, xslt, invoice("", ""));

            assertOwnTemplateUsed(path, result);
            assertThat(normalized(result))
                    .contains("[A" + NBSP + "B©CüD€E]")
                    .contains("title=\"X" + NBSP + "YüZ\"");
        }
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(StylesheetPath.class)
    @DisplayName("Parametre entity'siyle eklenen W3C karakter seti çalışır")
    void characterEntitySetIsLoaded(StylesheetPath path) throws Exception {
        String xslt = stylesheet("""
                <!DOCTYPE xsl:stylesheet [
                    <!ENTITY % latin PUBLIC "-//W3C//ENTITIES Latin 1 for XHTML//EN"
                        "http://www.w3.org/TR/xhtml1/DTD/xhtml-lat1.ent">
                    %latin;
                ]>""", "<p>[A&nbsp;B&copy;C]</p>");

        var result = transform(path, xslt, invoice("", ""));

        assertOwnTemplateUsed(path, result);
        assertThat(normalized(result)).contains("[A" + NBSP + "B©C]");
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(StylesheetPath.class)
    @DisplayName("Standart DTD'nin kopyası okunur, system id'deki dosya açılmaz")
    void bundledCopyIsUsedInsteadOfSystemId(StylesheetPath path) throws Exception {
        Path fake = Files.writeString(tempDir.resolve("xhtml1-transitional.dtd"),
                "<!ENTITY nbsp \"" + SECRET + "\">");
        String xslt = stylesheet("<!DOCTYPE xsl:stylesheet PUBLIC \"-//W3C//DTD XHTML 1.0 Transitional//EN\" \""
                + fake.toUri() + "\">", "<p>[A&nbsp;B]</p>");

        var result = transform(path, xslt, invoice("", ""));

        assertOwnTemplateUsed(path, result);
        assertThat(normalized(result)).contains("[A" + NBSP + "B]").doesNotContain(SECRET);
    }

    @Test
    @DisplayName("Girdi XML'indeki XHTML DTD entity'leri korunur")
    void xhtmlEntitiesInDocumentAreKept() throws Exception {
        var result = transform(StylesheetPath.CUSTOM, ECHO_NOTE,
                invoice("<!DOCTYPE Invoice " + XHTML_TRANSITIONAL + ">", "A&nbsp;B&uuml;C"));

        assertOwnTemplateUsed(StylesheetPath.CUSTOM, result);
        assertThat(normalized(result)).contains("NOTE=[A" + NBSP + "BüC]");
    }

    @Test
    @DisplayName("parse-xml() içindeki XHTML DTD entity'leri korunur")
    void xhtmlEntitiesInParseXmlAreKept() throws Exception {
        String xslt = stylesheet("", """
                <xsl:variable name="xml"><![CDATA[<!DOCTYPE p %s><p>A&nbsp;B</p>]]></xsl:variable>
                <p>PX=[<xsl:value-of select="parse-xml(string($xml))"/>]</p>""".formatted(XHTML_TRANSITIONAL));

        var result = transform(StylesheetPath.CUSTOM, xslt, invoice("", ""));

        assertOwnTemplateUsed(StylesheetPath.CUSTOM, result);
        assertThat(normalized(result)).contains("PX=[A" + NBSP + "B]");
    }

    // ── Pakette olmayan DTD'ler ────────────────────────────────────

    @ParameterizedTest(name = "{0}")
    @CsvSource({"SYSTEM_DTD", "PARAMETER_ENTITY"})
    @DisplayName("XSLT'deki bilinmeyen harici DTD açılmaz, şablon hatayla reddedilir")
    void unknownDtdInStylesheetIsRejected(String kind) throws Exception {
        String uri = Files.writeString(tempDir.resolve("own.dtd"), "<!ENTITY nbsp \"" + SECRET + "\">")
                .toUri().toString();
        String doctype = kind.equals("SYSTEM_DTD")
                ? "<!DOCTYPE xsl:stylesheet SYSTEM \"" + uri + "\">"
                : "<!DOCTYPE xsl:stylesheet [<!ENTITY % own SYSTEM \"" + uri + "\"> %own;]>";
        // Öznitelikteki tanımsız entity'yi ayrıştırıcı bildirmez; DTD baştan reddedilmezse sessizce kaybolur.
        String xslt = stylesheet(doctype, "<p title=\"X&nbsp;Y\">A</p>");

        var result = transform(StylesheetPath.CUSTOM, xslt, invoice("", ""));

        assertThat(result.isDefaultXslUsed()).isTrue();
        assertThat(html(result)).contains(DEFAULT_OUTPUT);
        // Tomcat, ISO-8859-1 dışı karakter içeren header'ı yanıta hiç yazmıyor.
        assertThat(result.getCustomXsltError())
                .contains("Harici DTD engellendi", "own.dtd")
                .doesNotContain(SECRET)
                .matches("[\\x20-\\xFF]+");
        assertThatThrownBy(() -> transform(StylesheetPath.DEFAULT, xslt, invoice("", "")))
                .isInstanceOf(TransformException.class);
    }

    @Test
    @DisplayName("Reddedilen DTD'nin hata mesajında önceki bir isteğin hatası görünmez")
    void rejectionDoesNotExposeEarlierErrors() throws Exception {
        var transformer = transformerWithDefault(ECHO_NOTE);
        transformer.transform(request(stylesheet("", "<baska-istek>"), invoice("", "")));

        var stylesheetError = transformer.transform(request(
                stylesheet("<!DOCTYPE xsl:stylesheet SYSTEM \"own.dtd\">", "<p>A</p>"), invoice("", "")));

        assertThat(stylesheetError.getCustomXsltError()).contains("own.dtd").doesNotContain("baska-istek");
        assertThatThrownBy(() -> transformer.transform(request(null,
                invoice("<!DOCTYPE Invoice SYSTEM \"own.dtd\">", "A&nbsp;B"))))
                .isInstanceOf(TransformException.class)
                .hasMessageContaining("nbsp")
                .hasMessageNotContaining("baska-istek");
    }

    @Test
    @DisplayName("Göreli DTD adı hata mesajında çalışma dizinini açığa çıkarmaz")
    void relativeDtdNameDoesNotExposeWorkingDirectory() throws Exception {
        var result = transform(StylesheetPath.CUSTOM,
                stylesheet("<!DOCTYPE xsl:stylesheet SYSTEM \"own.dtd\">", "<p>A</p>"), invoice("", ""));

        assertThat(result.getCustomXsltError())
                .contains("own.dtd")
                .doesNotContain(Path.of("").toAbsolutePath().toString());
    }

    @Test
    @DisplayName("Girdi XML'inde bilinmeyen DTD'ye bağlı entity sessizce düşmez, hata verir")
    void undeclaredEntityInDocumentIsAnError() {
        String document = invoice("<!DOCTYPE Invoice SYSTEM \"own.dtd\">", "A&nbsp;B");

        assertThatThrownBy(() -> transform(StylesheetPath.DEFAULT, ECHO_NOTE, document))
                .isInstanceOf(TransformException.class)
                .hasMessageContaining("nbsp");
    }

    @Test
    @DisplayName("Hiçbir DTD için ağa bağlanılmaz")
    void dtdsNeverReachTheNetwork() throws Exception {
        try (var listener = new ConnectionCounter()) {
            String known = "<!DOCTYPE %s PUBLIC \"-//W3C//DTD XHTML 1.0 Transitional//EN\" \"" + listener.uri() + "\">";
            String unknown = "<!DOCTYPE %s SYSTEM \"" + listener.uri() + "\">";
            for (String doctype : new String[] {known, unknown}) {
                transform(StylesheetPath.CUSTOM, stylesheet(doctype.formatted("xsl:stylesheet"), "<p>A</p>"),
                        invoice("", ""));
                transform(StylesheetPath.CUSTOM, ECHO_NOTE, invoice(doctype.formatted("Invoice"), "A"));
                transform(StylesheetPath.CUSTOM, stylesheet("", """
                        <xsl:variable name="xml"><![CDATA[%s<p>A</p>]]></xsl:variable>
                        <p><xsl:value-of select="parse-xml(string($xml))"/></p>""".formatted(doctype.formatted("p"))),
                        invoice("", ""));
            }

            listener.assertNoConnection();
        }
    }

    // ── Paketteki DTD'nin kötüye kullanılması ──────────────────────

    static Stream<Arguments> bundledDtdAttacks() {
        return Stream.of(
                Arguments.of("DTD'nin çağırdığı entity'yi dosyaya yönlendirme",
                        "<!ENTITY % HTMLlat1 SYSTEM \"{URI}\">"),
                Arguments.of("dosya içeriğini hata mesajına taşıma", """
                        <!ENTITY % file SYSTEM "{URI}">
                        <!ENTITY % HTMLlat1 '<!ENTITY &#x25; eval "<!ENTITY &#x26;#x25; leak SYSTEM &#x27;file:///yok/&#x25;file;&#x27;>">&#x25;eval;&#x25;leak;'>"""),
                Arguments.of("dosya içeriğini entity değerine alma", """
                        <!ENTITY % file SYSTEM "{URI}">
                        <!ENTITY % HTMLlat1 '<!ENTITY nbsp "&#x25;file;">'>"""));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("bundledDtdAttacks")
    @DisplayName("Paketteki DTD iç alt kümeyle değiştirilerek dosya okunamaz ve ağa çıkılamaz")
    void bundledDtdCannotBeUsedToReadFiles(String name, String subset) throws Exception {
        String file = Files.writeString(tempDir.resolve("secret.txt"), SECRET).toUri().toString();
        try (var listener = new ConnectionCounter()) {
            for (String uri : new String[] {file, listener.uri()}) {
                String doctype = XHTML_TRANSITIONAL + " [" + subset.replace("{URI}", uri) + "]>";
                String parseXml = stylesheet("", """
                        <xsl:variable name="xml"><![CDATA[<!DOCTYPE p %s<p>[&nbsp;]</p>]]></xsl:variable>
                        <p><xsl:value-of select="parse-xml(string($xml))"/></p>""".formatted(doctype));

                assertNothingLeaks(stylesheet("<!DOCTYPE xsl:stylesheet " + doctype, "<p>[&nbsp;]</p>"), invoice("", ""));
                assertNothingLeaks(ECHO_NOTE, invoice("<!DOCTYPE Invoice " + doctype, "[&nbsp;]"));
                assertNothingLeaks(parseXml, invoice("", ""));
            }

            listener.assertNoConnection();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("bundledDtdAttacks")
    @DisplayName("Kontrol: aynı saldırılar korumasız Saxon'da dosyayı ya da ağı açar")
    void bundledDtdAttacksWorkWithoutSandbox(String name, String subset) throws Exception {
        try (var listener = new ConnectionCounter()) {
            var processor = new Processor(false);
            String document = "<!DOCTYPE p " + XHTML_TRANSITIONAL + " [" + subset.replace("{URI}", listener.uri())
                    + "]><p>[&nbsp;]</p>";
            // Dinleyici yanıt vermeden kapattığı için ayrıştırma hatayla biter; önemli olan isteğin gitmesi.
            catchThrowable(() -> processor.newDocumentBuilder().build(new StreamSource(new StringReader(document))));

            assertThat(listener.awaitConnection()).isTrue();
        }
    }

    @Test
    @DisplayName("Paketteki DTD ile kurulan parametre entity bombası sınıra takılır")
    void parameterEntityBombHitsTheLimit() throws Exception {
        var subset = new StringBuilder("<!ENTITY % e0 \"AAAAAAAAAA\">");
        var nested = new StringBuilder();
        for (int i = 1; i <= 12; i++) {
            nested.append("<!ENTITY &#x25; e").append(i).append(" \"")
                    .append(("&#x25;e" + (i - 1) + ";").repeat(10)).append("\">");
        }
        subset.append("<!ENTITY % HTMLlat1 '").append(nested).append("<!ENTITY nbsp \"&#x25;e12;\">'>");
        String xslt = stylesheet("<!DOCTYPE xsl:stylesheet " + XHTML_TRANSITIONAL + " [" + subset + "]>", "<p>&nbsp;</p>");

        var result = assertTimeoutPreemptively(Duration.ofSeconds(20),
                () -> transform(StylesheetPath.CUSTOM, xslt, invoice("", "")));

        assertThat(result.isDefaultXslUsed()).isTrue();
        assertThat(result.getCustomXsltError()).contains("JAXP");
    }

    @Test
    @DisplayName("parse-xml-fragment() çalışmaya devam eder")
    void parseXmlFragmentStillWorks() throws Exception {
        var result = transform(StylesheetPath.CUSTOM, stylesheet("", """
                <p>PF=[<xsl:value-of select="string-join(parse-xml-fragment('&lt;a&gt;1&lt;/a&gt;b')//text(), '|')"/>]</p>"""),
                invoice("", ""));

        assertOwnTemplateUsed(StylesheetPath.CUSTOM, result);
        assertThat(html(result)).contains("PF=[1|b]");
    }

    // ── Yardımcılar ────────────────────────────────────────────────

    private static final String ECHO_NOTE = stylesheet("", "<p>NOTE=[<xsl:value-of select=\"/Invoice/Note\"/>]</p>");

    private static String stylesheet(String doctype, String body) {
        return doctype + """
                <xsl:stylesheet version="3.0" xmlns:xsl="http://www.w3.org/1999/XSL/Transform">
                    <xsl:template match="/">
                        <html><head></head><body>%s</body></html>
                    </xsl:template>
                </xsl:stylesheet>""".formatted(body);
    }

    private static String invoice(String doctype, String note) {
        return doctype + "<Invoice><ID>INV001</ID><Note>" + note + "</Note></Invoice>";
    }

    private static TransformResult transform(StylesheetPath path, String xslt, String document)
            throws TransformException {
        return path == StylesheetPath.DEFAULT
                ? transformerWithDefault(xslt).transform(request(null, document))
                : transformerWithDefault(stylesheet("", "<p>" + DEFAULT_OUTPUT + "</p>"))
                        .transform(request(xslt, document));
    }

    /** {@code xslt} verilmezse varsayılan şablon kullanılır. */
    private static TransformRequest request(String xslt, String document) {
        var request = new TransformRequest();
        request.setTransformType(TransformType.INVOICE);
        request.setDocument(document.getBytes(StandardCharsets.UTF_8));
        if (xslt != null) {
            request.setTransformer(xslt.getBytes(StandardCharsets.UTF_8));
        }
        return request;
    }

    private static SaxonXsltTransformer transformerWithDefault(String defaultXslt) {
        var assetManager = mock(AssetManager.class);
        when(assetManager.assetExists(anyString()))
                .thenAnswer(invocation -> TEMPLATE_PATH.equals(invocation.getArgument(0)));
        try {
            when(assetManager.getAssetStream(TEMPLATE_PATH))
                    .thenAnswer(invocation -> new ByteArrayInputStream(defaultXslt.getBytes(StandardCharsets.UTF_8)));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        var transformer = new SaxonXsltTransformer(assetManager, new WatermarkService(assetManager), new HtmlSanitizer(),
                new EmbeddedXsltExtractor(), new XsltMetrics(new SimpleMeterRegistry()));
        transformer.reload();
        return transformer;
    }

    /** Dönüşüm başarılı da olsa hata da verse gizli içerik ne çıktıda ne hata mesajında görünür. */
    private static void assertNothingLeaks(String xslt, String document) {
        try {
            var result = transform(StylesheetPath.CUSTOM, xslt, document);
            assertThat(html(result)).doesNotContain(SECRET);
            assertThat(String.valueOf(result.getCustomXsltError())).doesNotContain(SECRET);
        } catch (TransformException e) {
            assertThat(String.valueOf(e.getMessage())).doesNotContain(SECRET);
        }
    }

    private static void assertOwnTemplateUsed(StylesheetPath path, TransformResult result) {
        assertThat(result.getCustomXsltError()).isNull();
        assertThat(result.isDefaultXslUsed()).isEqualTo(path == StylesheetPath.DEFAULT);
        assertThat(html(result)).doesNotContain(DEFAULT_OUTPUT);
    }

    private static String html(TransformResult result) {
        return new String(result.getHtmlContent(), StandardCharsets.UTF_8);
    }

    /** Serileştirici aynı karakteri ham ya da karakter referansı olarak yazabilir; ikisi de aynı sayılır. */
    private static String normalized(TransformResult result) {
        return html(result)
                .replace("&nbsp;", NBSP).replace("&#160;", NBSP).replace("&#xa0;", NBSP)
                .replace("&copy;", "©").replace("&uuml;", "ü").replace("&euro;", "€");
    }
}
