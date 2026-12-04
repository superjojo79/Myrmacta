package be.myrmacta.domain.reporting.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.dossier.model.DossierStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Chiffres exacts du rapport SLA : conformité, retards, moyennes en jours, parts, charges, tendances. */
class SlaReportAssemblerDetailsTest {

    private static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-02-01T00:00:00Z");
    private static final Instant NOW = Instant.parse("2026-02-01T00:00:00Z");
    private static final Instant T0 = Instant.parse("2026-01-10T00:00:00Z");

    private static final TypeSlaMeta A = new TypeSlaMeta("A", "Type A", "wfA", 24);
    private static final TypeSlaMeta B = new TypeSlaMeta("B", "Type B", "wfB", null);

    private static DossierSlaRow closed(String type, Duration took) {
        return new DossierSlaRow(UUID.randomUUID(), type, T0, T0.plus(took), T0, DossierStatus.CLOTURE);
    }

    private static DossierSlaRow open(String type, Duration age) {
        return new DossierSlaRow(UUID.randomUUID(), type, NOW.minus(age), null, NOW.minus(age), DossierStatus.EN_COURS);
    }

    private static SlaReport assemble(List<TypeSlaMeta> types, List<DossierSlaRow> current, List<DossierSlaRow> previous,
            Map<String, Long> produced, List<ActiveTaskRow> tasks, List<HistoricStepRow> steps) {
        return SlaReportAssembler.assemble(FROM, TO, 90, types, current, previous, produced, tasks, steps, NOW);
    }

    @Test
    void computesComplianceOverdueAndDurationsInDays() {
        List<DossierSlaRow> current = List.of(
                closed("A", Duration.ofHours(12)),
                closed("A", Duration.ofHours(24)),
                closed("A", Duration.ofHours(48)),
                closed("B", Duration.ofDays(10)));
        SlaReport report = assemble(List.of(A, B), current, List.of(), null, null, null);
        assertThat(report.from()).isEqualTo(FROM);
        assertThat(report.to()).isEqualTo(TO);
        assertThat(report.complianceTargetPercent()).isEqualTo(90);
        // trois dossiers notés, deux dans les délais (24 h pile ne dépasse pas)
        assertThat(report.compliancePercent()).isEqualTo(66.7);
        assertThat(report.overdueCount()).isEqualTo(1);
        // (0,5 + 1 + 2 + 10) / 4 = 3,375 jours
        assertThat(report.meanProcessingDays()).isEqualTo(3.4);
        // médiane de 0,5 ; 1 ; 2 ; 10 : (1 + 2) / 2
        assertThat(report.medianProcessingDays()).isEqualTo(1.5);
        assertThat(report.meanDeltaVsPreviousDays()).isNull();
    }

    @Test
    void anUnknownTypeIsNeverScoredNorOverdue() {
        SlaReport report = assemble(List.of(), List.of(closed("Z", Duration.ofDays(100))), List.of(), null, null, null);
        assertThat(report.compliancePercent()).isNull();
        assertThat(report.overdueCount()).isZero();
        assertThat(report.meanProcessingDays()).isEqualTo(100.0);
    }

    @Test
    void measuresTheDeltaAgainstThePreviousPeriod() {
        SlaReport report = assemble(List.of(A), List.of(closed("A", Duration.ofDays(3))), List.of(closed("A", Duration.ofDays(1))),
                null, null, null);
        assertThat(report.meanDeltaVsPreviousDays()).isEqualTo(2.0);
        SlaReport faster = assemble(List.of(A), List.of(closed("A", Duration.ofDays(1))), List.of(closed("A", Duration.ofDays(3))),
                null, null, null);
        assertThat(faster.meanDeltaVsPreviousDays()).isEqualTo(-2.0);
        SlaReport noPrevious = assemble(List.of(A), List.of(closed("A", Duration.ofDays(1))), List.of(), null, null, null);
        assertThat(noPrevious.meanDeltaVsPreviousDays()).isNull();
        SlaReport noCurrent = assemble(List.of(A), List.of(), List.of(closed("A", Duration.ofDays(1))), null, null, null);
        assertThat(noCurrent.meanDeltaVsPreviousDays()).isNull();
        assertThat(noCurrent.meanProcessingDays()).isNull();
        assertThat(noCurrent.medianProcessingDays()).isNull();
    }

    @Test
    void sharesAreOrderedByVolumeAndTheLastOneAbsorbsRounding() {
        List<DossierSlaRow> current = List.of(
                closed("B", Duration.ofHours(1)), closed("A", Duration.ofHours(1)), closed("A", Duration.ofHours(1)),
                closed("C", Duration.ofHours(1)));
        SlaReport report = assemble(List.of(A, B), current, List.of(), null, null, null);
        assertThat(report.typeShares()).extracting(SlaReport.TypeShare::code).containsExactly("A", "B", "C");
        assertThat(report.typeShares()).extracting(SlaReport.TypeShare::volume).containsExactly(2L, 1L, 1L);
        assertThat(report.typeShares()).extracting(SlaReport.TypeShare::percent).containsExactly(50.0, 25.0, 25.0);
        assertThat(report.typeShares()).extracting(SlaReport.TypeShare::label).containsExactly("Type A", "Type B", "C");

        List<DossierSlaRow> thirds = List.of(closed("X", Duration.ofHours(1)), closed("Y", Duration.ofHours(1)), closed("Z", Duration.ofHours(1)));
        assertThat(assemble(List.of(), thirds, List.of(), null, null, null).typeShares())
                .extracting(SlaReport.TypeShare::percent).containsExactly(33.3, 33.3, 33.4);
        assertThat(assemble(List.of(), List.of(), List.of(), null, null, null).typeShares()).isEmpty();
    }

    @Test
    void averagesStepDurationsByNameAndSortsThemLongestFirst() {
        List<HistoricStepRow> steps = List.of(
                new HistoricStepRow("rapide", 1_800_000), new HistoricStepRow("lent", 7_200_000),
                new HistoricStepRow("rapide", 5_400_000), new HistoricStepRow("moyen", 5_400_000));
        SlaReport report = assemble(List.of(), List.of(), List.of(), null, null, steps);
        assertThat(report.stepDurationsHours()).extracting(SlaReport.StepDuration::name).containsExactly("lent", "moyen", "rapide");
        assertThat(report.stepDurationsHours()).extracting(SlaReport.StepDuration::meanHours).containsExactly(2.0, 1.5, 1.0);
    }

    @Test
    void buildsTheManagerLoadsWithOverdueSlaAndUnassigned() {
        UUID dossier = UUID.randomUUID();
        DossierSlaRow late = open("A", Duration.ofHours(48));
        DossierSlaRow onTime = open("A", Duration.ofHours(1));
        List<ActiveTaskRow> tasks = List.of(
                new ActiveTaskRow(dossier, "bob", "A", late), new ActiveTaskRow(dossier, "bob", "A", onTime),
                new ActiveTaskRow(dossier, "bob", "A", null), new ActiveTaskRow(dossier, "alice", "A", onTime),
                new ActiveTaskRow(dossier, null, "A", late), new ActiveTaskRow(dossier, " ", "A", onTime),
                new ActiveTaskRow(dossier, "carl", "B", late));
        SlaReport report = assemble(List.of(A, B), List.of(), List.of(), null, tasks, null);
        List<SlaReport.ManagerLoad> loads = report.managerLoads();
        assertThat(loads).hasSize(4);
        assertThat(loads.get(0)).isEqualTo(new SlaReport.ManagerLoad("bob", "bob", 3, 1, 66.7));
        assertThat(loads.get(1)).isEqualTo(new SlaReport.ManagerLoad("alice", "alice", 1, 0, 100.0));
        assertThat(loads.get(2)).isEqualTo(new SlaReport.ManagerLoad("carl", "carl", 1, 0, 100.0));
        // les non assignés (identifiant nul ou blanc) viennent en dernier, sans pourcentage
        assertThat(loads.get(3)).isEqualTo(new SlaReport.ManagerLoad(null, "Non assignés", 2, 1, null));
    }

    @Test
    void breaksDownEachTypeWithTrendAndProducedDocuments() {
        List<DossierSlaRow> current = List.of(
                closed("A", Duration.ofHours(12)), closed("A", Duration.ofHours(48)), closed("A", Duration.ofDays(1)),
                closed("B", Duration.ofDays(2)), closed("C", Duration.ofDays(1)));
        List<DossierSlaRow> previous = List.of(closed("A", Duration.ofDays(1)), closed("A", Duration.ofDays(1)), closed("B", Duration.ofDays(1)),
                closed("B", Duration.ofDays(1)));
        SlaReport report = assemble(List.of(A, B), current, previous, Map.of("A", 7L), null, null);
        List<SlaReport.TypeBreakdown> types = report.types();
        assertThat(types).extracting(SlaReport.TypeBreakdown::typeCode).containsExactly("A", "B", "C");
        SlaReport.TypeBreakdown a = types.get(0);
        assertThat(a.typeLabel()).isEqualTo("Type A");
        assertThat(a.workflowKey()).isEqualTo("wfA");
        assertThat(a.volume()).isEqualTo(3);
        assertThat(a.meanDays()).isEqualTo(1.2);
        assertThat(a.slaPercent()).isEqualTo(66.7);
        assertThat(a.producedDocCount()).isEqualTo(7);
        assertThat(a.volumeTrendPercent()).isEqualTo(50.0);
        SlaReport.TypeBreakdown b = types.get(1);
        assertThat(b.slaPercent()).isNull();
        assertThat(b.producedDocCount()).isZero();
        assertThat(b.volumeTrendPercent()).isEqualTo(-50.0);
        SlaReport.TypeBreakdown c = types.get(2);
        assertThat(c.typeLabel()).isEqualTo("C");
        assertThat(c.workflowKey()).isEmpty();
        assertThat(c.volumeTrendPercent()).isEqualTo(100.0);
    }

    @Test
    void trendIsZeroOnNoChangeAndOnTinyChanges() {
        assertThat(SlaReportAssembler.trendPercent(0, 0)).isEqualTo(0.0);
        assertThat(SlaReportAssembler.trendPercent(5, 0)).isEqualTo(100.0);
        assertThat(SlaReportAssembler.trendPercent(10, 10)).isEqualTo(0.0);
        assertThat(SlaReportAssembler.trendPercent(1001, 1000)).isEqualTo(0.0);
        assertThat(SlaReportAssembler.trendPercent(999, 1000)).isEqualTo(0.0);
        assertThat(SlaReportAssembler.trendPercent(1006, 1000)).isEqualTo(0.6);
        assertThat(SlaReportAssembler.trendPercent(994, 1000)).isEqualTo(-0.6);
        assertThat(SlaReportAssembler.trendPercent(3, 4)).isEqualTo(-25.0);
        assertThat(SlaReportAssembler.trendPercent(0, 4)).isEqualTo(-100.0);
    }

    @Test
    void remainingHoursUsesTheElapsedTimeOfTheRow() {
        DossierSlaRow row = open("A", Duration.ofHours(10));
        assertThat(SlaReportAssembler.remainingHoursFor(row, 24, NOW)).isEqualTo(14.0);
        assertThat(SlaReportAssembler.remainingHoursFor(row, null, NOW)).isNull();
        assertThat(SlaReportAssembler.remainingHoursFor(closed("A", Duration.ofHours(30)), 24, NOW)).isEqualTo(-6.0);
    }

    @Test
    void requiresThePeriodAndTheClock() {
        assertThatThrownBy(() -> SlaReportAssembler.assemble(null, TO, 90, null, null, null, null, null, null, NOW)).hasMessage("from");
        assertThatThrownBy(() -> SlaReportAssembler.assemble(FROM, null, 90, null, null, null, null, null, null, NOW)).hasMessage("to");
        assertThatThrownBy(() -> SlaReportAssembler.assemble(FROM, TO, 90, null, null, null, null, null, null, null)).hasMessage("now");
        SlaReport empty = SlaReportAssembler.assemble(FROM, TO, 90, null, null, null, null, null, null, NOW);
        assertThat(empty.typeShares()).isEmpty();
        assertThat(empty.managerLoads()).isEmpty();
        assertThat(empty.types()).isEmpty();
        assertThat(empty.stepDurationsHours()).isEmpty();
    }
}
