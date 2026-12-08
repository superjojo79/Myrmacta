package be.myrmacta.infrastructure.expression;

import static org.assertj.core.api.Assertions.assertThat;

import be.myrmacta.domain.expression.model.ExpressionLimits;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * D-EXPR-DATE — oracle indépendant : {@code java.time} (que {@link JsonDates} n'utilise pas) rejoue, sur des tirages
 * pseudo-aléatoires reproductibles, les mêmes calculs que les fonctions de date.
 */
class JsonDatesOracleTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-09-30T10:15:30Z"), ZoneOffset.UTC);
    private final JsonataExpressionEngine engine = new JsonataExpressionEngine(ExpressionLimits.DEFAULTS, CLOCK);
    private final Random random = new Random(20261208L);

    private Object eval(String expression) {
        return engine.evaluate(expression, Map.of()).value();
    }

    private LocalDate randomDate() {
        return LocalDate.ofEpochDay(JsonDates.MIN_DAY + (long) (random.nextDouble() * (JsonDates.MAX_DAY - JsonDates.MIN_DAY)));
    }

    @Test
    void civilConversionsMatchJavaTimeOverTheWholeRange() {
        for (long day = JsonDates.MIN_DAY; day <= JsonDates.MAX_DAY; day += 1) {
            LocalDate expected = LocalDate.ofEpochDay(day);
            long[] ymd = JsonDates.civil(day);
            if (ymd[0] != expected.getYear() || ymd[1] != expected.getMonthValue() || ymd[2] != expected.getDayOfMonth()
                    || JsonDates.daysFromCivil(ymd[0], ymd[1], ymd[2]) != day) {
                throw new AssertionError("civil/daysFromCivil differ from java.time at day " + day);
            }
        }
        for (int year = 0; year <= 9999; year++) {
            assertThat(JsonDates.isLeap(year)).as("year " + year).isEqualTo(java.time.Year.isLeap(year));
        }
    }

    @Test
    void dateAddAndSubMatchJavaTimeOnDates() {
        for (int i = 0; i < 1500; i++) {
            LocalDate start = LocalDate.of(200 + random.nextInt(9500), 1 + random.nextInt(12), 1).plusDays(random.nextInt(31));
            int years = random.nextInt(30);
            int months = random.nextInt(30);
            int weeks = random.nextInt(60);
            int days = random.nextInt(400);
            String duration = "P" + years + "Y" + months + "M" + weeks + "W" + days + "D";
            LocalDate plus = start.plusMonths(years * 12L + months).plusDays(weeks * 7L + days);
            LocalDate minus = start.minusMonths(years * 12L + months).minusDays(weeks * 7L + days);
            assertThat(eval("$dateAdd(\"" + start + "\", \"" + duration + "\")")).as(start + " + " + duration)
                    .isEqualTo(format(plus));
            assertThat(eval("$dateSub(\"" + start + "\", \"" + duration + "\")")).as(start + " - " + duration)
                    .isEqualTo(format(minus));
        }
    }

    @Test
    void dateAddMatchesJavaTimeOnInstantsWithOffsets() {
        for (int i = 0; i < 1500; i++) {
            int offsetMinutes = (random.nextInt(57) - 28) * 30;
            ZoneOffset offset = ZoneOffset.ofTotalSeconds(offsetMinutes * 60);
            LocalDateTime local = LocalDateTime.of(randomDate().withDayOfMonth(1).plusDays(random.nextInt(28)).plusYears(1)
                    .minusYears(1), java.time.LocalTime.ofNanoOfDay(random.nextInt(86_400_000) * 1_000_000L));
            OffsetDateTime start = local.atOffset(offset);
            if (start.toInstant().toEpochMilli() < JsonDates.MIN_MS + 4_000_000_000_000L
                    || start.toInstant().toEpochMilli() > JsonDates.MAX_MS - 4_000_000_000_000L) {
                continue;
            }
            int months = random.nextInt(40);
            int days = random.nextInt(100);
            int hours = random.nextInt(100);
            int millis = random.nextInt(3_600_000);
            String duration = "P" + months + "M" + days + "DT" + hours + "H" + (millis / 1000) + "." + String.format("%03d", millis % 1000) + "S";
            String zone = offset.getTotalSeconds() == 0 ? "Z" : offset.getId();
            LocalDateTime expected = start.toLocalDateTime().plusMonths(months).plusDays(days).plusHours(hours)
                    .plusNanos(millis * 1_000_000L);
            assertThat(eval("$dateAdd(\"" + start + "\", \"" + duration + "\", \"" + zone + "\")"))
                    .as(start + " + " + duration + " @ " + zone)
                    .isEqualTo(formatInstant(expected.atOffset(offset).toInstant()));
            LocalDateTime back = start.toLocalDateTime().minusMonths(months).minusDays(days).minusHours(hours)
                    .minusNanos(millis * 1_000_000L);
            assertThat(eval("$dateSub(\"" + start + "\", \"" + duration + "\", \"" + zone + "\")"))
                    .isEqualTo(formatInstant(back.atOffset(offset).toInstant()));
            assertThat(eval("$dayOfWeek(\"" + start + "\", \"" + zone + "\")"))
                    .isEqualTo((long) start.getDayOfWeek().getValue());
            assertThat(eval("$date(\"" + start + "\", \"" + zone + "\")")).isEqualTo(start.toLocalDate().toString());
        }
    }

    @Test
    void dateDiffIsTheLargestWholeNumberOfUnitsThatStaysWithinTheEnd() {
        for (int i = 0; i < 1500; i++) {
            LocalDate a = randomDate();
            LocalDate b = i % 3 == 0 ? a.plusDays(random.nextInt(800) - 400) : randomDate();
            if (b.getYear() < 0 || b.getYear() > 9999) {
                continue;
            }
            assertThat(eval("$dateDiff(\"" + format(a) + "\", \"" + format(b) + "\", \"d\")"))
                    .isEqualTo(ChronoUnit.DAYS.between(a, b));
            assertThat(eval("$dateDiff(\"" + format(a) + "\", \"" + format(b) + "\", \"M\")"))
                    .as(a + " -> " + b).isEqualTo(wholeUnits(a, b, 1));
            assertThat(eval("$dateDiff(\"" + format(a) + "\", \"" + format(b) + "\", \"y\")"))
                    .as(a + " -> " + b).isEqualTo(wholeUnits(a, b, 12));
        }
    }

    /** Plus grand n (en valeur absolue, signe de b − a) tel que a + n·unité reste dans l'intervalle [a, b]. */
    private static long wholeUnits(LocalDate a, LocalDate b, int monthsPerUnit) {
        if (b.isBefore(a)) {
            return -wholeUnits(b, a, monthsPerUnit);
        }
        long n = ChronoUnit.MONTHS.between(a, b) / monthsPerUnit + 1;
        while (a.plusMonths(n * monthsPerUnit).isAfter(b)) {
            n--;
        }
        return n;
    }

    @Test
    void dateTruncMatchesJavaTime() {
        for (int i = 0; i < 800; i++) {
            LocalDate d = randomDate();
            assertThat(eval("$dateTrunc(\"" + format(d) + "\", \"M\")")).isEqualTo(format(d.withDayOfMonth(1)));
            assertThat(eval("$dateTrunc(\"" + format(d) + "\", \"y\")")).isEqualTo(format(d.withDayOfYear(1)));
            assertThat(eval("$dayOfWeek(\"" + format(d) + "\")")).isEqualTo((long) d.getDayOfWeek().getValue());
        }
    }

    private static String format(LocalDate d) {
        return String.format("%04d-%02d-%02d", d.getYear(), d.getMonthValue(), d.getDayOfMonth());
    }

    private static String formatInstant(Instant i) {
        OffsetDateTime t = i.atOffset(ZoneOffset.UTC);
        return String.format("%04d-%02d-%02dT%02d:%02d:%02d.%03dZ", t.getYear(), t.getMonthValue(), t.getDayOfMonth(),
                t.getHour(), t.getMinute(), t.getSecond(), t.getNano() / 1_000_000);
    }
}
