package be.myrmacta.domain.reporting.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.dossier.model.DossierStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Moyenne et médiane des durées, tri des tranches, libellés et garde-fous de {@link SlaSummaryAssembler}. */
class SlaSummaryAssemblerStatisticsTest {

    private static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-02-01T00:00:00Z");
    private static final Instant NOW = Instant.parse("2026-01-31T00:00:00Z");
    private static final Instant CREATED = Instant.parse("2026-01-01T00:00:00Z");

    private static DossierSlaRow closedAfter(String type, Duration duration) {
        return new DossierSlaRow(UUID.randomUUID(), type, CREATED, CREATED.plus(duration), CREATED, DossierStatus.CLOTURE);
    }

    private static DossierSlaRow openSince(String type, Instant created) {
        return new DossierSlaRow(UUID.randomUUID(), type, created, null, created, DossierStatus.EN_COURS);
    }

    private static SlaSummaryBucket only(SlaSummary summary) {
        assertThat(summary.buckets()).hasSize(1);
        return summary.buckets().get(0);
    }

    @Test
    void resolvesTheGroupingKey() {
        assertThat(SlaSummaryAssembler.resolveGroupBy(null)).isEqualTo("dossierTypeCode");
        assertThat(SlaSummaryAssembler.resolveGroupBy("")).isEqualTo("dossierTypeCode");
        assertThat(SlaSummaryAssembler.resolveGroupBy("  ")).isEqualTo("dossierTypeCode");
        assertThat(SlaSummaryAssembler.resolveGroupBy("dossierTypeCode")).isEqualTo("dossierTypeCode");
        assertThat(SlaSummaryAssembler.resolveGroupBy("status")).isEqualTo("status");
        assertThatThrownBy(() -> SlaSummaryAssembler.resolveGroupBy("Status"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("groupBy must be dossierTypeCode or status");
    }

    @Test
    void computesTheMeanAndTheMedianOfAnOddNumberOfDossiers() {
        List<DossierSlaRow> rows = List.of(
                closedAfter("A", Duration.ofHours(6)),
                closedAfter("A", Duration.ofHours(1)),
                closedAfter("A", Duration.ofHours(2)));
        SlaSummaryBucket bucket = only(SlaSummaryAssembler.assemble(FROM, TO, null, List.of(), rows, NOW));
        assertThat(bucket.meanDurationHours()).isEqualTo(3.0);
        assertThat(bucket.medianDurationHours()).isEqualTo(2.0);
    }

    @Test
    void computesTheMedianOfAnEvenNumberAsTheMidpointOfTheTwoMiddleValues() {
        List<DossierSlaRow> rows = List.of(
                closedAfter("A", Duration.ofHours(10)),
                closedAfter("A", Duration.ofHours(1)),
                closedAfter("A", Duration.ofHours(3)),
                closedAfter("A", Duration.ofHours(20)));
        SlaSummaryBucket bucket = only(SlaSummaryAssembler.assemble(FROM, TO, null, List.of(), rows, NOW));
        assertThat(bucket.medianDurationHours()).isEqualTo(6.5);
        assertThat(bucket.meanDurationHours()).isEqualTo(8.5);
    }

    @Test
    void roundsToOneDecimalAndUsesRealMilliseconds() {
        List<DossierSlaRow> rows = List.of(
                closedAfter("A", Duration.ofHours(1)),
                closedAfter("A", Duration.ofHours(1)),
                closedAfter("A", Duration.ofHours(2)));
        SlaSummaryBucket bucket = only(SlaSummaryAssembler.assemble(FROM, TO, null, List.of(), rows, NOW));
        assertThat(bucket.meanDurationHours()).isEqualTo(1.3);
        assertThat(bucket.medianDurationHours()).isEqualTo(1.0);

        SlaSummaryBucket minutes = only(SlaSummaryAssembler.assemble(FROM, TO, null, List.of(),
                List.of(closedAfter("A", Duration.ofMinutes(90)), closedAfter("A", Duration.ofMinutes(30))), NOW));
        assertThat(minutes.medianDurationHours()).isEqualTo(1.0);
        assertThat(minutes.meanDurationHours()).isEqualTo(1.0);

        SlaSummaryBucket rounded = only(SlaSummaryAssembler.assemble(FROM, TO, null, List.of(),
                List.of(closedAfter("A", Duration.ofMinutes(100))), NOW));
        assertThat(rounded.meanDurationHours()).isEqualTo(1.7);
        assertThat(rounded.medianDurationHours()).isEqualTo(1.7);
    }

    @Test
    void measuresAnOpenDossierUpToNow() {
        Instant created = NOW.minus(Duration.ofHours(30));
        SlaSummaryBucket bucket = only(SlaSummaryAssembler.assemble(FROM, TO, null,
                List.of(new TypeSlaMeta("A", "Type A", "wf", 24)), List.of(openSince("A", created)), NOW));
        assertThat(bucket.meanDurationHours()).isEqualTo(30.0);
        assertThat(bucket.medianDurationHours()).isEqualTo(30.0);
        assertThat(bucket.breached()).isEqualTo(1);
        assertThat(bucket.volume()).isEqualTo(1);
    }

    @Test
    void sortsBucketsByVolumeDescendingThenByKey() {
        List<DossierSlaRow> rows = List.of(
                closedAfter("B", Duration.ofHours(1)),
                closedAfter("C", Duration.ofHours(1)),
                closedAfter("A", Duration.ofHours(1)),
                closedAfter("Z", Duration.ofHours(1)),
                closedAfter("Z", Duration.ofHours(1)),
                closedAfter("Z", Duration.ofHours(1)),
                closedAfter("M", Duration.ofHours(1)),
                closedAfter("M", Duration.ofHours(1)));
        SlaSummary summary = SlaSummaryAssembler.assemble(FROM, TO, "dossierTypeCode", List.of(), rows, NOW);
        assertThat(summary.buckets()).extracting(SlaSummaryBucket::key).containsExactly("Z", "M", "A", "B", "C");
        assertThat(summary.buckets()).extracting(SlaSummaryBucket::volume).containsExactly(3L, 2L, 1L, 1L, 1L);
    }

    @Test
    void labelsATypeBucketWithTheTypeLabelOrItsCodeWhenUnknown() {
        List<DossierSlaRow> rows = List.of(closedAfter("KNOWN", Duration.ofHours(1)), closedAfter("OTHER", Duration.ofHours(1)));
        SlaSummary summary = SlaSummaryAssembler.assemble(FROM, TO, null,
                List.of(new TypeSlaMeta("KNOWN", "Libellé connu", "wf", null), new TypeSlaMeta("KNOWN", "Doublon ignoré", "wf", null)),
                rows, NOW);
        assertThat(summary.buckets()).extracting(SlaSummaryBucket::key, SlaSummaryBucket::label)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("KNOWN", "Libellé connu"),
                        org.assertj.core.groups.Tuple.tuple("OTHER", "OTHER"));
    }

    @Test
    void keepsTheStatusAsLabelWhenGroupingByStatusEvenIfATypeHasTheSameCode() {
        List<DossierSlaRow> rows = List.of(closedAfter("CLOTURE", Duration.ofHours(1)), openSince("EN_COURS", CREATED));
        SlaSummary summary = SlaSummaryAssembler.assemble(FROM, TO, "status",
                List.of(new TypeSlaMeta("CLOTURE", "Ne doit pas servir", "wf", null)), rows, NOW);
        assertThat(summary.groupBy()).isEqualTo("status");
        assertThat(summary.buckets()).extracting(SlaSummaryBucket::key, SlaSummaryBucket::label)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("CLOTURE", "CLOTURE"),
                        org.assertj.core.groups.Tuple.tuple("EN_COURS", "EN_COURS"));
    }

    @Test
    void acceptsNullListsAndKeepsThePeriod() {
        SlaSummary summary = SlaSummaryAssembler.assemble(FROM, TO, null, null, null, NOW);
        assertThat(summary.buckets()).isEmpty();
        assertThat(summary.from()).isEqualTo(FROM);
        assertThat(summary.to()).isEqualTo(TO);
        assertThat(summary.groupBy()).isEqualTo("dossierTypeCode");
    }

    @Test
    void requiresThePeriodAndTheClock() {
        assertThatThrownBy(() -> SlaSummaryAssembler.assemble(null, TO, null, List.of(), List.of(), NOW)).hasMessage("from");
        assertThatThrownBy(() -> SlaSummaryAssembler.assemble(FROM, null, null, List.of(), List.of(), NOW)).hasMessage("to");
        assertThatThrownBy(() -> SlaSummaryAssembler.assemble(FROM, TO, null, List.of(), List.of(), null)).hasMessage("now");
    }

    @Test
    void countsAnUnscoredTypeSeparatelyFromTheScoredOnes() {
        List<DossierSlaRow> rows = List.of(closedAfter("NO_SLA", Duration.ofHours(1)), closedAfter("NO_SLA", Duration.ofHours(1)));
        SlaSummaryBucket bucket = only(SlaSummaryAssembler.assemble(FROM, TO, null, List.of(new TypeSlaMeta("NO_SLA", "X", "wf", null)),
                rows, NOW));
        assertThat(bucket.unscored()).isEqualTo(2);
        assertThat(bucket.onTrack()).isZero();
        assertThat(bucket.atRisk()).isZero();
        assertThat(bucket.breached()).isZero();
    }
}
