# MERSEL.Services.XsltService

Saxon HE motoru ile XML Schema/Schematron doğrulama ve XSLT dönüşüm mikro servisi.

[🏠 Ana Sayfa](README.md) | [📜 Değişim Günlüğü](CHANGELOG.md) | [📸 Ekran Görüntüleri](SCREENSHOTS.md)

## Genel Bakış

E-Fatura, E-İrsaliye, E-Arşiv ve diğer e-dönüşüm belgeleri için XML doğrulama ve HTML dönüşüm servisi sunar. Java 21 + Spring Boot 3.4 üzerine inşa edilmiştir.

### Temel Özellikler

- **XML Schema (XSD) Doğrulama** — 7 şema tipi; UBL belgeleri, e-Arşiv raporu ve e-Defter dahil
- **Schematron Doğrulama** — 8 tip: UBL-TR Main, e-Arşiv, e-Defter ve Envanter
- **XSLT Dönüşüm** — 11 belge tipi; e-Döviz Alım/Satım, e-Adisyon, e-Dekont ve e-Gider Pusulası dahil
- **Otomatik Belge Tipi Tespiti** — XML root element'inden SAX parser ile otomatik algılama
- **Gömülü XSLT Desteği** — Belge içindeki `EmbeddedDocumentBinaryObject` XSLT'yi otomatik çıkar ve kullan
- **Runtime Schematron Derleme** — GİB UBL-TR ve e-Defter kaynak dosyalarından ISO 3-adım pipeline ile otomatik derleme
- **Özel Schematron Kuralları** — Admin panelinden özel iş kuralları tanımlama (global + profil bazlı), otomatik derleme
- **Schematron Parametreleri** — Doğrulama sırasında dinamik değişken geçirme (`$sessionVkn` vb.), otomatik parametre tanıma
- **Mesaj Placeholder'ları** — Hata mesajlarında `{{xpath}}` ile XML değerlerini gösterme (`<sch:value-of>`)
- **Doğrulama Profilleri** — İmzasız belge doğrulama, kural bastırma, XSD override (YAML yapılandırmalı)
- **Özel Belge Türleri** — Servisin tanımadığı kök elementler için kod değiştirmeden XSD + opsiyonel Schematron tanımı (`custom-document-types.yml`)
- **Hot-Reload** — Dosya değişikliğinde veya API ile yeniden yükleme, restart gerekmez
- **External Asset Override** — XSD, XSLT, Schematron dosyalarını Docker volume mount ile dışarıdan besle
- **GİB Paket Otomatik Sync** — GİB resmi paketlerini API ile indir ve güncelle
- **Web Arayüzü** — React + TailwindCSS + shadcn/ui ile doğrulama, dönüşüm ve yönetim arayüzü
- **XSD Hata İnsanlaştırma** — JAXP teknik hata mesajlarını Türkçe okunabilir açıklamalara dönüştürme
- **API Rate Limiting** — IP bazlı dakika penceresi rate limiting
- **Monitoring** — Prometheus metrikleri + Grafana dashboard (30+ panel)
- **Kimlik Doğrulama** — Token tabanlı admin auth, env'den yapılandırılabilir
- **Güvenlik Başlıkları** — CSP, X-Frame-Options, X-Content-Type-Options, Referrer-Policy, Permissions-Policy
- **Güvenlik Olayları** — Engellenen her davranış log'a ve metriğe yazılır, istenirse Slack'e bildirilir ([ayrıntılar](#güvenlik-olayları-ve-slack-bildirimi))
- **Filigran** — Dönüştürülmüş HTML'e her basılan sayfada görünen filigran; görünüm `watermark.css` ile özelleştirilebilir ([kılavuz](docs/filigran.md))

### Teknoloji

| Bileşen | Teknoloji |
|---------|-----------|
| Runtime | Java 21 (LTS) |
| Framework | Spring Boot 3.4 |
| XSLT Motor | Saxon HE 12.x (XSLT 3.0 / XPath 3.1) |
| XSD Doğrulama | JAXP (`javax.xml.validation`) |
| API Dokümantasyonu | SpringDoc OpenAPI + Scalar UI |
| Metrikler | Micrometer + Prometheus |
| Build | Gradle 8.12 (Kotlin DSL, multi-module) |
| Test | JUnit 5 + AssertJ + Mockito + MockMvc + JaCoCo |
| Container | Docker (multi-stage, JRE Alpine) |
| CI/CD | GitHub Actions |

## Mimari

```mermaid
graph LR
    Web["Web Layer\nREST API"] --> App["Application Layer\nArayüzler & Modeller"]
    App --> Infra["Infrastructure Layer\nSaxon HE, JAXP, Dosya I/O"]
    Infra --> Assets["Asset Kaynakları\nExternal / Bundled"]
```

## Hızlı Başlangıç

### Gereksinimler

- **Java 21** (JDK)
- **Docker** (opsiyonel, container çalıştırmak için)

### Yerel Geliştirme

```bash
git clone https://github.com/mersel-os/ebelge-xslt-service.git
cd ebelge-xslt-service

# Derle ve test et
./gradlew build

# Çalıştır — Schematron otomatik derlenir, hazır!
./gradlew :xslt-web-api:bootRun
```

Servis adresleri:
- **API:** http://localhost:8080
- **Scalar UI:** http://localhost:8080/scalar.html
- **Health:** http://localhost:8080/actuator/health
- **Prometheus Metrikleri:** http://localhost:8080/actuator/prometheus

### Docker ile Çalıştırma

Compose için `XSLT_ADMIN_PASSWORD` zorunludur. Parolayı gizli değer yöneticisinden ortam değişkeni olarak aktarın. Boş veya eksik değerde Compose başlamaz. Yerel kullanımda Compose dosyasının yanındaki `.env` dosyasını yalnızca sahibinin okuyabileceği şekilde koruyun. Çözümlenmiş Compose çıktısını loglara yazmayın.

Eski varsayılanı kullanan kurulumlarda yeni, benzersiz bir parola tanımlayın ve tüm servis örneklerini yeniden oluşturun. Yeniden başlatma bellekteki yönetim oturumlarını sonlandırır.

```bash
# Build ve çalıştır
docker compose up --build

# Veya sadece image oluştur
docker build -t mersel-xslt-service .
docker run -p 8080:8080 mersel-xslt-service
```

### Docker + External Asset ile Çalıştırma

```bash
docker run -p 8080:8080 \
  -v $(pwd)/custom-assets:/opt/xslt-assets:ro \
  -e XSLT_ASSETS_EXTERNAL_PATH=/opt/xslt-assets \
  -e XSLT_ASSETS_WATCH_ENABLED=true \
  mersel-xslt-service
```

## API Kullanımı

### XML Doğrulama

Belge türü (XSD + Schematron tipi) XML root element'inden **otomatik tespit** edilir. Tek zorunlu parametre `source`'dir.

```bash
# Temel doğrulama (belge türü otomatik tespit edilir)
curl -X POST http://localhost:8080/v1/validate \
  -F "source=@fatura.xml"

# Schematron parametreleri ile (örn: fatura profili + oturum VKN)
curl -X POST http://localhost:8080/v1/validate \
  -F "source=@fatura.xml" \
  -F 'parameters=[{"key":"type","value":"efatura"},{"key":"sessionSupplierIdentification","value":"1234567890"}]'
```

**Parametreler:**

| Parametre | Zorunlu | Açıklama |
|-----------|---------|----------|
| `source` | Evet | Doğrulanacak XML belgesi |
| `parameters` | Hayır | Schematron XSLT parametreleri (JSON array, maks 50 adet). Örn: `[{"key":"type","value":"efatura"}]` |
| `profile` | Hayır | Doğrulama profili (örn: `unsigned`) |
| `suppressions` | Hayır | Ad-hoc bastırma kuralları (virgülle ayrılmış) |

> **Not**: `type` parametresi yalnızca `UBL_TR_MAIN` Schematron tipi için geçerlidir. GİB'in UBL-TR Main Schematron'u bu değer üzerinden fatura profillerini kontrol eder. Kabul edilen değerler: `efatura` (e-Fatura) ve `earchive` (e-Arşiv). Gönderilmezse varsayılan `efatura` kullanılır.

**Yanıt:**
```json
{
  "result": {
    "detectedDocumentType": "INVOICE",
    "appliedXsd": "UBL-Invoice-2.1.xsd",
    "appliedSchematron": "UBLTR_MAIN",
    "validSchema": true,
    "validSchematron": false,
    "schemaValidationErrors": [],
    "schematronValidationErrors": [
      {
        "ruleId": "XadesSignatureCheck",
        "test": "ds:KeyInfo",
        "message": "ds:KeyInfo elemani zorunlu bir elemandir."
      }
    ]
  }
}
```

#### Profil ile Doğrulama (İmzasız Belge)

```bash
# "unsigned" profili — imza kontrollerini bastırır
curl -X POST http://localhost:8080/v1/validate \
  -F "source=@fatura.xml" \
  -F "profile=unsigned"

# Profil + ad-hoc bastırma kuralları ile
curl -X POST http://localhost:8080/v1/validate \
  -F "source=@fatura.xml" \
  -F "profile=unsigned" \
  -F "suppressions=InvoiceIDCheck,text:.*organizationDescription.*"
```

**Yanıt (bastırma bilgisi dahil):**
```json
{
  "result": {
    "validSchema": true,
    "validSchematron": false,
    "schemaValidationErrors": [],
    "schematronValidationErrors": [
      {
        "ruleId": "UBLVersionIDCheck",
        "test": "cbc:UBLVersionID = '2.1'",
        "message": "Gecersiz cbc:UBLVersionID elemani degeri..."
      }
    ],
    "suppressionInfo": {
      "profile": "unsigned",
      "totalRawErrors": 4,
      "suppressedCount": 3,
      "suppressedErrors": [
        {
          "ruleId": "XadesSignatureCheck",
          "test": "ds:KeyInfo",
          "message": "ds:KeyInfo elemani zorunlu bir elemandir."
        }
      ]
    }
  }
}
```

### XSLT Dönüşüm

Başarılı dönüşümde **ham HTML** döner (`text/html`). Metadata, response header'larından okunur.

**XSLT Seçim Önceliği:**
1. `transformer` dosyası yüklendiyse → onu kullan
2. `useEmbeddedXslt=true` ve belgede gömülü XSLT varsa → belgeden çıkar ve kullan
3. Hiçbiri yoksa → varsayılan XSLT şablonu

> **DOCTYPE sınırı:** Gömülü XSLT içinde tanımlanan dahili entity subset'leri desteklenir. Gömülü XSLT'de harici DTD kullanılamaz; böyle bir şablon kullanılmaz ve varsayılan XSLT'ye dönülür. İstekle yüklenen XSLT'de ve varsayılan şablonlarda standart W3C DTD'leri (XHTML 1.0/1.1 ve karakter setleri) çalışır: uygulamayla gelen kopyadan okunur, ağa çıkılmaz. Diğer harici DTD'ler reddedilir; gereken entity'leri iç alt kümede tanımlayın (`<!DOCTYPE xsl:stylesheet [<!ENTITY nbsp "&#160;">]>`).

**Tarayıcıda görüntüleme.** Önizleme ve yazdırma belgeyi ayrı bir güvenlik kökeninde açar. Sayfa betikleri yönetim arayüzüne veya oturum deposuna erişemez. QR kod betiklerinin çalışması için ters vekil sunucu `Content-Security-Policy` yanıt başlığını korumalıdır. Başlık eksikse arayüz yalnızca statik içeriği gösterir. İndirilen HTML dosyası özgün dönüşüm çıktısıdır. Dosyayı ayrıca açarsanız tarayıcıdaki önizleme yalıtımı geçerli olmaz.

> **XSLT sandbox:** Yüklenen XSLT, gömülü XSLT ve varsayılan şablonlar aynı kısıtlı Saxon yapılandırmasıyla çalışır. `environment-variable()` her zaman boş döner, `system-property()` JVM özelliklerini döndürmez. `doc()`/`document()`, `unparsed-text*()`, `json-doc()`, `collection()`, `uri-collection()` ve `xsl:include`/`xsl:import` hiçbir protokolle dosyaya ya da ağa erişemez. `href` içeren `xsl:result-document` derlenmez; `transform()`, `load-xquery-module()` ve `saxon:doc()` kullanılamaz. Girdi XML'i ve XSLT dosya sistemine ve ağa çıkmadan okunur (bkz. DOCTYPE sınırı). Özel veya gömülü XSLT bu kısıtlara takılırsa varsayılan XSLT'ye dönülür ve neden `X-Xslt-Custom-Error` header'ında bildirilir; varsayılan şablon takılırsa `422` döner. Varsayılan şablonların okuyabileceği dizinler yapılandırmayla açılabilir; bkz. [Okunabilir Dizinler](#okunabilir-dizinler-xslt-sandbox).

```bash
# Varsayılan XSLT ile
curl -v -X POST http://localhost:8080/v1/transform \
  -F "document=@fatura.xml" \
  -F "transformType=INVOICE"

# Belgenin kendi gömülü XSLT'si ile
curl -v -X POST http://localhost:8080/v1/transform \
  -F "document=@fatura.xml" \
  -F "transformType=INVOICE" \
  -F "useEmbeddedXslt=true"

# Özel XSLT + filigran ile
curl -v -X POST http://localhost:8080/v1/transform \
  -F "document=@fatura.xml" \
  -F "transformType=INVOICE" \
  -F "transformer=@ozel-sablon.xslt" \
  -F "watermarkText=TASLAK"
```

Filigranın görünümü ve ayarları için [Filigran](#filigran) bölümüne bakın.

**Response Header'ları:**

| Header | Tip | Açıklama |
|--------|-----|----------|
| `X-Xslt-Default-Used` | boolean | Varsayılan XSLT şablonu kullanıldı mı |
| `X-Xslt-Embedded-Used` | boolean | Belgeden çıkarılan gömülü XSLT kullanıldı mı |
| `X-Xslt-Custom-Error` | string | Özel/gömülü XSLT hata mesajı (sadece fallback durumunda). En fazla 500 karakter, ISO-8859-1: ü/ç/ö korunur; ı, ş, ğ, İ `i`, `s`, `g`, `I`; uzun tire `-` olur, karşılığı olmayan karakter `?` olur |
| `X-Xslt-Duration-Ms` | integer | İşlem süresi (milisaniye) |
| `X-Xslt-Watermark-Applied` | boolean | Filigran uygulandı mı |
| `X-Xslt-Output-Size` | integer | Çıktı boyutu (byte) |
| `X-Xslt-Scripts-Removed` | integer | Güvenlik nedeniyle kaldırılan script sayısı |
| `X-Xslt-Security-Violations` | string | Tespit edilen güvenlik ihlalleri (virgülle ayrılmış). Header yoksa ihlal yok. En fazla 1000 karakter, `X-Xslt-Custom-Error` ile aynı ISO-8859-1 kuralları geçerli |

**Hata Yanıtı (422 — RFC 7807):**
```json
{
  "type": "https://mersel.io/xslt/errors/transform-failed",
  "title": "Dönüşüm Başarısız",
  "status": 422,
  "detail": "XML belgesi dönüştürülemedi: malformed content"
}
```

### Asset Yeniden Yükleme

```bash
curl -X POST http://localhost:8080/v1/admin/assets/reload
```

**Yanıt:**
```json
{
  "reloadedAt": "2026-02-08T21:00:00Z",
  "durationMs": 1280,
  "components": [
    { "name": "Schematron Rules", "status": "OK", "count": 8, "durationMs": 890 },
    { "name": "XSD Schemas", "status": "OK", "count": 6, "durationMs": 210 },
    { "name": "XSLT Templates", "status": "OK", "count": 5, "durationMs": 150 },
    { "name": "Validation Profiles", "status": "OK", "count": 2, "durationMs": 30 }
  ]
}
```

### GİB Paket Sync

GİB resmi web sitesinden e-Fatura, UBL-TR XSD, e-Arşiv, e-Döviz, e-Dekont, e-Gider Pusulası ve e-Defter paketlerini indirir; ZIP/RAR arşivlerini asset dizinine yerleştirir.

```bash
# Tüm paketleri sync et
curl -X POST http://localhost:8080/v1/admin/packages/sync

# Belirli bir paketi sync et
curl -X POST http://localhost:8080/v1/admin/packages/sync?package=efatura

# Paket listesini gör
curl http://localhost:8080/v1/admin/packages
```

**Desteklenen Paketler:**

| Paket | Hedef Dizin |
|-------|-------------|
| UBL-TR Şematron | `validator/ubl-tr-package/schematron/` |
| UBL-TR XSD | `validator/ubl-tr-package/schema/` |
| e-Arşiv | `validator/earchive/` |
| e-Döviz ve Kıymetli Maden | `default_transformers/`, `validator/earchive-edoviz/` |
| e-Dekont | `default_transformers/`, `validator/earchive-edekont/` |
| e-Gider Pusulası | `default_transformers/`, `validator/earchive-egider-pusulasi/` |
| e-Defter | `validator/eledger/` |

## Desteklenen Doğrulama Tipleri

### Schema (XSD)

| Tip | Açıklama |
|-----|----------|
| `INVOICE` | UBL 2.1 Fatura |
| `DESPATCH_ADVICE` | UBL 2.1 İrsaliye |
| `RECEIPT_ADVICE` | UBL 2.1 İrsaliye Yanıt |
| `CREDIT_NOTE` | UBL 2.1 CreditNote (e-Döviz, e-Dekont ve e-Gider Pusulası dahil) |
| `APPLICATION_RESPONSE` | UBL 2.1 Uygulama Yanıtı |
| `EARCHIVE_REPORT` | Genel e-Arşiv Raporu (fatura, mustahsil/serbest meslek makbuzu, adisyon, mRapor, ymRapor) |
| `EARCHIVE_REPORT_EDOVIZ` | e-Döviz ve Kıymetli Maden Raporu (`belge`) |
| `EARCHIVE_REPORT_EDEKONT` | e-Dekont Raporu (`bankReceipt`) |
| `EARCHIVE_REPORT_EGIDER_PUSULASI` | e-Gider Pusulası Raporu (`eGiderPusulasi`) |
| `EARCHIVE_DATA` | e-Arşiv Veri (`eArsivVeri` kökü, serbest meslek makbuzu verisi; genel e-Arşiv paketindeki `eArsivVeri.xsd`, Schematron yok) |
| `EDEFTER` | e-Defter |

> **Doğrulama kapsamı:** e-Döviz, e-Dekont ve e-Gider Pusulası **belgeleri** UBL
> `CreditNote` kökünü kullanır; belge türü root element'ten belirlendiği için bu
> belgeler ek bir yapılandırma gerekmeden `UBL-CreditNote-2.1.xsd` ve `UBLTR_MAIN`
> ile doğrulanır.
>
### e-Arşiv raporlarında paket seçimi

İncelenen GİB paketlerinde aynı `eArsivRaporu` kökü ve `http://earsiv.efatura.gov.tr`
namespace'i ile **4 farklı XSD, 9 rapor grubu** bulunur (iptal/itirazlar ayrı grup sayılmaz).
Kök ve namespace tek başına yeterli değildir; servis `baslik` dışındaki ilk kayıt
adından rapor ailesini seçer. Tanınmayan kayıtlar genel e-Arşiv doğrulamasına gider.

| Rapor grubu | Kayıtlar (`baslik` dışında) | XSD kaynağı | Uygulanan Schematron |
|---|---|---|---|
| e-Arşiv fatura | `fatura`, `faturaIptal`, `faturaItiraz` | Genel e-Arşiv 1.1.8 | Genel paket |
| e-Müstahsil Makbuzu | `mustahsilMakbuz`, `mustahsilMakbuzIptal` | Genel e-Arşiv 1.1.8 | Genel paket |
| e-Serbest Meslek Makbuzu | `serbestMeslekMakbuz`, `serbestMeslekMakbuzIptal`, `serbestMeslekMakbuzItiraz` | Genel e-Arşiv 1.1.8 | Genel paket |
| Eski nesil ÖKC mali raporu | `mRapor` | Genel e-Arşiv 1.1.8 | Genel paket |
| Yeni nesil ÖKC mali raporu | `ymRapor` | Genel e-Arşiv 1.1.8 | Genel paket |
| e-Adisyon | `adisyon`, `adisyonIptal` | Genel e-Arşiv 1.1.8 | **Atlanır:** genel Schematron uyumsuz; ayrı rapor Schematron'u yok |
| e-Dekont | `bankReceipt`, `bankReceiptIptal` | e-Dekont paketi | **Atlanır:** özel pakette yok, genel Schematron uyumsuz |
| e-Döviz / Kıymetli Maden Alım–Satım | `belge`, `belgeIptal` | e-Döviz paketi v1.2 | Kendi paketi |
| e-Gider Pusulası | `eGiderPusulasi`, `eGiderPusulasiIptal` | e-Gider Pusulası paketi | **Atlanır:** özel pakette yok, genel Schematron uyumsuz |

- Genel Schematron'un zorunlu kayıt kuralı yalnızca tablonun ilk beş grubunu kabul eder;
  diğer grupları tek başına içeren raporlarda hatalı ret üretir. e-Döviz paketindeki
  `earsiv_schematron.xsl`, genel paketle aynı adlı olsa da farklı kurallar içerir.
- Genel XSD'deki `bankReceipt` ile e-Dekont paketindeki tanım uyumlu değildir
  (ör. `ReceiptProfileID` / `ProfileID`, `dekontNo` / `DekontNo`, alan sırası ve kod listeleri).
  **e-Dekont için yalnızca kendi paketindeki XSD kullanılır.** Aynı namespace'teki
  farklı şemalar birleştirilmez; ürün paketleri ayrı dizinlerde tutulur.
- Ürün XSD'lerinin içe aktardığı `XAdES.xsd`, `XAdESv141.xsd` ve
  `xmldsig-core-schema.xsd` ortak bağımlılıkları genel e-Arşiv paketinden çözülür.
  Örnek XML'e gömülü veya paketteki görüntüleme XSLT'si, rapor Schematron'u değildir.
- **e-Adisyon, e-Dekont ve e-Gider Pusulası raporlarında yalnızca XSD doğrulanır; genel
  Schematron'a geri dönüş yapılmaz.** e-Adisyon, `EARCHIVE_REPORT_EADISYON` olarak
  tespit edilir ve `EARCHIVE_REPORT` XSD'sini kullanır. Atlanan adım için API'de
  `appliedSchematron` / `appliedSchematronPath` boş, hata listesi boş ve
  `validSchematron=true` döner; bu değer Schematron çalıştırıldığı anlamına gelmez.
  XSD hataları sonucu geçersiz kılmaya devam eder. Bu politika raporlara aittir;
  UBL `CreditNote` belgelerinin doğrulamasını değiştirmez.

Kaynak paketler: [e-Arşiv 1.1.8](https://ebelge.gib.gov.tr/dosyalar/kilavuzlar/earsiv_paket_v1.1_8.zip),
[e-Döviz v1.2](https://ebelge.gib.gov.tr/dosyalar/e-doviz_ve_kiymetlimaden_alim-satim_paketi_v1.2.rar),
[e-Dekont](https://ebelge.gib.gov.tr/dosyalar/eDekont_Paketi.rar),
[e-Gider Pusulası](https://ebelge.gib.gov.tr/dosyalar/kilavuzlar/e-Gider_Pusulasi_Paketi.rar).
Paket inceleme tarihi: 05.09.2026.

Genel e-Arşiv paketi aynı namespace'te ayrı bir kök için `eArsivVeri.xsd` de içerir
(`eArsivVeri`: `baslik` + `serbestMeslekMakbuz`). Bu kök rapor ailesi değildir;
`EARCHIVE_DATA` olarak tespit edilip bu şemayla doğrulanır. Paketteki `earsiv_schematron.xsl`
yalnız `eArsivRaporu` için kural içerdiğinden Schematron adımı atlanır.

### Schematron

| Tip | Kaynak | Açıklama |
|-----|--------|----------|
| `UBLTR_MAIN` | Runtime derleme (XML) | UBL-TR Ana Schematron |
| `EARCHIVE_REPORT` | Pre-compiled XSL | E-Arşiv Rapor Schematron |
| `EARCHIVE_REPORT_EDOVIZ` | Pre-compiled XSL | e-Döviz Rapor Schematron |
| `EDEFTER_YEVMIYE` | Runtime derleme (SCH) | E-Defter Yevmiye |
| `EDEFTER_KEBIR` | Runtime derleme (SCH) | E-Defter Kebir |
| `EDEFTER_BERAT` | Runtime derleme (SCH) | E-Defter Berat |
| `EDEFTER_RAPOR` | Runtime derleme (SCH) | E-Defter Rapor |
| `ENVANTER_BERAT` | Runtime derleme (SCH) | Envanter Berat |
| `ENVANTER_DEFTER` | Runtime derleme (SCH) | Envanter Defter |

### Dönüşüm

| Tip | Açıklama |
|-----|----------|
| `INVOICE` | E-Fatura |
| `ARCHIVE_INVOICE` | E-Arşiv Fatura |
| `DESPATCH_ADVICE` | E-İrsaliye |
| `RECEIPT_ADVICE` | E-İrsaliye Yanıt |
| `EMM` | E-Müstahsil Makbuzu |
| `ESMM` | E-Serbest Meslek Makbuzu |
| `ECHECK` | E-Adisyon |
| `EDOVIZ_ALIM` | e-Döviz/Kıymetli Maden Alım Belgesi |
| `EDOVIZ_SATIM` | e-Döviz/Kıymetli Maden Satım Belgesi |
| `EDEKONT` | e-Dekont |
| `EGIDER_PUSULASI` | e-Gider Pusulası |

> **Şablon notu:** GİB e-Döviz ve e-Gider Pusulası paketlerindeki XSLT'ler paket sync ile yüklenir. e-Dekont paketinde XSLT ayrı bir dosya olarak bulunmadığından sync sırasında resmi örnek XML'in içinden çıkarılıp `eDekont_Base.xslt` adıyla kaydedilir. e-Adisyon için indirilebilir paket yayımlanmadığından `eAdisyon_Base.xslt` admin XSLT yönetiminden veya external asset dizininden sağlanmalıdır.

## Doğrulama Profilleri

Doğrulama profilleri, belirli Schematron/XSD hatalarının bastırılmasını (suppression) sağlar. Yaygın kullanım: imzasız belgelerin doğrulanması.

### Profil Türleri

| Profil | Açıklama |
|--------|----------|
| `signed` | Tam doğrulama — tüm kontroller aktif, bastırma yok |
| `unsigned` | İmzasız belge — imza kontrolleri bastırılıyor |
| *(özel)* | Kendi profiliniz — `extends` ile mevcut profillerden miras alabilir |

### Bastırma Modları

| Mod | Hedef | Kararlılık | Kullanım |
|-----|-------|------------|----------|
| `ruleId` | Soyut kural kimliği (örn: `InvoiceIDCheck`) | En yüksek | Runtime derlenen Schematron'lar |
| `test` | XPath test ifadesi (örn: `matches(cbc:ID,...)`) | Yüksek | Runtime derlenen Schematron'lar |
| `text` | Hata mesajı metni (örn: `.*[Ii]mza.*`) | Orta | Pre-compiled XSL'ler (fallback) |

### Profil YAML Yapısı

```yaml
profiles:
  unsigned:
    description: "Imzasiz belge dogrulama"
    suppressions:
      - match: ruleId
        pattern: "XadesSignatureCheck"
        description: "XAdES imza kontrolu"
      - match: ruleId
        pattern: "SignatureCheck"
      - match: text
        pattern: ".*[Ii]mza.*"
        description: "Text fallback"

  my-company:
    extends: unsigned          # unsigned'ın tüm kurallarını miras al
    description: "Firma ozel profili"
    suppressions:
      - match: ruleId
        pattern: "InvoiceIDCheck"
```

### Özel Profil Ekleme

1. `custom-assets/validation-profiles.yml` dosyasını oluşturun (bkz: `custom-assets.example/`)
2. Profil tanımlayın — `extends` ile mevcut profillerden miras alabilirsiniz
3. Servis yeniden yüklendiğinde otomatik algılanır (hot-reload)
4. `POST /v1/validate` isteğinde `profile=my-company` parametresi ile kullanın

## Özel Schematron Kuralları ve Parametreler

Kod değişikliği yapmadan, admin panelinden veya API ile özel Schematron kuralları tanımlayabilir ve runtime parametreleri ile beslemeniz yeterlidir.

### Kural Tanımlama

Admin panelinden (`Kurallar` tab'ı) veya `PUT /v1/admin/schematron-rules` API'si ile global kurallar eklenebilir. Her kural şu alanları içerir:

| Alan | Açıklama |
|------|----------|
| **Schematron Tipi** | Kuralın uygulanacağı Schematron (örn: `UBL_TR_MAIN`) |
| **Context** | XPath context ifadesi (örn: `inv:Invoice`) |
| **Test** | XPath assert koşulu (örn: `cbc:ID != ''`) |
| **Mesaj** | Hata mesajı — `{{xpath}}` placeholder'ları desteklenir |
| **Flag** | Hata seviyesi (`error`, `warning`, `info`) |

> **Sandbox:** Özel kurallar, derlenen Schematron'un geri kalanıyla birlikte [XSLT dönüşümündeki](#xslt-dönüşüm) kısıtlı Saxon yapılandırmasında çalışır: `environment-variable()` boş döner, `system-property()` JVM özelliklerini döndürmez, `doc()`/`document()`, `saxon:doc()`, `unparsed-text*()`, `json-doc()`, `collection()` ve `uri-collection()` dosyaya ya da ağa erişemez. Kural bu yüzden reddedilmeden kaydedilir; erişim doğrulama sırasında engellenir ve yanıtta `Schematron doğrulama hatası: ...` mesajlı tek bir hata döner. `saxon:doc()` sandbox'ta hiç bulunmadığından onu doğrudan çağıran kural derlenmez (derleme hatası olarak raporlanır). Kurallar doğrulanan belgeyi, `parameters` ile geçirilen değerleri ve [Okunabilir Dizinler](#okunabilir-dizinler-xslt-sandbox) ile açılan dizinlerdeki dosyaları (ör. kod listeleri) kullanabilir.

### Dinamik Parametreler

Kural test ifadelerinde `$parametre_adi` şeklinde değişkenler kullanılabilir. Bu değişkenler otomatik tanınır ve doğrulama isteğinde `parameters` alanı ile değerleri geçirilir.

```bash
curl -X POST http://localhost:8080/v1/validate \
  -F "source=@fatura.xml" \
  -F 'parameters=[{"key":"sessionSupplierIdentification","value":"1234567890"}]'
```

### Mesajlarda `{{xpath}}` Placeholder Desteği

Hata mesajlarında `{{xpath_ifadesi}}` syntax'i ile XML'deki değerleri doğrudan hata çıktısına yerleştirebilirsiniz:

```
Satıcı VKN ({{cac:AccountingSupplierParty/cac:Party/cac:PartyIdentification/cbc:ID}}) oturumdaki firma ({{$sessionSupplierIdentification}}) ile eşleşmiyor.
```

Runtime'da `{{...}}` bloklarının yerine XML'den okunan gerçek değerler yerleştirilir:

> Satıcı VKN (**9876543210**) oturumdaki firma (**1234567890**) ile eşleşmiyor.

### Örnek: Oturum Bazlı Fatura Sahipliği Kontrolü

| Alan | Değer |
|------|-------|
| **Schematron Tipi** | `UBL_TR_MAIN` |
| **Context** | `inv:Invoice` |
| **Test** | `cac:AccountingSupplierParty/cac:Party/cac:PartyIdentification/cbc:ID[@schemeID='VKN' or @schemeID='TCKN'] = $sessionSupplierIdentification` |
| **Mesaj** | `Satıcı VKN ({{cac:AccountingSupplierParty/cac:Party/cac:PartyIdentification/cbc:ID[@schemeID='VKN' or @schemeID='TCKN']}}) oturumdaki firma ({{$sessionSupplierIdentification}}) ile eşleşmiyor.` |

Bu kural ile yanlış firmaya ait faturalar doğrulama aşamasında reddedilerek iş katmanına hiç ulaşmaz.

## External Asset Yapılandırması

Servisin kullandığı XSD, XSLT ve Schematron dosyaları dışarıdan beslenebilir. External dizinde bulunan dosyalar önceliklidir; bulunmayanlar için dahili (bundled) versiyonlar kullanılır.

### Yapılandırma

| Parametre | Env Variable | Varsayılan | Açıklama |
|-----------|-------------|------------|----------|
| `xslt.assets.external-path` | `XSLT_ASSETS_EXTERNAL_PATH` | (boş) | External asset dizini |
| `xslt.assets.watch-enabled` | `XSLT_ASSETS_WATCH_ENABLED` | `true` | Dosya değişikliği izleme |
| `xslt.assets.watch-debounce-ms` | `XSLT_ASSETS_WATCH_DEBOUNCE_MS` | `500` | Debounce süresi (ms) |
| `xslt.assets.seed-path` | `XSLT_ASSETS_SEED_PATH` | (boş) | Açılışta içeriği asset dizinine kopyalanan (üzerine yazılan) dizin; seed'deki dosyalara admin API/UI ile yapılan düzenlemeler sonraki açılışta geri alınır |

### Override Edilebilir Dosya Yapısı

```
custom-assets/
├── default_transformers/              # Varsayılan HTML dönüşüm XSLT'leri
│   ├── eInvoice_Base.xslt
│   ├── eArchive_Base.xslt
│   ├── eDespatch_Base.xslt
│   ├── eDespatch_Answer_Base.xslt
│   ├── eMM_Base.xslt
│   ├── eSMM_Base.xslt
│   ├── eAdisyon_Base.xslt
│   ├── eDovizAlim_Base.xslt
│   ├── eDovizSatim_Base.xslt
│   ├── eDekont_Base.xslt
│   └── eGiderPusulasi_Base.xslt
├── validator/
│   ├── ubl-tr-package/                # UBL-TR paket dosyaları
│   │   ├── schematron/                # GİB kaynak Schematron XML'leri
│   │   └── schema/                    # UBL-TR XSD dosyaları
│   ├── earchive/                      # e-Arşiv dosyaları
│   └── eledger/                       # e-Defter dosyaları
├── custom/                            # Özel belge türlerinin XSD'leri (GİB sync dokunmaz)
├── custom-document-types.yml          # Özel belge türü tanımları
├── validation-profiles.yml            # Özel doğrulama profilleri
└── watermark.css                      # Filigran görünümü (opsiyonel, bkz. Filigran)
```

Örnek yapı için `custom-assets.example/` dizinine bakın.

### Özel Belge Türleri

Servisin yerleşik olarak tanımadığı bir kök elementi doğrulatmak için kod değişikliği gerekmez.
XSD setini asset dizininde `custom/` altına koyup `custom-document-types.yml` içinde tanımlayın:

```yaml
document-types:
  - id: SAMPLE_VOUCHER                         # ^[A-Z][A-Z0-9_]{0,63}$, yerleşik adlarla çakışamaz
    description: "Örnek belge"                # opsiyonel
    root-namespace: "urn:example:sample:voucher-1"
    root-element: Voucher                      # önek (prefix) olmadan
    xsd: custom/sample/maindoc/Sample-Voucher-1.0.xsd
    schematron: UBLTR_MAIN                     # opsiyonel, yerleşik Schematron tipi
```

- Kök elementi yerleşik kurallarla tanınmayan belge, namespace + yerel adı bir tanımla eşleşirse
  o tanımla doğrulanır; yerleşik türler her zaman önceliklidir. Eşleşme yoksa yanıt yine `400`'dür.
  Kökü yerleşik tespitin zaten tanıdığı tanımlar (ör. UBL-TR namespace'inde `Invoice`, ya da
  `http://earsiv.efatura.gov.tr` namespace'indeki herhangi bir kök) hiç uygulanmayacağı için reddedilir.
- Yanıtta `detectedDocumentType` tanımın `id` değeridir. Aynı değer profillerdeki `scope` ve
  `xsd-overrides` anahtarlarında kullanılabilir. Yönetim arayüzünün profil düzenleyicisi yüklü
  türleri `GET /v1/admin/custom-document-types` ile alır; bastırma kuralı **Kapsam** listesinde
  ve XSD override **Schema Tipi** seçicisinde "Özel belge türleri" grubu altında gösterir.
  Profil kaydedilince özel türlerin XSD override'ları da yerleşik türlerinki gibi hemen derlenir.
- Ana XSD'nin göreceli `xs:import` / `xs:include` referansları kendi konumuna göre çözülür; kendi
  ortak XSD'lerini getiren setler GİB'in ortak XSD'leriyle karışmaz.
- `schematron` verilmezse Schematron adımı atlanır ve `validSchematron=true` döner.
- Tanımlar ve XSD'ler hot-reload ile yüklenir. Hatalı tanımlar reload sonucunda
  (`Custom Document Types` bileşeni) raporlanır ve atlanır. Dosya okunamazsa ya da yapısı hatalıysa
  (kök eşleme değil, `document-types` liste değil) reload `FAILED` döner ve önceki tanımlar korunur.
  Yeni eklenen ya da XSD yolu değişen bir tanım, XSD reload'u tamamlanmadan gelen ilk istekte
  derlenir; doğrulama hiçbir zaman eski şemayla yapılmaz.

**Çalışan örnek:** `custom-assets.example/` içinde `SAMPLE_VOUCHER` tanımı, ortak tiplerini göreli
yolla import eden küçük bir XSD seti (`custom/sample/`) ve uydurma verili bir örnek belge bulunur.
Bunlar mekanizmayı göstermek için yazılmıştır, herhangi bir resmi standarda karşılık gelmez.
Dizin asset dizini olarak verildiğinde örnek belge doğrudan doğrulanır; tanımdaki `UBLTR_MAIN`
Schematron adımı için UBL-TR paketi (GİB sync) yüklü olmalıdır.

### Özel Asset'leri Dağıtma

Özel belge türleri, kendi varsayılan XSLT şablonlarınız (`default_transformers/`), profiller ve
filigran stili (`watermark.css`) servis imajının parçası değildir; servisi çalıştıran taraf sağlar.
Bu dosyalar asset dizinine şu yollarla gelebilir:

| Ne zaman | Yöntem | Not |
|---|---|---|
| Açılışta | Volume / bind mount (asset dizininin kendisi) | En basit yol; dizin GİB sync için yazılabilir olmalı |
| Açılışta | `XSLT_ASSETS_SEED_PATH` + salt-okunur kaynak (Kubernetes ConfigMap/Secret, read-only volume) | Seed içeriği her açılışta asset dizinine kopyalanır (üzerine yazar); seed'de olmayan dosyalara dokunulmaz. ConfigMap'in `..data` bağlantıları desteklenir |
| Açılışta | Kendi imajınız: `FROM` bu imaj + `COPY ozel-assetler /opt/xslt-seed` + `ENV XSLT_ASSETS_SEED_PATH=/opt/xslt-seed` | Özel dosyalar kendi (özel) registry'nizde kalır; asset volume'u kalıcı olsa da imaj güncellemesi dosyaları yeniler |
| Açılışta | Init container / sidecar (özel depodan çekip asset dizinine yazar) | Orkestratöre bağlı; seed yoluyla da birleştirilebilir |
| Sonradan | Dosyayı asset dizinine bırakmak | Dosya izleyici değişikliği algılar ve yeniden yükler (`xslt.assets.watch-enabled`) |
| Sonradan | `POST /v1/admin/assets/reload` | İzleyici kapalıysa veya dosyalar başka yoldan güncellendiyse |
| Sonradan | `PUT /v1/admin/default-xslt/{transformType}` | Yalnız varsayılan XSLT şablonları için |

Seed ile gelen dosyalar seed kaynağında değiştirilmelidir. Bu dosyalara (ör. `validation-profiles.yml`
ya da bir varsayılan şablon) admin API veya yönetim arayüzüyle yapılan düzenlemeler kaydedilir ama
sonraki açılışta seed'deki sürümle değiştirilir; servis bunu değişen her dosya için bir uyarı loguyla bildirir.

GİB otomatik ilk sync'i yalnızca GİB paketlerinin yazıldığı `validator/` dizini boşken çalışır; açılışta
konan özel dosyalar ilk sync'i engellemez. Özel XSD'leri `validator/` altına koymayın: hem ilk sync
kararını etkiler hem de ilgili paketin sync'i o dizini silip yeniden yazar.

Bazı paketler `default_transformers/` altına sabit adla şablon yazar (`eDovizAlim_Base.xslt`,
`eDovizSatim_Base.xslt`, `eDekont_Base.xslt`, `eGiderPusulasi_Base.xslt`). Otomatik ilk sync bu
dosyalar zaten varsa (kendi koyduğunuz ya da seed ile gelen) üzerine yazmaz; elle tetiklenen sync
(`POST /v1/admin/packages/sync`) GİB'in kopyasını yazar. Ağ erişimi olmayan ve `validator/` dizini boş
kurulumlarda (örn. yalnız dönüşüm için kullanılanlar) her açılıştaki sync denemesini kapatmak için
`VALIDATION_ASSETS_GIB_AUTO_SYNC=false` verin. `validator/` dizini boş, asset dizini salt-okunur ve ağ
erişimi olan kurulumlarda ise paketler her açılışta indirilir, yazma başarısız olur; çözüm aynıdır.

## Filigran

`watermarkText` verilen dönüşümlerde HTML'e belgenin tamamını kaplayan bir filigran katmanı eklenir. Katman ekranda belgeyle birlikte kayar; yazdırmada ve Chromium tabanlı PDF motorlarında her sayfaya basılır.

| Parametre | Env Variable | Varsayılan | Açıklama |
|-----------|-------------|------------|----------|
| `xslt.watermark.count` | `XSLT_WATERMARK_COUNT` | `3` | Satır başına filigran metni |
| `xslt.watermark.rows` | `XSLT_WATERMARK_ROWS` | `200` | Satır sayısı (1–1000, 300 px arayla) |

**Görünümü özelleştirme:** asset dizininin köküne `watermark.css` koyun. Dosya dahili stilden sonra eklenir; aynı seçicileri `!important` ile yazarak renk, boyut, açı ve aralığı değiştirirsiniz. Dosya açılışta okunur. Servis çalışırken eklenen ya da değiştirilen dosya; dosya izleyiciyle, yönetim panelindeki *Asset Reload* kartıyla veya `POST /v1/admin/assets/reload` ile uygulanır.

```css
/* custom-assets/watermark.css */
#xslt-watermark > div > div {
    color: rgba(0, 0, 160, 0.25) !important;
    font-size: 40px !important;
}
```

Seçiciler, tarifler, kurallar ve sorun giderme için: **[Filigran Kullanım Kılavuzu](docs/filigran.md)**. Yorumlu örnek dosya: [`custom-assets.example/watermark.css.example`](custom-assets.example/watermark.css.example).

## Konfigürasyon

### Temel Ayarlar

| Parametre | Varsayılan | Açıklama |
|-----------|-----------|----------|
| `server.port` | 8080 | HTTP port |
| `server.tomcat.connection-timeout` | 120s | Bağlantı zaman aşımı |
| `spring.servlet.multipart.max-file-size` | 110MB | Maksimum dosya boyutu |
| `spring.servlet.multipart.max-request-size` | 130MB | Maksimum istek boyutu |

### Boyut Limitleri

| Parametre | Env Variable | Varsayılan | Açıklama |
|-----------|-------------|------------|----------|
| `xslt.limits.max-document-size-mb` | `XSLT_MAX_DOCUMENT_SIZE_MB` | `100` | Dönüşüm için maks belge boyutu (MB) |
| `xslt.limits.max-validation-size-mb` | `XSLT_MAX_VALIDATION_SIZE_MB` | `100` | Doğrulama için maks belge boyutu (MB) |

### Rate Limiting

| Parametre | Env Variable | Varsayılan | Açıklama |
|-----------|-------------|------------|----------|
| `xslt.rate-limit.enabled` | `XSLT_RATE_LIMIT_ENABLED` | `true` | Rate limiting aç/kapa |
| `xslt.rate-limit.validate` | `XSLT_RATE_LIMIT_VALIDATE` | `30` | Doğrulama — dk başına maks istek |
| `xslt.rate-limit.transform` | `XSLT_RATE_LIMIT_TRANSFORM` | `20` | Dönüşüm — dk başına maks istek |
| `xslt.rate-limit.behind-proxy` | `XSLT_RATE_LIMIT_BEHIND_PROXY` | `false` | Reverse proxy arkasında mı |

> **Güvenlik:** `behind-proxy=false` modunda `X-Forwarded-For` ve `X-Real-IP` header'ları yok sayılır. Reverse proxy arkasındaysanız `true` yapın.

### Kimlik Doğrulama

| Parametre | Env Variable | Varsayılan | Açıklama |
|-----------|-------------|------------|----------|
| `xslt.admin.username` | `XSLT_ADMIN_USERNAME` | `admin` | Admin kullanıcı adı |
| `xslt.admin.password` | `XSLT_ADMIN_PASSWORD` | `changeme` | Admin parolası (üretimde değiştirin!) |
| `xslt.admin.token-expiry-hours` | — | `24` | Token geçerlilik süresi (saat) |
| `xslt.admin.token-cache-max-size` | `XSLT_ADMIN_TOKEN_CACHE_MAX_SIZE` | `10000` | Eşzamanlı token limiti |

> **Uyarı:** Varsayılan admin parolası `changeme`'dir. Production ortamında mutlaka `XSLT_ADMIN_PASSWORD` ile değiştirin.

### Okunabilir Dizinler (XSLT Sandbox)

XSLT dönüşümleri ve Schematron doğrulaması varsayılan olarak hiçbir dosyayı, ortam değişkenini ve ağ kaynağını okuyamaz. Varsayılan şablonların ya da özel Schematron kurallarının ortak dosyalara (kod listeleri, paylaşılan XSLT modülleri, logolar) ihtiyacı varsa, bunları okunabilir bir dizine koyup dizini başlangıçta açabilirsiniz:

| Parametre | Env Variable | Varsayılan | Açıklama |
|-----------|-------------|------------|----------|
| `xslt.sandbox.resource-dirs` | `XSLT_SANDBOX_RESOURCE_DIRS` | (boş) | Okunabilir mutlak dizinler, virgülle ayrılmış |

```bash
docker run -p 8080:8080 \
  -v $(pwd)/xslt-resources:/opt/xslt-resources:ro \
  -e XSLT_SANDBOX_RESOURCE_DIRS=/opt/xslt-resources \
  mersel-xslt-service
```

```xml
<!-- Varsayılan şablonda ya da Schematron kuralında -->
<xsl:include href="file:///opt/xslt-resources/ortak-bolumler.xsl"/>
<xsl:value-of select="doc('file:///opt/xslt-resources/kodlar.xml')//kod[@id = $kod]"/>
```

- **Kapsam:** Yalnızca operatörün yönettiği içerik: varsayılan XSLT şablonları ve Schematron (yönetici API'si ya da profillerle eklenen özel kurallar dahil). `/v1/transform` ile gönderilen XSLT ve belgeye gömülü XSLT her zaman tam kısıtlı çalışır.
- **Açılan:** Dizinin altındaki var olan dosyalar mutlak `file:` URI'siyle `doc()`, `document()`, `doc-available()`, `unparsed-text*()`, `json-doc()` ve `xsl:include`/`xsl:import` ile okunabilir. Yol, `..` ve sembolik bağlar çözüldükten sonra dizinin içinde kalmalıdır; dosya bu gerçek yoldan açılır. Şablonlar ve kurallar dosya konumu olmadan derlendiği için göreli URI'ler (ör. `doc('kodlar.xml')`) çalışmaz.
- **Kapalı kalan:** Dizin dışındaki dosyalar, ağ, dizin listeleme (`collection()`, `uri-collection()`), dosya yazma (`xsl:result-document`), ortam değişkenleri ve JVM özellikleri. Okunan dosyalardaki harici DTD/entity'ler çözülmez.
- **Ne zaman uygulanır:** Ayar yalnızca başlangıçta okunur; yönetici API'si değiştiremez. Göreli yol ya da kök dizin (köke giden sembolik bağ dahil) verilirse uygulama başlamaz. Dizine sonradan eklenen dosyalar yeniden başlatmadan okunur; dizin başlangıçta yoksa oluşturulduğunda kullanılır.
- **Ortam değişkeni gerekiyorsa:** Değeri başlangıçta (ör. entrypoint betiğinde) bu dizine bir XML dosyası olarak yazın ve şablondan `doc()` ile okuyun.

> **Güvenlik:** Dizine yalnızca gizli olmayan dosyalar koyun ve salt okunur bağlayın. Dizindeki her dosya, yönetici API'siyle yüklenen şablonlar ve kurallar tarafından okunabilir.

### Güvenlik Olayları ve Slack Bildirimi

Servisin engellediği her davranış bir güvenlik olayı olarak kaydedilir. Log ve metrik her zaman açıktır; webhook adresi verilirse olaylar Slack'e de gönderilir.

```bash
docker run -p 8080:8080 \
  -e XSLT_SECURITY_SLACK_WEBHOOK_URL=https://hooks.slack.com/services/... \
  -e XSLT_SECURITY_SLACK_LABEL=prod \
  mersel-xslt-service
```

| Parametre | Env Variable | Varsayılan | Açıklama |
|-----------|-------------|------------|----------|
| `xslt.security.slack.webhook-url` | `XSLT_SECURITY_SLACK_WEBHOOK_URL` | (boş) | Slack incoming webhook adresi (`https`). Boşsa Slack kapalıdır. Gizli bilgidir: Secret olarak verin |
| `xslt.security.slack.min-severity` | `XSLT_SECURITY_SLACK_MIN_SEVERITY` | `LOW` | Gönderilecek en düşük seviye: `LOW`, `MEDIUM`, `HIGH`, `CRITICAL`. `OFF`: yalnız `include` listesi gönderilir |
| `xslt.security.slack.include` | `XSLT_SECURITY_SLACK_INCLUDE` | (boş) | Seviyesine bakılmadan gönderilecek konu ya da olay türleri, virgülle ayrılmış |
| `xslt.security.slack.exclude` | `XSLT_SECURITY_SLACK_EXCLUDE` | (boş) | Hiç gönderilmeyecek konu ya da olay türleri; `include`'a üstün gelir |
| `xslt.security.slack.label` | `XSLT_SECURITY_SLACK_LABEL` | (boş) | Mesajda görünen ortam adı |
| `xslt.security.slack.repeat-interval` | `XSLT_SECURITY_SLACK_REPEAT_INTERVAL` | `5m` | Aynı olayın tekrarları için ilk özet aralığı |

**Olay türleri**

| Seviye | Konu | Olay türü | Ne oldu |
|--------|------|-----------|---------|
| `CRITICAL` | `TEMPLATE` | `JAVA_CODE` | Şablon Java sınıfı yüklemeye ya da çağırmaya çalıştı |
| `CRITICAL` | `TRAFFIC` | `REPEATED_ATTEMPTS` | Aynı IP'den 10 dakikada 5 farklı yüksek seviye deneme geldi |
| `HIGH` | `TEMPLATE` | `FILE_READ`, `NETWORK_ACCESS`, `FILE_WRITE` | Şablon dosya okumaya, ağa çıkmaya ya da dosya yazmaya çalıştı |
| `HIGH` | `TEMPLATE` | `FORBIDDEN_FUNCTION` | `transform()`, `load-xquery-module()` ya da `saxon:doc()` çağrıldı |
| `HIGH` | `XML` | `XXE`, `ENTITY_BOMB` | XML içinden harici kaynak okuma ya da entity bombası |
| `HIGH` | `ADMIN` | `PATH_TRAVERSAL`, `ADMIN_LOGIN_LOCKED` | Asset dizini dışına çıkan yol; art arda hatalı girişle kilitlenen hesap |
| `MEDIUM` | `TEMPLATE` | `ENVIRONMENT_READ`, `JVM_PROPERTY_READ` | Şablon ortam değişkeni ya da JVM özelliği okumaya çalıştı |
| `MEDIUM` | `ADMIN` | `ADMIN_LOGIN_FAILED` | Hatalı yönetici girişi |
| `LOW` | `HTML` | `EXTERNAL_SCRIPT`, `SCRIPT_API`, `ACTIVE_HTML` | Üretilen HTML'den script, ağ çağrısı, `iframe`, `onclick` vb. çıkarıldı |
| `LOW` | `XML` | `UNKNOWN_DTD`, `DOCTYPE_REJECTED` | Tanınmayan DTD ya da DOCTYPE içeren belge |
| `LOW` | `TEMPLATE` | `UNRESOLVED_RESOURCE` | Şablon göreli adla başka bir dosya istedi (ör. eksik `xsl:import`) |
| `LOW` | `ADMIN` | `ADMIN_UNAUTHORIZED` | Token'sız ya da süresi dolmuş token'la yönetici isteği |
| `LOW` | `TRAFFIC` | `RATE_LIMITED` | İstek sınırı aşıldı (dakikada bir kez kaydedilir) |

`include` ve `exclude` konu ya da olay türü adı alır; büyük/küçük harf fark etmez. Slack'e gidecek türler açılışta log'a yazılır, tanınmayan adlar uyarıyla atlanır. Örnekler:

```bash
# Yalnız ciddi denemeler, bir de yönetici girişiyle ilgili her şey
XSLT_SECURITY_SLACK_MIN_SEVERITY=HIGH
XSLT_SECURITY_SLACK_INCLUDE=admin

# HTML temizliği ve istek sınırı dışında her şey
XSLT_SECURITY_SLACK_EXCLUDE=html,RATE_LIMITED

# Yalnız seçilenler
XSLT_SECURITY_SLACK_MIN_SEVERITY=OFF
XSLT_SECURITY_SLACK_INCLUDE=JAVA_CODE,XXE,REPEATED_ATTEMPTS
```

- **Mesajda ne var:** Engellenen hedef, şablonun kaynağı ve SHA-256'sı, uç, istemci IP'si ve bağlantı adresi, proxy başlıkları (`X-Forwarded-For` vb.), `X-Request-Id`/`X-Correlation-Id` (yoksa üretilen numara), User-Agent, Origin/Referer, belgenin dosya adı, boyutu, SHA-256'sı, ETTN'si ve numarası, sonuç, yanıt kodu ve süre. Aynı bilgiler log'dadır.
- **Ne yok:** Parola, token, çerez, belgenin alıcı/satıcı/tutar bilgileri. Olayda geçen ağ adreslerinin sorgu değerleri ve kullanıcı bilgisi gizlenir.
- **Gerçek istemci IP'si:** Servis bir reverse proxy arkasındaysa `XSLT_RATE_LIMIT_BEHIND_PROXY=true` verin; yoksa IP olarak proxy'nin adresi görünür ve art arda deneme tespiti bütün istemcileri tek adres sayar. Proxy başlıkları her durumda ham haliyle de yazılır.
- **Tekrarlar:** Bir olay (tür + hedef) ilk görüldüğünde birkaç saniye içinde bildirilir. Sürdükçe sayılır ve özet olarak gönderilir; özet aralığı her seferinde dört katına çıkar, en çok 1 saat (`LOW` için 24 saat) olur. Log'daki kayıtlar özetlenmez.
- **Slack'e ulaşılamazsa:** İstekler etkilenmez; bildirimler bekletilip yeniden denenir. Bekleyenler bellektedir, servis kapanırken gönderilemezse yalnız log'da kalır.
- **Metrikler:** `xslt_security_events_total{type,severity}` ve `xslt_security_alerts_total{result="sent|retry|rejected"}`.
- **Kurulumu denemek için:** Yönetim arayüzünde yanlış parolayla giriş yapın; kanala `ADMIN_LOGIN_FAILED` bildirimi düşmelidir.

### GİB Paket Sync

| Parametre | Env Variable | Varsayılan | Açıklama |
|-----------|-------------|------------|----------|
| `validation-assets.gib.sync.enabled` | `VALIDATION_ASSETS_GIB_SYNC_ENABLED` | `true` | Sync özelliğini aç/kapa |
| `validation-assets.gib.sync.auto-sync-on-startup` | `VALIDATION_ASSETS_GIB_AUTO_SYNC` | `true` | İlk kurulumda (`validator/` dizini boşken) otomatik sync |
| `validation-assets.gib.sync.target-path` | `VALIDATION_ASSETS_GIB_SYNC_PATH` | (boş) | İndirilen dosyaların hedef dizini |
| `validation-assets.gib.sync.package-urls.<paket-id>` | `GIB_PACKAGE_URL_<PAKET-ID>` | (boş) | Paket bazlı kalıcı indirme URL override'ı |
| `validation-assets.gib.sync.connect-timeout-ms` | — | `10000` | HTTP bağlantı zaman aşımı (ms) |
| `validation-assets.gib.sync.read-timeout-ms` | — | `60000` | HTTP okuma zaman aşımı (ms) |

> **GİB link değişiklikleri:** GİB bazen arşiv linklerini geçici olarak değiştirir (örn:
> `e-FaturaPaketi.zip` yerine `e-FaturaPaketi%20(29).zip`). Bu durumda kod değiştirmeden:
>
> 1. **Kalıcı çözüm** — env variable ile paketin URL'sini override edin:
>    ```bash
>    -e GIB_PACKAGE_URL_EFATURA="https://ebelge.gib.gov.tr/dosyalar/kilavuzler/e-FaturaPaketi%20(29).zip"
>    ```
>    Geçerli paket ID'leri: `efatura`, `ubltr-xsd`, `earsiv`, `edoviz`, `edekont`, `egider-pusulasi`, `edefter`
> 2. **Tek seferlik çözüm** — admin API'de `url` parametresi ile istek anında yeni linki geçirin:
>    ```bash
>    curl -u admin:parola -X POST "http://localhost:8080/v1/admin/packages/sync?package=efatura&url=https://ebelge.gib.gov.tr/dosyalar/kilavuzlar/e-FaturaPaketi%20(29).zip"
>    ```
>    Aynı parametre `POST /v1/admin/packages/sync-preview` endpoint'inde de çalışır (staging'e indirip diff önizleme).
>    İstek anındaki URL, yapılandırmadaki override'a göre önceliklidir.

### Production Profili

`SPRING_PROFILES_ACTIVE=prod` ile etkinleştirilir:

| Davranış | Açıklama |
|----------|----------|
| **Admin Şifre Reddi** | Boş parola ve eski uygulama veya Compose varsayılanları kabul edilmez |
| **Springdoc Kapatma** | Swagger/Scalar UI production'da devre dışı |
| **Log Seviyesi** | Root: `WARN`, uygulama: `INFO` |
| **Log Biçimi** | Satır başına bir JSON nesnesi; hata izi `exception` alanındadır |

```bash
docker run -p 8080:8080 \
  -e SPRING_PROFILES_ACTIVE=prod \
  -e XSLT_ADMIN_PASSWORD \
  mersel-xslt-service
```

## Monitoring

`XSLT_ADMIN_PASSWORD` ve `GF_SECURITY_ADMIN_PASSWORD` için iki farklı gizli değer sağlayın. İkinci değişken yeni Grafana kurulumunun ilk yönetici parolasıdır. Mevcut Grafana veri birimini koruyun ve eski parolayı Grafana üzerinden değiştirin. Ortam değişkeni mevcut hesabın parolasını sıfırlamaz.

```bash
cd monitoring
docker compose up -d
```

| Servis | Adres |
|--------|-------|
| Prometheus | http://localhost:9090 |
| Grafana | http://localhost:3000 (kullanıcı `admin`) |

Grafana dashboard 6 bölüm içerir (30+ panel):

1. **Genel Bakış** — Servis durumu, toplam doğrulama/dönüşüm/hata, JVM heap
2. **Doğrulama Metrikleri** — İstek hızı, süre (p95), belge tipine göre dağılım, profil kullanımı
3. **Dönüşüm Metrikleri** — Tip bazlı istek hızı, süre (p95), çıktı boyutu, XSLT kaynağı dağılımı
4. **Güvenlik ve Rate Limiting** — Rate limit aşımları, giriş denemeleri
5. **Operasyon** — Asset reload, GİB paket sync, Schematron derleme
6. **JVM ve Sistem** — Heap/Non-Heap bellek, thread sayısı, GC duraklamaları

## Web Arayüzü (UI)

XSLT Service, tüm API işlemlerini grafiksel olarak sunabilen yerleşik bir web arayüzü ile gelir.

| Katman | Teknoloji |
|--------|-----------|
| Framework | React 19 + TypeScript |
| Build | Vite 6 |
| CSS | TailwindCSS 4 + shadcn/ui |
| API Client | Orval + Axios (OpenAPI codegen) |
| State | TanStack Query v5 |

### Sayfalar

| Sayfa | Açıklama |
|-------|----------|
| **Doğrulama** | XML dosyası yükle, XSD/Schematron tipi seç, profil seç, Schematron parametreleri geç, sonuçları incele |
| **Dönüşüm** | XML dosyası yükle, dönüşüm tipi seç, filigran ekle, HTML önizleme |
| **Profiller** | Doğrulama profillerini listele, bastırma kurallarını incele, özel kural ekle |
| **Yönetim** | Asset yeniden yükle, GİB paket sync, XSLT şablon yönetimi, Schematron kural yönetimi, derlenmiş dosya önizleme (Monaco Editor) |

### Geliştirme

```bash
cd xslt-web-ui
pnpm install
pnpm dev          # http://localhost:5173 — API istekleri 8080'e proxy edilir
pnpm generate-api # OpenAPI'den API client üret (API çalışırken)
```

### Production Build

```bash
# Gradle ile (UI → static/ → JAR'a gömülü)
./gradlew :xslt-web-api:bootJar

# Java build (UI atla)
./gradlew :xslt-web-api:bootJar -PskipUi

# Docker ile
docker build -t mersel-xslt-service .

# Docker (UI olmadan)
docker build --build-arg SKIP_UI=true -t mersel-xslt-service .
```

## Proje Yapısı

```
MERSEL.Services.XsltService/
├── xslt-application/              # Arayüzler, modeller, enum'lar
│   ├── interfaces/
│   │   ├── IXsltTransformer       # Dönüşüm arayüzü
│   │   ├── ISchemaValidator       # XSD doğrulama arayüzü
│   │   ├── ISchematronValidator   # Schematron doğrulama arayüzü
│   │   ├── IValidationProfileService
│   │   ├── IGibPackageSyncService
│   │   └── Reloadable             # Hot-reload arayüzü
│   └── models/
│
├── xslt-infrastructure/           # Saxon HE implementasyonları
│   ├── SaxonXsltTransformer
│   ├── JaxpSchemaValidator
│   ├── SaxonSchematronValidator
│   ├── ValidationProfileRegistry
│   ├── GibPackageSyncService
│   ├── XsdErrorHumanizer
│   ├── SchematronRuntimeCompiler
│   ├── DocumentTypeDetector
│   ├── AssetManager / AssetRegistry / AssetFileWatcher
│   └── WatermarkService
│
├── xslt-web-api/                  # Spring Boot REST API
│   ├── controllers/ (Transform, Validation, Admin, Auth)
│   ├── config/ (Auth, RateLimit, Security)
│   └── resources/assets/ (bundled XSD, XSL, Schematron)
│
├── xslt-web-ui/                   # React + TailwindCSS + shadcn/ui
├── clients/dotnet-client/         # .NET İstemci SDK (NuGet)
├── custom-assets.example/         # External override örnek yapısı
├── docs/                          # Kılavuzlar (filigran) ve ekran görüntüleri
├── monitoring/                    # Prometheus + Grafana
├── .github/workflows/             # CI/CD
├── Dockerfile
└── docker-compose.yml
```

## CI/CD

| Workflow | Tetikleyici | İşlem |
|----------|------------|-------|
| `ci.yml` | Push/PR → `main` | Build + Test + JaCoCo Coverage |
| `release.yml` | Tag push (`v*`) | Build + Test + Docker push (ghcr.io) + NuGet + GitHub Release |

## Geliştirme

```bash
# Tüm testleri çalıştır
./gradlew test

# Sadece altyapı testleri
./gradlew :xslt-infrastructure:test

# Sadece web testleri
./gradlew :xslt-web-api:test

# Boot JAR oluştur
./gradlew :xslt-web-api:bootJar

# Kod kapsama raporu (JaCoCo)
./gradlew jacocoTestReport
```

## Lisans

Bu proje [MIT Lisansı](LICENSE) ile lisanslanmıştır.

## Katkıda Bulunma

1. Bu depoyu fork edin
2. Feature branch oluşturun (`git checkout -b feature/yeni-ozellik`)
3. Değişikliklerinizi commit edin (`git commit -m 'Yeni özellik ekle'`)
4. Branch'i push edin (`git push origin feature/yeni-ozellik`)
5. Pull Request açın
