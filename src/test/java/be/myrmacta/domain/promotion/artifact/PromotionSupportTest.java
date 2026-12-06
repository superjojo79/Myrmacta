package be.myrmacta.domain.promotion.artifact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.promotion.model.ArtifactType;
import be.myrmacta.domain.promotion.model.BundleEntry;
import be.myrmacta.domain.promotion.model.InvalidBundleException;
import be.myrmacta.domain.promotion.model.PlanAction;
import be.myrmacta.domain.promotion.model.PlanEntry;
import be.myrmacta.domain.promotion.model.doc.ConfigDocs.UserGroupDoc;
import be.myrmacta.domain.promotion.port.out.ArtifactCodec;
import be.myrmacta.infrastructure.promotion.JsonArtifactCodec;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/** TODO §117 — troncature, avertissements et refus partagés par les artefacts importés. */
class PromotionSupportTest {

    private static final JsonArtifactCodec CODEC = new JsonArtifactCodec();

    @Test
    void capKeepsAReasonOfTheMaximumLengthAndTruncatesTheNextCharacter() {
        assertThat(PromotionSupport.cap(null)).isEmpty();
        String exact = "a".repeat(PromotionSupport.MAX_REASON_CHARS);
        assertThat(PromotionSupport.cap(exact)).isEqualTo(exact);
        String over = "b".repeat(PromotionSupport.MAX_REASON_CHARS + 1);
        assertThat(PromotionSupport.cap(over)).isEqualTo("b".repeat(PromotionSupport.MAX_REASON_CHARS) + "…");
    }

    @Test
    void aWarningStaysInFront_andABlankWarningDoesNotChangeThePlan() {
        PlanEntry planned = new PlanEntry(ArtifactType.CONNECTOR_INSTANCE, "sirh", PlanAction.UPDATE, "configuration updated",
                List.of("password"), "SIRH");

        PlanEntry warned = PromotionSupport.warn(planned, "  an address changes  ");

        assertThat(warned.action()).isEqualTo(PlanAction.UPDATE);
        assertThat(warned.key()).isEqualTo("sirh");
        assertThat(warned.secretsRequired()).containsExactly("password");
        assertThat(warned.connectorName()).isEqualTo("SIRH");
        assertThat(warned.reason()).startsWith(PromotionSupport.WARNING + "an address changes")
                .contains(PromotionSupport.AFTER_WARNING + "configuration updated");
        assertThat(PromotionSupport.warn(planned, "  ")).isEqualTo(planned);
        assertThat(PromotionSupport.warn(planned, null)).isEqualTo(planned);
    }

    @Test
    void theReportKeepsTheWarningAndTheApplyMessage_andNothingWhenThereIsNoWarning() {
        PlanEntry plain = new PlanEntry(ArtifactType.BPMN, "wf", PlanAction.CREATE, "saved as a draft");
        PlanEntry warned = PromotionSupport.warn(plain, "unknown group COMPTA");

        assertThat(PromotionSupport.withWarningsOf(plain, "created")).isEqualTo("created");
        assertThat(PromotionSupport.withWarningsOf(plain, "")).isEmpty();
        assertThat(PromotionSupport.withWarningsOf(warned, "")).isEqualTo(PromotionSupport.warningsOf(warned.reason()));
        assertThat(PromotionSupport.withWarningsOf(warned, null)).isEqualTo(PromotionSupport.warningsOf(warned.reason()));
        assertThat(PromotionSupport.withWarningsOf(warned, "draft saved"))
                .isEqualTo(PromotionSupport.warningsOf(warned.reason()) + PromotionSupport.AFTER_WARNING + "draft saved");
        assertThat(PromotionSupport.warningsOf(warned.reason())).startsWith(PromotionSupport.WARNING).doesNotContain("saved as a draft");
    }

    @Test
    void aFileNameThatDisagreesWithItsContentIsRefused_andAnUnreadableFileSaysSo() {
        BundleEntry agreed = new BundleEntry(ArtifactType.USER_GROUP, "RH",
                CODEC.encode(new UserGroupDoc("RH", "Ressources", null)));
        PromotionSupport.requireSameKey(agreed, "RH");
        assertThat(PromotionSupport.decode(CODEC, agreed, UserGroupDoc.class).label()).isEqualTo("Ressources");

        BundleEntry forged = new BundleEntry(ArtifactType.USER_GROUP, "RH",
                CODEC.encode(new UserGroupDoc("COMPTA", "Compta", null)));
        assertThatThrownBy(() -> PromotionSupport.requireSameKey(forged, "COMPTA"))
                .isInstanceOf(InvalidBundleException.class)
                .hasMessageContaining("RH")
                .hasMessageContaining("COMPTA")
                .hasMessageContaining("agree");

        ArtifactCodec failing = new ArtifactCodec() {
            @Override
            public byte[] encode(Object doc) {
                return new byte[0];
            }

            @Override
            public <T> T decode(byte[] content, Class<T> type) {
                if (content[0] == 'I') {
                    throw new InvalidBundleException("unknown field");
                }
                throw new IllegalStateException("not json");
            }
        };
        BundleEntry invalid = new BundleEntry(ArtifactType.USER_GROUP, "RH", "I".getBytes(StandardCharsets.UTF_8));
        BundleEntry broken = new BundleEntry(ArtifactType.USER_GROUP, "RH", "R".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> PromotionSupport.decode(failing, invalid, UserGroupDoc.class))
                .isInstanceOf(InvalidBundleException.class)
                .hasMessageContaining("USER_GROUP 'RH'")
                .hasMessageContaining("unknown field")
                .cause()
                .isInstanceOf(InvalidBundleException.class);
        assertThatThrownBy(() -> PromotionSupport.decode(failing, broken, UserGroupDoc.class))
                .isInstanceOf(InvalidBundleException.class)
                .hasMessageContaining("is unreadable")
                .hasMessageContaining("not json");
    }
}
