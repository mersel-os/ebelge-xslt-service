package io.mersel.services.xslt.infrastructure;

import org.xml.sax.InputSource;
import org.xmlresolver.CatalogManager;
import org.xmlresolver.ResolverFeature;
import org.xmlresolver.XMLResolverConfiguration;

import java.net.URI;
import java.net.URL;
import java.util.List;
import java.util.Objects;

/**
 * Standart W3C DTD'lerinin (XHTML, karakter setleri vb.) uygulamayla gelen kopyaları.
 * <p>
 * Kopyalar ve onları public/system id ile eşleyen katalog, Saxon'un bağımlılığı olan
 * {@code xmlresolver} veri paketindedir. Yalnızca o paketteki dosyalar döner: istenen adresin
 * kendisi (dosya ya da ağ) hiçbir durumda açılmaz.
 */
final class BundledDtds {

    private static final String ROOT = "org/xmlresolver/";

    private static final CatalogManager CATALOG = loadCatalog();

    private BundledDtds() {
    }

    /**
     * Verilen kimliğin paketteki kopyasını, kopya yoksa {@code null} döner.
     * Dönen kaynağın system id'si istenen adrestir; DTD içindeki göreli referanslar ona göre çözülür.
     */
    static synchronized InputSource find(String publicId, String systemId) {
        URI location = CATALOG.lookupPublic(systemId, publicId);
        if (location == null) {
            return null;
        }
        // Katalogun gösterdiği URI açılmaz; paket içindeki yolu classpath'ten okunur.
        String uri = location.toString();
        int root = uri.lastIndexOf("!/" + ROOT);
        if (root < 0) {
            return null;
        }
        var content = BundledDtds.class.getClassLoader().getResourceAsStream(uri.substring(root + 2));
        if (content == null) {
            return null;
        }
        var source = new InputSource(content);
        source.setPublicId(publicId);
        source.setSystemId(systemId);
        return source;
    }

    private static CatalogManager loadCatalog() {
        URL catalog = Objects.requireNonNull(BundledDtds.class.getClassLoader().getResource(ROOT + "catalog.xml"),
                "xmlresolver DTD kataloğu classpath'te yok");
        var configuration = new XMLResolverConfiguration(List.of(), List.of(catalog.toString()));
        // Yalnızca yukarıdaki katalog kullanılır; classpath'teki ya da ortamdan verilen başka kataloglar değil.
        configuration.setFeature(ResolverFeature.CLASSPATH_CATALOGS, false);
        configuration.setFeature(ResolverFeature.CATALOG_FILES, List.of(catalog.toString()));
        configuration.setFeature(ResolverFeature.CATALOG_ADDITIONS, List.of());
        return configuration.getFeature(ResolverFeature.CATALOG_MANAGER);
    }
}
