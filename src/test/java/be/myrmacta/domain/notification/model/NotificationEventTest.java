package be.myrmacta.domain.notification.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class NotificationEventTest {

    @Test
    void withOriginDossierCopiesEveryOtherFieldAndLeavesTheOriginalUntouched() {
        UUID webhook = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
        UUID origin = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
        EmailAttachment attachment = new EmailAttachment("refs/a", "a.pdf", "application/pdf");
        DossierFieldsSnapshot snapshot = new DossierFieldsSnapshot("COURRIER", Map.of("objet", "Facture"));
        NotificationEvent event = new NotificationEvent(
                List.of(NotificationChannel.EMAIL, NotificationChannel.BROWSER),
                "a@b.c",
                "Sujet",
                "Corps",
                "user-1",
                webhook,
                Map.of("k", "v"),
                snapshot,
                attachment,
                null,
                "<p>x</p>");

        NotificationEvent copied = event.withOriginDossier(origin);

        assertThat(copied.originDossierId()).isEqualTo(origin);
        assertThat(copied.channels()).containsExactly(NotificationChannel.EMAIL, NotificationChannel.BROWSER);
        assertThat(copied.to()).isEqualTo("a@b.c");
        assertThat(copied.subject()).isEqualTo("Sujet");
        assertThat(copied.body()).isEqualTo("Corps");
        assertThat(copied.userId()).isEqualTo("user-1");
        assertThat(copied.webhookConfigId()).isEqualTo(webhook);
        assertThat(copied.payload()).containsEntry("k", "v");
        assertThat(copied.dossierFieldsSnapshot()).isEqualTo(snapshot);
        assertThat(copied.attachment()).isEqualTo(attachment);
        assertThat(copied.htmlBody()).isEqualTo("<p>x</p>");
        assertThat(event.originDossierId()).isNull();
        assertThat(event.withOriginDossier(null).originDossierId()).isNull();
    }
}
