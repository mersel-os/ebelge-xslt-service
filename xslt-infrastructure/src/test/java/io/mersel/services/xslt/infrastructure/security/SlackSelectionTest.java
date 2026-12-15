package io.mersel.services.xslt.infrastructure.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Slack'e gidecek konuların seçimi")
class SlackSelectionTest {

    @Test
    @DisplayName("ayar verilmezse bütün olaylar gider")
    void everythingByDefault() {
        assertThat(SlackSelection.of(null, null, null).types()).containsExactlyInAnyOrder(SecurityEventType.values());
        assertThat(SlackSelection.of("", "", " , ").types()).containsExactlyInAnyOrder(SecurityEventType.values());
    }

    @Test
    @DisplayName("eşiğin altı gitmez, dahil edilen konu eşiğe bakılmadan gider")
    void includeBypassesTheThreshold() {
        var types = SlackSelection.of("high", "admin, environment-read", "").types();

        assertThat(types).contains(SecurityEventType.FILE_READ, SecurityEventType.JAVA_CODE,
                SecurityEventType.ADMIN_LOGIN_FAILED, SecurityEventType.ADMIN_UNAUTHORIZED, SecurityEventType.ENVIRONMENT_READ);
        assertThat(types).doesNotContain(SecurityEventType.EXTERNAL_SCRIPT, SecurityEventType.JVM_PROPERTY_READ);
    }

    @Test
    @DisplayName("hariç tutulan, dahil edilene ve eşiğe üstün gelir")
    void excludeWins() {
        var types = SlackSelection.of("LOW", "admin", "HTML,ADMIN_UNAUTHORIZED").types();

        assertThat(types).doesNotContain(SecurityEventType.EXTERNAL_SCRIPT, SecurityEventType.SCRIPT_API,
                SecurityEventType.ACTIVE_HTML, SecurityEventType.ADMIN_UNAUTHORIZED);
        assertThat(types).contains(SecurityEventType.ADMIN_LOGIN_FAILED, SecurityEventType.RATE_LIMITED);
    }

    @Test
    @DisplayName("OFF ile yalnız dahil edilenler gider")
    void offSendsOnlyIncluded() {
        assertThat(SlackSelection.of("OFF", "JAVA_CODE", "").types()).containsExactly(SecurityEventType.JAVA_CODE);
        // YAML tırnaksız OFF değerini false okur.
        assertThat(SlackSelection.of("false", "JAVA_CODE", "").types()).containsExactly(SecurityEventType.JAVA_CODE);
    }

    @Test
    @DisplayName("tanınmayan değer bildirilir, diğerleri uygulanır")
    void unknownValuesAreReported() {
        var selection = SlackSelection.of("cok-yuksek", "yok-boyle", "html");

        assertThat(selection.problems()).hasSize(2);
        assertThat(selection.types()).contains(SecurityEventType.RATE_LIMITED)
                .doesNotContain(SecurityEventType.EXTERNAL_SCRIPT);
    }
}
