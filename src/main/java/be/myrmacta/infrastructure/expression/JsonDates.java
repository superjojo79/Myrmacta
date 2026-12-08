package be.myrmacta.infrastructure.expression;

import be.myrmacta.domain.expression.model.ExpressionEvaluationException;
import com.dashjoin.jsonata.Jsonata;
import java.util.List;

/**
 * D-EXPR-DATE — fonctions de date et de durée du JSONata borné, à sémantique <b>stricte et identique</b> à celle du
 * portage JavaScript ({@code frontend/src/expression/jsonDates.ts}) : les deux lisent la même batterie de cas
 * ({@code src/test/resources/expression/date-cases.json}).
 *
 * <p>Deux types de texte : la <em>date</em> civile {@code AAAA-MM-JJ} (sans heure ni fuseau) et l'<em>instant</em>
 * {@code AAAA-MM-JJThh:mm[:ss[.f{1,9}]](Z|±hh:mm)} (décalage obligatoire, au plus ±14:00). Années 0000 à 9999. Aucune
 * regex, aucun {@code java.time}, aucune locale : analyse à la main et arithmétique entière sur les jours depuis
 * 1970-01-01, pour que le portage JavaScript calcule la même chose. Coût linéaire en la longueur du texte (déjà borné par le moteur) : l'analyse s'arrête au premier écart.
 *
 * <p>Les messages d'erreur sont des gabarits fixes : jamais une valeur de donnée.
 */
final class JsonDates {

    static final long MIN_DAY = -719_528L; // 0000-01-01
    static final long MAX_DAY = 2_932_896L; // 9999-12-31
    static final long DAY_MS = 86_400_000L;
    static final long MIN_MS = MIN_DAY * DAY_MS;
    static final long MAX_MS = (MAX_DAY + 1) * DAY_MS - 1;

    private static final long MAX_DURATION_PART = 100_000L;
    private static final long MAX_OFFSET_MS = 14L * 3_600_000L;

    /** Noms des fonctions que le moteur lie lui-même (hors {@code $toMillis}/{@code $fromMillis}, déjà autorisées). */
    static final java.util.Set<String> NAMES = java.util.Set.of("date", "dateAdd", "dateSub", "dateDiff", "dateTrunc",
            "dayOfWeek", "durationMillis");

    private static final String CALLBACK_SIGNATURE = "<x?x?x?x?x?x?x?x?:x>";

    private JsonDates() {}

    /** Un texte reconnu : date (valeur = jour depuis l'époque) ou instant (valeur = millisecondes depuis l'époque). */
    private record Temporal(boolean date, long value) {}

    private record Duration(long years, long months, long weeks, long days, long timeMillis) {
        boolean hasTime() {
            return timeMillis != 0;
        }
    }

    static void bind(Jsonata.Frame bindings) {
        bindings.bind("toMillis", fn("toMillis", JsonDates::toMillis));
        bindings.bind("fromMillis", fn("fromMillis", JsonDates::fromMillis));
        bindings.bind("date", fn("date", JsonDates::date));
        bindings.bind("dateAdd", fn("dateAdd", args -> dateAdd("dateAdd", args, 1)));
        bindings.bind("dateSub", fn("dateSub", args -> dateAdd("dateSub", args, -1)));
        bindings.bind("dateDiff", fn("dateDiff", JsonDates::dateDiff));
        bindings.bind("dateTrunc", fn("dateTrunc", JsonDates::dateTrunc));
        bindings.bind("dayOfWeek", fn("dayOfWeek", JsonDates::dayOfWeek));
        bindings.bind("durationMillis", fn("durationMillis", JsonDates::durationMillis));
    }

    private static Jsonata.JFunction fn(String name, Jsonata.FnVarArgs<Object> body) {
        // Signature permissive : sans elle, la bibliothèque échoue (NPE) quand la fonction sert de rappel à $map, $filter…
        // Les arguments de trop et leurs types sont contrôlés par la fonction elle-même (messages identiques en JS).
        return Jsonata.function(name, body, CALLBACK_SIGNATURE);
    }

    // ---- fonctions ---------------------------------------------------------------------------------------------

    private static Object toMillis(List<?> args) {
        arity("toMillis", args, 1);
        if (absent(args, 0)) {
            return null;
        }
        Temporal t = parse(text("toMillis", args, 0), "toMillis", 1, false);
        return t.value();
    }

    private static Object fromMillis(List<?> args) {
        arity("fromMillis", args, 1);
        if (absent(args, 0)) {
            return null;
        }
        if (!(args.get(0) instanceof Number n) || args.get(0) instanceof Boolean) {
            throw error("fromMillis", "argument 1 must be a number");
        }
        double d = n.doubleValue();
        if (Double.isNaN(d) || Double.isInfinite(d) || d != Math.rint(d)) {
            throw error("fromMillis", "argument 1 must be an integer number of milliseconds");
        }
        if (d < MIN_MS || d > MAX_MS) {
            throw rangeError("fromMillis");
        }
        return formatInstant((long) d);
    }

    private static Object date(List<?> args) {
        arity("date", args, 2);
        if (absent(args, 0)) {
            return null;
        }
        Temporal t = parseAny("date", args, 0);
        if (t.date()) {
            if (!absent(args, 1)) {
                throw error("date", "an offset cannot apply to a date");
            }
            return formatDate(t.value());
        }
        long day = Math.floorDiv(t.value() + offset("date", args, 1), DAY_MS);
        if (day < MIN_DAY || day > MAX_DAY) {
            throw rangeError("date");
        }
        return formatDate(day);
    }

    private static Object dateAdd(String name, List<?> args, int sign) {
        arity(name, args, 3);
        if (absent(args, 0)) {
            return null;
        }
        Temporal t = parseAny(name, args, 0);
        Duration d = duration(name, args, 1);
        if (t.date()) {
            if (!absent(args, 2)) {
                throw error(name, "an offset cannot apply to a date");
            }
            if (d.hasTime()) {
                throw error(name, "a time part or time unit cannot apply to a date");
            }
            long day = addCalendar(t.value(), d, sign);
            if (day < MIN_DAY || day > MAX_DAY) {
                throw rangeError(name);
            }
            return formatDate(day);
        }
        long offset = offset(name, args, 2);
        long local = t.value() + offset;
        long day = addCalendar(Math.floorDiv(local, DAY_MS), d, sign);
        long result = day * DAY_MS + Math.floorMod(local, DAY_MS) + sign * d.timeMillis() - offset;
        if (result < MIN_MS || result > MAX_MS) {
            throw rangeError(name);
        }
        return formatInstant(result);
    }

    private static Object dateDiff(List<?> args) {
        arity("dateDiff", args, 4);
        if (absent(args, 0)) {
            return null;
        }
        Temporal a = parseAny("dateDiff", args, 0);
        if (absent(args, 1)) {
            throw error("dateDiff", "argument 2 must be text");
        }
        Temporal b = parseAny("dateDiff", args, 1);
        if (a.date() != b.date()) {
            throw error("dateDiff", "arguments 1 and 2 must be both dates or both instants");
        }
        String unit = absent(args, 2) ? (a.date() ? "d" : "ms") : text("dateDiff", args, 2);
        long divisor = switch (unit) {
            case "ms" -> 1L;
            case "s" -> 1_000L;
            case "min" -> 60_000L;
            case "h" -> 3_600_000L;
            case "d", "M", "y" -> 0L;
            default -> throw error("dateDiff", "argument 3 is not a valid unit");
        };
        if (a.date()) {
            if (!absent(args, 3)) {
                throw error("dateDiff", "an offset cannot apply to a date");
            }
            if (divisor > 0) {
                throw error("dateDiff", "a time part or time unit cannot apply to a date");
            }
            return "d".equals(unit) ? b.value() - a.value() : calendarDiff(a.value(), 0, b.value(), 0, unit);
        }
        long offset = offset("dateDiff", args, 3);
        if (divisor > 0) {
            long diff = b.value() - a.value();
            return (diff - diff % divisor) / divisor;
        }
        if ("d".equals(unit)) {
            long diff = b.value() - a.value();
            return (diff - diff % DAY_MS) / DAY_MS;
        }
        long la = a.value() + offset;
        long lb = b.value() + offset;
        return calendarDiff(Math.floorDiv(la, DAY_MS), Math.floorMod(la, DAY_MS), Math.floorDiv(lb, DAY_MS),
                Math.floorMod(lb, DAY_MS), unit);
    }

    private static Object dateTrunc(List<?> args) {
        arity("dateTrunc", args, 3);
        if (absent(args, 0)) {
            return null;
        }
        Temporal t = parseAny("dateTrunc", args, 0);
        String unit = text("dateTrunc", args, 1);
        if (!"d".equals(unit) && !"M".equals(unit) && !"y".equals(unit)) {
            throw error("dateTrunc", "argument 2 is not a valid unit");
        }
        if (t.date()) {
            if (!absent(args, 2)) {
                throw error("dateTrunc", "an offset cannot apply to a date");
            }
            return formatDate(truncDay(t.value(), unit));
        }
        long offset = offset("dateTrunc", args, 2);
        long day = truncDay(Math.floorDiv(t.value() + offset, DAY_MS), unit);
        long result = day * DAY_MS - offset;
        if (result < MIN_MS || result > MAX_MS) {
            throw rangeError("dateTrunc");
        }
        return formatInstant(result);
    }

    private static Object dayOfWeek(List<?> args) {
        arity("dayOfWeek", args, 2);
        if (absent(args, 0)) {
            return null;
        }
        Temporal t = parseAny("dayOfWeek", args, 0);
        long day;
        if (t.date()) {
            if (!absent(args, 1)) {
                throw error("dayOfWeek", "an offset cannot apply to a date");
            }
            day = t.value();
        } else {
            day = Math.floorDiv(t.value() + offset("dayOfWeek", args, 1), DAY_MS);
        }
        return Math.floorMod(day + 3, 7L) + 1;
    }

    private static Object durationMillis(List<?> args) {
        arity("durationMillis", args, 1);
        if (absent(args, 0)) {
            return null;
        }
        Duration d = duration("durationMillis", args, 0);
        if (d.years() != 0 || d.months() != 0) {
            throw error("durationMillis", "a duration with years or months has no fixed length");
        }
        return (d.weeks() * 7 + d.days()) * DAY_MS + d.timeMillis();
    }

    // ---- arithmétique ------------------------------------------------------------------------------------------

    /** Années et mois d'abord (écrêtage au dernier jour du mois), puis semaines et jours. */
    private static long addCalendar(long epochDay, Duration d, int sign) {
        long[] ymd = civil(epochDay);
        long months = ymd[0] * 12 + (ymd[1] - 1) + sign * (d.years() * 12 + d.months());
        long year = Math.floorDiv(months, 12L);
        long month = Math.floorMod(months, 12L) + 1;
        long day = Math.min(ymd[2], daysInMonth(year, month));
        return daysFromCivil(year, month, day) + sign * (d.weeks() * 7 + d.days());
    }

    /** Nombre entier de mois ({@code M}) ou d'années ({@code y}) de {@code a} à {@code b}, tronqué vers zéro. */
    private static long calendarDiff(long dayA, long todA, long dayB, long todB, String unit) {
        if (dayB < dayA || (dayB == dayA && todB < todA)) {
            return -calendarDiff(dayB, todB, dayA, todA, unit);
        }
        long[] a = civil(dayA);
        long[] b = civil(dayB);
        long months = (b[0] - a[0]) * 12 + (b[1] - a[1]);
        long total = a[0] * 12 + (a[1] - 1) + months;
        long day = Math.min(a[2], daysInMonth(Math.floorDiv(total, 12L), Math.floorMod(total, 12L) + 1));
        long shifted = daysFromCivil(Math.floorDiv(total, 12L), Math.floorMod(total, 12L) + 1, day);
        if (shifted > dayB || (shifted == dayB && todA > todB)) {
            months--;
        }
        return "y".equals(unit) ? months / 12 : months;
    }

    private static long truncDay(long epochDay, String unit) {
        if ("d".equals(unit)) {
            return epochDay;
        }
        long[] ymd = civil(epochDay);
        return daysFromCivil(ymd[0], "y".equals(unit) ? 1 : ymd[1], 1);
    }

    static boolean isLeap(long year) {
        return Math.floorMod(year, 4L) == 0 && (Math.floorMod(year, 100L) != 0 || Math.floorMod(year, 400L) == 0);
    }

    static long daysInMonth(long year, long month) {
        return switch ((int) month) {
            case 2 -> isLeap(year) ? 29 : 28;
            case 4, 6, 9, 11 -> 30;
            default -> 31;
        };
    }

    /** Jours depuis 1970-01-01 du jour civil (algorithme de Howard Hinnant, calendrier grégorien proleptique). */
    static long daysFromCivil(long year, long month, long day) {
        long y = month <= 2 ? year - 1 : year;
        long era = Math.floorDiv(y, 400L);
        long yoe = y - era * 400;
        long doy = (153 * (month + (month > 2 ? -3 : 9)) + 2) / 5 + day - 1;
        long doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
        return era * 146_097 + doe - 719_468;
    }

    /** {année, mois, jour} du jour {@code epochDay} depuis 1970-01-01. */
    static long[] civil(long epochDay) {
        long z = epochDay + 719_468;
        long era = Math.floorDiv(z, 146_097L);
        long doe = z - era * 146_097;
        long yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
        long doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
        long mp = (5 * doy + 2) / 153;
        long day = doy - (153 * mp + 2) / 5 + 1;
        long month = mp < 10 ? mp + 3 : mp - 9;
        long year = yoe + era * 400 + (month <= 2 ? 1 : 0);
        return new long[] {year, month, day};
    }

    // ---- analyse et formats ------------------------------------------------------------------------------------

    private static Temporal parseAny(String name, List<?> args, int index) {
        return parse(text(name, args, index), name, index + 1, true);
    }

    private static Temporal parse(String s, String name, int position, boolean allowDate) {
        Temporal t = parseTemporal(s, allowDate);
        if (t == null) {
            throw error(name, "argument " + position + " is not a valid " + (allowDate ? "instant or date" : "instant"));
        }
        return t;
    }

    private static Temporal parseTemporal(String s, boolean allowDate) {
        long day = parseDay(s);
        if (day == Long.MIN_VALUE) {
            return null;
        }
        if (s.length() == 10) {
            return allowDate ? new Temporal(true, day) : null;
        }
        if (s.length() < 17 || s.charAt(10) != 'T' || s.charAt(13) != ':') {
            return null;
        }
        long hour = digits(s, 11, 2);
        long minute = digits(s, 14, 2);
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
            return null;
        }
        int pos = 16;
        long second = 0;
        long millis = 0;
        if (s.charAt(pos) == ':') {
            second = digits(s, pos + 1, 2);
            if (second < 0 || second > 59) {
                return null;
            }
            pos += 3;
            if (pos < s.length() && s.charAt(pos) == '.') {
                int start = pos + 1;
                int end = start;
                while (end < s.length() && s.charAt(end) >= '0' && s.charAt(end) <= '9') {
                    end++;
                }
                if (end == start || end - start > 9) {
                    return null;
                }
                for (int i = 0; i < 3; i++) {
                    millis = millis * 10 + (start + i < end ? s.charAt(start + i) - '0' : 0);
                }
                pos = end;
            }
        }
        long offset = parseOffset(s.substring(pos));
        if (offset == Long.MIN_VALUE) {
            return null;
        }
        long ms = (day * 86_400L + hour * 3_600L + minute * 60L + second) * 1_000L + millis - offset;
        return ms < MIN_MS || ms > MAX_MS ? null : new Temporal(false, ms);
    }

    /** Jour depuis l'époque des dix premiers caractères {@code AAAA-MM-JJ}, ou {@link Long#MIN_VALUE}. */
    private static long parseDay(String s) {
        if (s.length() < 10 || s.charAt(4) != '-' || s.charAt(7) != '-') {
            return Long.MIN_VALUE;
        }
        long year = digits(s, 0, 4);
        long month = digits(s, 5, 2);
        long day = digits(s, 8, 2);
        if (year < 0 || month < 1 || month > 12 || day < 1 || day > daysInMonth(year, month)) {
            return Long.MIN_VALUE;
        }
        return daysFromCivil(year, month, day);
    }

    /** Décalage en millisecondes de {@code Z} ou {@code ±hh:mm} (au plus ±14:00), ou {@link Long#MIN_VALUE}. */
    private static long parseOffset(String s) {
        if ("Z".equals(s)) {
            return 0;
        }
        if (s.length() != 6 || (s.charAt(0) != '+' && s.charAt(0) != '-') || s.charAt(3) != ':') {
            return Long.MIN_VALUE;
        }
        long hours = digits(s, 1, 2);
        long minutes = digits(s, 4, 2);
        if (hours < 0 || minutes < 0 || minutes > 59) {
            return Long.MIN_VALUE;
        }
        long total = hours * 3_600_000L + minutes * 60_000L;
        if (total > MAX_OFFSET_MS) {
            return Long.MIN_VALUE;
        }
        return s.charAt(0) == '-' ? -total : total;
    }

    /** Valeur des {@code length} chiffres ASCII à partir de {@code from}, ou -1 (pas de signe, pas d'espace). */
    private static long digits(String s, int from, int length) {
        if (from + length > s.length()) {
            return -1;
        }
        long value = 0;
        for (int i = from; i < from + length; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
            value = value * 10 + (c - '0');
        }
        return value;
    }

    private static long offset(String name, List<?> args, int index) {
        if (absent(args, index)) {
            return 0;
        }
        long offset = args.get(index) instanceof String s ? parseOffset(s) : Long.MIN_VALUE;
        if (offset == Long.MIN_VALUE) {
            if (!(args.get(index) instanceof String)) {
                throw error(name, "argument " + (index + 1) + " must be text");
            }
            throw error(name, "argument " + (index + 1) + " is not a valid offset (Z, +hh:mm or -hh:mm, at most 14:00)");
        }
        return offset;
    }

    /** Durée ISO 8601 : {@code P[nY][nM][nW][nD][T[nH][nM][n[.fff]S]]}, entiers de 0 à 100 000, au moins un élément. */
    private static Duration duration(String name, List<?> args, int index) {
        String s = text(name, args, index);
        Duration parsed = parseDuration(s);
        if (parsed == null) {
            throw error(name, "argument " + (index + 1) + " is not a valid duration");
        }
        return parsed;
    }

    private static Duration parseDuration(String s) {
        if (s.isEmpty() || s.charAt(0) != 'P') {
            return null;
        }
        long[] parts = new long[6]; // Y M W D H Min
        long seconds = 0;
        long fractionMillis = 0;
        boolean inTime = false;
        boolean any = false;
        boolean timeAny = false;
        int lastRank = -1;
        int pos = 1;
        while (pos < s.length()) {
            if (s.charAt(pos) == 'T') {
                if (inTime) {
                    return null;
                }
                inTime = true;
                lastRank = -1;
                pos++;
                if (pos == s.length()) {
                    return null;
                }
                continue;
            }
            int start = pos;
            while (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                pos++;
            }
            if (pos == start || pos - start > 6 || pos == s.length()) {
                return null;
            }
            long value = digits(s, start, pos - start);
            long millis = 0;
            boolean fractional = false;
            if (s.charAt(pos) == '.') {
                int fractionStart = pos + 1;
                int fractionEnd = fractionStart;
                while (fractionEnd < s.length() && s.charAt(fractionEnd) >= '0' && s.charAt(fractionEnd) <= '9') {
                    fractionEnd++;
                }
                if (fractionEnd == fractionStart || fractionEnd - fractionStart > 3 || fractionEnd == s.length()) {
                    return null;
                }
                for (int i = 0; i < 3; i++) {
                    millis = millis * 10 + (fractionStart + i < fractionEnd ? s.charAt(fractionStart + i) - '0' : 0);
                }
                fractional = true;
                pos = fractionEnd;
            }
            char designator = s.charAt(pos++);
            if (value > MAX_DURATION_PART || (fractional && !(inTime && designator == 'S'))) {
                return null;
            }
            int rank;
            switch (designator) {
                case 'Y' -> rank = inTime ? -2 : 0;
                case 'M' -> rank = inTime ? 5 : 1;
                case 'W' -> rank = inTime ? -2 : 2;
                case 'D' -> rank = inTime ? -2 : 3;
                case 'H' -> rank = inTime ? 4 : -2;
                case 'S' -> rank = inTime ? 6 : -2;
                default -> rank = -2;
            }
            if (rank < 0 || rank <= lastRank) {
                return null;
            }
            lastRank = rank;
            any = true;
            timeAny |= inTime;
            if (rank == 6) {
                seconds = value;
                fractionMillis = millis;
            } else {
                parts[rank] = value;
            }
        }
        if (!any || (inTime && !timeAny)) {
            return null;
        }
        long timeMillis = parts[4] * 3_600_000L + parts[5] * 60_000L + seconds * 1_000L + fractionMillis;
        return new Duration(parts[0], parts[1], parts[2], parts[3], timeMillis);
    }

    static String formatDate(long epochDay) {
        long[] ymd = civil(epochDay);
        return pad(ymd[0], 4) + "-" + pad(ymd[1], 2) + "-" + pad(ymd[2], 2);
    }

    static String formatInstant(long ms) {
        long day = Math.floorDiv(ms, DAY_MS);
        long tod = Math.floorMod(ms, DAY_MS);
        return formatDate(day) + "T" + pad(tod / 3_600_000L, 2) + ":" + pad(tod / 60_000L % 60, 2) + ":"
                + pad(tod / 1_000L % 60, 2) + "." + pad(tod % 1_000L, 3) + "Z";
    }

    private static String pad(long value, int width) {
        String s = Long.toString(value);
        return "0".repeat(Math.max(0, width - s.length())) + s;
    }

    // ---- arguments et erreurs ----------------------------------------------------------------------------------

    private static boolean absent(List<?> args, int index) {
        return index >= args.size() || args.get(index) == null || args.get(index) == Jsonata.NULL_VALUE;
    }

    private static String text(String name, List<?> args, int index) {
        if (absent(args, index) || !(args.get(index) instanceof String s)) {
            throw error(name, "argument " + (index + 1) + " must be text");
        }
        return s;
    }

    private static void arity(String name, List<?> args, int max) {
        // La signature permissive complète la liste d'arguments par des null : seul un argument présent au-delà du
        // maximum compte (même règle côté JavaScript).
        for (int i = max; i < args.size(); i++) {
            if (!absent(args, i)) {
                throw error(name, "too many arguments");
            }
        }
    }

    private static ExpressionEvaluationException rangeError(String name) {
        return error(name, "result out of range (years 0000 to 9999)");
    }

    private static ExpressionEvaluationException error(String name, String message) {
        return new ExpressionEvaluationException("$" + name + ": " + message);
    }
}
