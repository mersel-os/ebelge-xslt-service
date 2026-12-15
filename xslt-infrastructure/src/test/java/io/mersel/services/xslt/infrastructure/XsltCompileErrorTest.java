package io.mersel.services.xslt.infrastructure;

import io.mersel.services.xslt.application.enums.TransformType;
import io.mersel.services.xslt.application.models.TransformRequest;
import io.mersel.services.xslt.infrastructure.diagnostics.XsltMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Bozuk XSLT'nin hata mesajı")
class XsltCompileErrorTest {

    private static final String TEMPLATE_PATH = "default_transformers/eInvoice_Base.xslt";
    private static final String DEFAULT_TEMPLATE = """
            <xsl:stylesheet version="3.0" xmlns:xsl="http://www.w3.org/1999/XSL/Transform">
                <xsl:template match="/"><html><head></head><body>varsayılan</body></html></xsl:template>
            </xsl:stylesheet>""";

    @Test
    @DisplayName("eşzamanlı isteklerde her istek kendi hatasını alır")
    void concurrentErrorsAreNotMixed() throws Exception {
        var assetManager = mock(AssetManager.class);
        when(assetManager.assetExists(anyString()))
                .thenAnswer(invocation -> TEMPLATE_PATH.equals(invocation.getArgument(0)));
        when(assetManager.getAssetStream(TEMPLATE_PATH))
                .thenAnswer(invocation -> new ByteArrayInputStream(DEFAULT_TEMPLATE.getBytes(StandardCharsets.UTF_8)));
        var transformer = new SaxonXsltTransformer(assetManager, new WatermarkService(assetManager), new HtmlSanitizer(),
                new EmbeddedXsltExtractor(), new XsltMetrics(new SimpleMeterRegistry()));
        transformer.reload();

        // Binden fazla hata: paylaşılan raporlayıcı o noktadan sonra her mesajı "Too many errors reported" yapıyordu.
        try (var pool = Executors.newFixedThreadPool(16)) {
            List<Callable<String>> requests = IntStream.range(0, 1500).<Callable<String>>mapToObj(i -> () -> {
                var request = new TransformRequest();
                request.setTransformType(TransformType.INVOICE);
                request.setDocument("<Invoice/>".getBytes(StandardCharsets.UTF_8));
                request.setTransformer(("<istek" + i + "></baska>").getBytes(StandardCharsets.UTF_8));
                return transformer.transform(request).getCustomXsltError();
            }).toList();

            var errors = pool.invokeAll(requests);

            for (int i = 0; i < errors.size(); i++) {
                assertThat(errors.get(i).get()).contains("\"istek" + i + "\"");
            }
        }
    }
}
