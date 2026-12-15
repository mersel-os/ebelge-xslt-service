package io.mersel.services.xslt.infrastructure.security;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Ayarlara göre Slack'e gönderilecek olay türleri.
 * <p>
 * Hariç tutulan tür hiç gönderilmez; dahil edilen tür seviyesine bakılmadan gönderilir; kalanlar için
 * en düşük seviye geçerlidir. Listelerde konu ({@link SecurityTopic}) ya da tür ({@link SecurityEventType})
 * adı kullanılır, büyük/küçük harf fark etmez.
 *
 * @param types    gönderilecek türler
 * @param problems ayarlarda anlaşılamayan değerler; bunlar yok sayılmıştır
 */
record SlackSelection(Set<SecurityEventType> types, List<String> problems) {

    /** En düşük seviye yerine verilirse yalnız dahil edilenler gönderilir. */
    private static final Set<String> OFF = Set.of("OFF", "FALSE"); // YAML, tırnaksız OFF değerini false okur

    static SlackSelection of(String minSeverity, String include, String exclude) {
        var problems = new ArrayList<String>();
        var types = EnumSet.noneOf(SecurityEventType.class);
        String threshold = minSeverity == null || minSeverity.isBlank() ? "LOW" : minSeverity.strip();
        if (!OFF.contains(threshold.toUpperCase(Locale.ROOT))) {
            var minimum = SecuritySeverity.parse(threshold).orElseGet(() -> {
                problems.add("min-severity: " + SecurityEvents.clean(threshold) + " (LOW kullanılıyor)");
                return SecuritySeverity.LOW;
            });
            Arrays.stream(SecurityEventType.values())
                    .filter(type -> type.severity().compareTo(minimum) >= 0)
                    .forEach(types::add);
        }
        types.addAll(parse("include", include, problems));
        types.removeAll(parse("exclude", exclude, problems));
        return new SlackSelection(types, List.copyOf(problems));
    }

    private static Set<SecurityEventType> parse(String setting, String names, List<String> problems) {
        var types = EnumSet.noneOf(SecurityEventType.class);
        for (String entry : names == null ? new String[0] : names.split(",")) {
            if (entry.isBlank()) {
                continue;
            }
            String name = entry.strip().toUpperCase(Locale.ROOT).replace('-', '_');
            var matching = Arrays.stream(SecurityEventType.values())
                    .filter(type -> type.name().equals(name) || type.topic().name().equals(name))
                    .toList();
            if (matching.isEmpty()) {
                problems.add(setting + ": " + SecurityEvents.clean(entry.strip()));
            }
            types.addAll(matching);
        }
        return types;
    }
}
