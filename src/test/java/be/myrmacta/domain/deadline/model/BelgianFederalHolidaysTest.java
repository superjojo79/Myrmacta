package be.myrmacta.domain.deadline.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** TODO §120/§121 — les dix fériés légaux fédéraux belges, dates concrètes et libellés. */
class BelgianFederalHolidaysTest {

    @ParameterizedTest
    @CsvSource({
        "2024, 2024-03-31",
        "2025, 2025-04-20",
        "2026, 2026-04-05",
        "2027, 2027-03-28",
        "2038, 2038-04-25",
        "1999, 1999-04-04",
    })
    void computesEasterSunday(int year, LocalDate expected) {
        assertThat(BelgianFederalHolidays.easterSunday(year)).isEqualTo(expected);
    }

    @Test
    void listsTheTenHolidaysOf2026InOrder() {
        assertThat(BelgianFederalHolidays.of(2026)).containsExactly(
                LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 4, 6),
                LocalDate.of(2026, 5, 1),
                LocalDate.of(2026, 5, 14),
                LocalDate.of(2026, 5, 25),
                LocalDate.of(2026, 7, 21),
                LocalDate.of(2026, 8, 15),
                LocalDate.of(2026, 11, 1),
                LocalDate.of(2026, 11, 11),
                LocalDate.of(2026, 12, 25));
    }

    @Test
    void movesTheEasterBasedHolidaysWithTheYear() {
        List<LocalDate> y2025 = BelgianFederalHolidays.of(2025);
        assertThat(y2025.get(1)).isEqualTo(LocalDate.of(2025, 4, 21));
        assertThat(y2025.get(3)).isEqualTo(LocalDate.of(2025, 5, 29));
        assertThat(y2025.get(4)).isEqualTo(LocalDate.of(2025, 6, 9));
        List<LocalDate> y2027 = BelgianFederalHolidays.of(2027);
        assertThat(y2027.get(1)).isEqualTo(LocalDate.of(2027, 3, 29));
        assertThat(y2027.get(3)).isEqualTo(LocalDate.of(2027, 5, 6));
        assertThat(y2027.get(4)).isEqualTo(LocalDate.of(2027, 5, 17));
    }

    @Test
    void joinsTheHolidaysOfTwoYears() {
        List<LocalDate> both = BelgianFederalHolidays.of(2026, 2027);
        assertThat(both).hasSize(20);
        assertThat(both.subList(0, 10)).isEqualTo(BelgianFederalHolidays.of(2026));
        assertThat(both.subList(10, 20)).isEqualTo(BelgianFederalHolidays.of(2027));
    }

    @Test
    void turnsThemIntoLabelledClosedDays() {
        List<CalendarEntry> entries = BelgianFederalHolidays.entries(2026, 2027);
        assertThat(entries).hasSize(20);
        assertThat(entries.subList(0, 10)).extracting(CalendarEntry::label).containsExactly("Jour de l'an", "Lundi de Pâques",
                "Fête du Travail", "Ascension", "Lundi de Pentecôte", "Fête nationale", "Assomption", "Toussaint", "Armistice", "Noël");
        assertThat(entries.subList(10, 20)).extracting(CalendarEntry::label).startsWith("Jour de l'an").endsWith("Noël");
        assertThat(entries).allSatisfy(e -> assertThat(e.nature()).isEqualTo(CalendarEntry.Nature.CLOSED));
        assertThat(entries.get(1).start()).isEqualTo(LocalDate.of(2026, 4, 6));
        assertThat(entries.get(1).end()).isEqualTo(LocalDate.of(2026, 4, 6));
        assertThat(entries.get(11).start()).isEqualTo(LocalDate.of(2027, 3, 29));
    }
}
