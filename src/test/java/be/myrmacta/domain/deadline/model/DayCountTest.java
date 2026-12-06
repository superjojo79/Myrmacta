package be.myrmacta.domain.deadline.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class DayCountTest {

    @Test
    void absentOuVideVautCalendaire() {
        assertThat(DayCount.tryParse(null)).contains(DayCount.CALENDAR);
        assertThat(DayCount.tryParse("")).contains(DayCount.CALENDAR);
        assertThat(DayCount.tryParse("   ")).contains(DayCount.CALENDAR);
    }

    @Test
    void booleens() {
        assertThat(DayCount.tryParse(true)).contains(DayCount.BUSINESS);
        assertThat(DayCount.tryParse(false)).contains(DayCount.CALENDAR);
    }

    @Test
    void instanceDeDayCountEstRetournee() {
        assertThat(DayCount.tryParse(DayCount.BUSINESS)).contains(DayCount.BUSINESS);
        assertThat(DayCount.tryParse(DayCount.CALENDAR)).contains(DayCount.CALENDAR);
    }

    @Test
    void textesInsensiblesALaCasseEtAuxEspaces() {
        for (String s : new String[] {"CALENDAR", "calendaire", " False ", "Calendar"}) {
            assertThat(DayCount.tryParse(s)).as(s).contains(DayCount.CALENDAR);
        }
        for (String s : new String[] {"BUSINESS", "ouvrable", " True ", "Business"}) {
            assertThat(DayCount.tryParse(s)).as(s).contains(DayCount.BUSINESS);
        }
    }

    @Test
    void valeurInconnueDonneVideEtParseLeve() {
        assertThat(DayCount.tryParse("weekly")).isEqualTo(Optional.empty());
        assertThatThrownBy(() -> DayCount.parse("weekly"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("unknown day count: weekly");
        assertThat(DayCount.parse("ouvrable")).isEqualTo(DayCount.BUSINESS);
    }
}
