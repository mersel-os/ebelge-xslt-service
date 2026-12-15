package io.mersel.services.xslt.infrastructure.security;

/** Güvenlik olaylarının konusu; Slack ayarlarında birden çok olay türünü tek adla seçmek içindir. */
public enum SecurityTopic {

    /** XSLT ya da Schematron'un dosya, ağ, ortam veya Java'ya erişme denemesi. */
    TEMPLATE,
    /** XML'in kendisiyle yapılan denemeler: DOCTYPE, DTD ve entity. */
    XML,
    /** Üretilen HTML'den kaldırılan script ve etkin içerik. */
    HTML,
    /** Yönetici girişi, yönetici uçları ve asset dizini. */
    ADMIN,
    /** İstek yoğunluğu ve aynı adresten art arda denemeler. */
    TRAFFIC
}
