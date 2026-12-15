package io.mersel.services.xslt.infrastructure.security;

import java.util.Locale;
import java.util.Optional;

/** Güvenlik olayının önemi, düşükten yükseğe. */
public enum SecuritySeverity {

    LOW("Düşük"),
    MEDIUM("Orta"),
    HIGH("Yüksek"),
    CRITICAL("Kritik");

    private final String label;

    SecuritySeverity(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** Ayardaki adı (büyük/küçük harf fark etmez) çözer; tanınmayan değerde boş döner. */
    public static Optional<SecuritySeverity> parse(String value) {
        if (value == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(valueOf(value.trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
