package be.myrmacta.infrastructure.document;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.thymeleaf.context.IContext;
import org.thymeleaf.exceptions.TemplateProcessingException;
import org.thymeleaf.expression.Dates;
import org.thymeleaf.expression.Lists;
import org.thymeleaf.expression.Numbers;
import org.thymeleaf.expression.Strings;

/**
 * Allowlist B2 (D-40) : chemins de propriétés du modèle, {@code #vars}, et méthodes
 * <em>déclarées</em> sur {@link Dates}, {@link Numbers}, {@link Strings}, {@link Lists}.
 * Pas de SpEL {@code T()}, pas {@code #beans}/{@code #request}, pas {@code new}, pas
 * {@code Object.getClass}/{@code wait}/{@code notify} (A-EXPR-METHODS).
 */
final class SafeThymeleafExpressionSupport {

    private static final Set<String> UTILITIES = Set.of("dates", "numbers", "strings", "lists");
    private static final Set<String> BLOCKED_PROPERTIES =
            Set.of("class", "getclass", "wait", "notify", "notifyall");

    private SafeThymeleafExpressionSupport() {}

    static void assertAllowed(String raw) {
        new Parser(raw, null, null, null).parseTop();
    }

    /**
     * §192 — noms cités après {@code dossierFields} dans les expressions d'un contenu <b>déjà décodé</b> (entités HTML
     * défaites) : {@code ${dossierFields.x}}, {@code *{…}}, {@code #vars.dossierFields.x}, arguments d'utilitaires
     * imbriqués. Seul le premier segment compte ; un texte littéral entre guillemets n'est pas une citation. Une
     * expression que l'analyseur refuse (opérateur, appel interdit) ne cite rien ; une expression trop imbriquée lève
     * {@link StackOverflowError} comme au rendu ({@code ThymeleafHtmlTemplateProcessor} l'y borne déjà) : elle ne cite
     * rien non plus. Dans les deux cas les autres expressions restent lues. Ce parcours n'évalue rien (contexte
     * absent) et ne change ni le rendu ni la validation.
     */
    static Set<String> dossierFieldReferences(String decodedHtml) {
        Set<String> names = new java.util.LinkedHashSet<>();
        for (String expression : closedVariableExpressions(decodedHtml == null ? "" : decodedHtml)) {
            // Collecte à part : les noms ne comptent que si l'expression se parse entièrement.
            Set<String> cited = new java.util.LinkedHashSet<>();
            try {
                new Parser(expression, null, null, cited).parseTop();
                names.addAll(cited);
            } catch (RuntimeException | StackOverflowError ignored) {
                // une expression illisible ou trop imbriquée ne cite rien, le bilan continue
            }
        }
        return names;
    }

    /**
     * §192 — mêmes bornes de balayage qu'{@link #extractVariableExpressions} (mêmes helpers), mais une expression non
     * fermée arrête la lecture au lieu de l'échouer : les expressions complètes qui la précèdent restent rendues.
     */
    private static List<String> closedVariableExpressions(String html) {
        List<String> expressions = new ArrayList<>();
        int i = 0;
        while (i < html.length()) {
            int open = indexOfExprOpen(html, i);
            if (open < 0) {
                break;
            }
            int end = matchingBrace(html, open + 2);
            if (end < 0) {
                break;
            }
            expressions.add(html.substring(open + 2, end));
            i = end + 1;
        }
        return expressions;
    }

    static Object evaluate(IContext context, String raw) {
        return evaluate(context, raw, null);
    }

    /**
     * Évalue avec des bornes de coût (gabarits de notification et templates de document, registre §123, issue #43) ;
     * {@code limits == null} : pas de budget. Chaque évaluation débite le budget du rendu (voir {@link ExpressionLimits})
     * et son résultat est plafonné. La concaténation Thymeleaf {@code +} est pesée par l'analyseur gardé, avant
     * allocation. Les messages ne citent aucune valeur ni expression.
     */
    static Object evaluate(IContext context, String raw, ExpressionLimits limits) {
        Object value = new Parser(raw, context, limits).parseTop();
        if (limits != null) {
            assertStringWithinLimit(value, limits);
            ExpressionLimits.charge(1L + (raw == null ? 0 : raw.length()) / 64 + weight(value));
            if (value instanceof String text && !thymeleafWouldAddAsNumber(text)) {
                return new MeteredText(text);
            }
        }
        return value;
    }

    /** Poids d'une valeur : sa longueur divisée par 64 pour une chaîne, sa taille pour une collection. */
    private static long weight(Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal.precision() / 64;
        }
        if (value instanceof BigInteger integer) {
            return integer.bitLength() / 200;
        }
        if (value instanceof CharSequence text) {
            return text.length() / 64;
        }
        if (value instanceof Collection<?> collection) {
            return collection.size();
        }
        if (value instanceof Map<?, ?> map) {
            return map.size();
        }
        if (value != null && value.getClass().isArray()) {
            return Array.getLength(value);
        }
        return 0L;
    }

    /** Un grand nombre (les opérateurs de Thymeleaf multiplient des {@code BigDecimal} sans borne) est plafonné comme une chaîne. */
    private static void assertNumberWithinLimit(Object value, ExpressionLimits limits) {
        // 10 bits de poids fort pour 3 chiffres décimaux : bitLength > 3,33 x chiffres.
        if ((value instanceof BigDecimal decimal && decimal.precision() > limits.stringMaxChars())
                || (value instanceof BigInteger integer && integer.bitLength() > limits.stringMaxChars() * 10L / 3)) {
            throw new TemplateProcessingException(
                    ExpressionLimits.COST_MESSAGE + " (number longer than " + limits.stringMaxChars() + " digits)");
        }
    }

    private static void assertStringWithinLimit(Object value, ExpressionLimits limits) {
        assertNumberWithinLimit(value, limits);
        if (value instanceof CharSequence text && text.length() > limits.stringMaxChars()) {
            throw new TemplateProcessingException(
                    ExpressionLimits.COST_MESSAGE + " (string longer than " + limits.stringMaxChars() + " characters)");
        }
    }

    static List<String> extractVariableExpressions(String html) {
        List<String> expressions = new ArrayList<>();
        int i = 0;
        while (i < html.length()) {
            int dollar = indexOfExprOpen(html, i);
            if (dollar < 0) {
                break;
            }
            int start = dollar + 2;
            int end = matchingBrace(html, start);
            if (end < 0) {
                throw unsupported("Unclosed template expression");
            }
            expressions.add(html.substring(start, end));
            i = end + 1;
        }
        return expressions;
    }

    private static int indexOfExprOpen(String html, int from) {
        int dollar = html.indexOf("${", from);
        int star = html.indexOf("*{", from);
        if (dollar < 0) {
            return star;
        }
        if (star < 0) {
            return dollar;
        }
        return Math.min(dollar, star);
    }

    private static int matchingBrace(String html, int start) {
        int depth = 1;
        boolean inSingle = false;
        boolean inDouble = false;
        boolean escape = false;
        for (int i = start; i < html.length(); i++) {
            char c = html.charAt(i);
            if (escape) {
                escape = false;
                continue;
            }
            if ((inSingle || inDouble) && c == '\\') {
                escape = true;
                continue;
            }
            if (!inDouble && c == '\'') {
                inSingle = !inSingle;
                continue;
            }
            if (!inSingle && c == '"') {
                inDouble = !inDouble;
                continue;
            }
            if (inSingle || inDouble) {
                continue;
            }
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    static TemplateProcessingException unsupported(String raw) {
        return new TemplateProcessingException("Unsupported Thymeleaf expression: " + raw);
    }

    private static final class Parser {
        private final String source;
        private final IContext context;
        private final ExpressionLimits limits;
        /** §192 — non nul seulement pour {@link #dossierFieldReferences(String)} : noms collectés, jamais au rendu. */
        private final Set<String> dossierFieldNames;
        private int index;

        private Parser(String raw, IContext context, ExpressionLimits limits) {
            this(raw, context, limits, null);
        }

        private Parser(String raw, IContext context, ExpressionLimits limits, Set<String> dossierFieldNames) {
            this.source = raw == null ? "" : raw.trim();
            this.context = context;
            this.limits = limits;
            this.dossierFieldNames = dossierFieldNames;
            this.index = 0;
        }

        private boolean validateOnly() {
            return context == null;
        }

        private Object parseTop() {
            if (source.isEmpty()) {
                throw unsupported(source);
            }
            Object value = parseExpr();
            if (index != source.length()) {
                throw unsupported(source);
            }
            return value;
        }

        private Object parseExpr() {
            skipWs();
            if (index >= source.length()) {
                throw unsupported(source);
            }
            char c = source.charAt(index);
            if (c == '#') {
                return parseHash();
            }
            if (c == '\'' || c == '"') {
                return parseStringLiteral();
            }
            if (c == '-' || Character.isDigit(c)) {
                return parseNumberLiteral();
            }
            if (isIdentStart(c)) {
                String ident = parseIdent();
                skipWs();
                if ("new".equals(ident)) {
                    throw unsupported(source);
                }
                if ("T".equals(ident) && peek('(')) {
                    throw unsupported(source);
                }
                if (isBareKeyword(ident)) {
                    return keywordValue(ident);
                }
                return finishPropertyPath(ident);
            }
            throw unsupported(source);
        }

        private boolean isBareKeyword(String ident) {
            if (!("true".equals(ident) || "false".equals(ident) || "null".equals(ident))) {
                return false;
            }
            skipWs();
            return !peek('.') && !peek('(');
        }

        private static Object keywordValue(String ident) {
            if ("true".equals(ident)) {
                return Boolean.TRUE;
            }
            if ("false".equals(ident)) {
                return Boolean.FALSE;
            }
            return null;
        }

        private Object parseHash() {
            consume('#');
            String objectName = parseIdent();
            if ("vars".equals(objectName)) {
                return parseVars();
            }
            if (!UTILITIES.contains(objectName)) {
                throw unsupported(source);
            }
            skipWs();
            consume('.');
            skipWs();
            String methodName = parseIdent();
            assertNotBlocked(methodName);
            skipWs();
            consume('(');
            List<Object> args = parseArgList();
            consume(')');
            skipWs();
            if (peek('.')) {
                throw unsupported(source);
            }
            return invokeUtility(objectName, methodName, args);
        }

        private Object parseVars() {
            skipWs();
            consume('.');
            skipWs();
            String first = parseIdent();
            assertNotBlocked(first);
            List<String> rest = new ArrayList<>();
            skipWs();
            while (peek('.')) {
                consume('.');
                skipWs();
                String next = parseIdent();
                assertNotBlocked(next);
                skipWs();
                if (peek('(')) {
                    throw unsupported(source);
                }
                rest.add(next);
            }
            if (peek('(')) {
                throw unsupported(source);
            }
            collectDossierField(first, rest);
            if (validateOnly()) {
                return null;
            }
            Object current = context.getVariable(first);
            if (current == null) {
                throw new TemplateProcessingException("Unknown template variable: " + first);
            }
            for (String property : rest) {
                current = readProperty(current, property, source);
            }
            return current;
        }

        private Object finishPropertyPath(String first) {
            assertNotBlocked(first);
            List<String> rest = new ArrayList<>();
            while (peek('.')) {
                consume('.');
                String next = parseIdent();
                assertNotBlocked(next);
                skipWs();
                if (peek('(')) {
                    throw unsupported(source);
                }
                rest.add(next);
            }
            collectDossierField(first, rest);
            if (validateOnly()) {
                return null;
            }
            Object current = context.getVariable(first);
            if (current == null) {
                throw new TemplateProcessingException("Unknown template variable: " + first);
            }
            for (String property : rest) {
                current = readProperty(current, property, source);
            }
            return current;
        }

        /** §192 — {@code dossierFields.<nom>…} : seul le premier segment après {@code dossierFields} est collecté. */
        private void collectDossierField(String first, List<String> rest) {
            if (dossierFieldNames != null && "dossierFields".equals(first) && !rest.isEmpty()) {
                dossierFieldNames.add(rest.get(0));
            }
        }

        private List<Object> parseArgList() {
            skipWs();
            List<Object> args = new ArrayList<>();
            if (peek(')')) {
                return args;
            }
            args.add(parseExpr());
            skipWs();
            while (peek(',')) {
                consume(',');
                args.add(parseExpr());
                skipWs();
            }
            return args;
        }

        private Object invokeUtility(String objectName, String methodName, List<Object> args) {
            Class<?> type = utilityType(objectName);
            List<Method> candidates = declaredMethods(type, methodName, args.size());
            if (candidates.isEmpty()) {
                throw unsupported(source);
            }
            if (validateOnly()) {
                return null;
            }
            if (limits != null) {
                assertWithinLimits(objectName, methodName, args);
            }
            Object target = utilityInstance(objectName, context.getLocale());
            Exception last = null;
            for (Method method : candidates) {
                try {
                    Object[] invokeArgs = coerceArguments(method, args);
                    method.setAccessible(true);
                    Object result = method.invoke(target, invokeArgs);
                    if (limits != null) {
                        assertResultWithinLimits(result);
                    }
                    return result;
                } catch (InvocationTargetException ex) {
                    if (ex.getCause() instanceof Error error) {
                        // Une OutOfMemoryError (ou autre Error) n'est pas une raison d'essayer une autre surcharge.
                        throw error;
                    }
                    last = ex;
                } catch (ReflectiveOperationException | IllegalArgumentException ex) {
                    last = ex;
                }
            }
            throw new TemplateProcessingException("Unsupported Thymeleaf expression: " + source, last);
        }

        private static TemplateProcessingException costLimit(String reason) {
            return new TemplateProcessingException(ExpressionLimits.COST_MESSAGE + " (" + reason + ")");
        }

        /**
         * Bornes d'un appel d'utilitaire, vérifiées avant de l'exécuter : opérandes (chaînes plafonnées, entiers dans la
         * plage {@code int}), sorties démultipliées à partir d'un petit gabarit ({@code sequence}, {@code repeat},
         * {@code replace}, {@code join}, {@code format*}) et poids des opérandes débité du budget.
         */
        private void assertWithinLimits(String objectName, String methodName, List<Object> args) {
            int max = limits.utilityMaxSize();
            int stringMax = limits.stringMaxChars();
            if ("strings".equals(objectName) && "randomAlphanumeric".equals(methodName)) {
                throw costLimit("#strings.randomAlphanumeric is not allowed");
            }
            long operandWeight = 0;
            for (Object arg : args) {
                if (arg instanceof CharSequence text && text.length() > stringMax) {
                    throw costLimit("string operand longer than " + stringMax + " characters");
                }
                assertNumberWithinLimit(arg, limits);
                operandWeight += weight(arg);
            }
            ExpressionLimits.charge(1 + operandWeight);
            if ("numbers".equals(objectName) && "sequence".equals(methodName)) {
                long from = intArg(args, 0);
                long to = intArg(args, 1);
                long step = args.size() > 2 ? intArg(args, 2) : 1L;
                if (step == 0) {
                    throw costLimit("#numbers.sequence step");
                }
                if (Math.abs(to - from) / Math.abs(step) + 1 > max) {
                    throw costLimit("#numbers.sequence size exceeds " + max);
                }
            }
            if ("strings".equals(objectName) && "repeat".equals(methodName)) {
                long times = intArg(args, 1);
                long length = Math.max(1, String.valueOf(args.get(0)).length());
                if (times < 0 || times > max || times * length > max) {
                    throw costLimit("#strings.repeat size exceeds " + max);
                }
            }
            if ("numbers".equals(objectName) && methodName.contains("ormat")) {
                // Seuls les nombres après le nombre à formater (nombre de chiffres) sont bornés.
                for (int i = 1; i < args.size(); i++) {
                    if (args.get(i) instanceof Number number && Math.abs(number.doubleValue()) > max) {
                        throw costLimit("#numbers." + methodName + " digits exceed " + max);
                    }
                }
            }
            if ("strings".equals(objectName) && methodName.contains("eplace") && args.size() == 3) {
                long total = charCount(args.get(0));
                long before = String.valueOf(args.get(1)).length();
                long after = String.valueOf(args.get(2)).length();
                long matches = before == 0 ? total + 1 : total / before;
                if (total + matches * Math.max(0, after - before) > stringMax) {
                    throw costLimit("#strings.replace result would exceed " + stringMax + " characters");
                }
            }
            if ("strings".equals(objectName) && methodName.contains("oin") && args.size() >= 2) {
                long count = weight(args.get(0));
                long separator = String.valueOf(args.get(1)).length();
                if (charCount(args.get(0)) + count * separator > stringMax) {
                    throw costLimit("#strings." + methodName + " result would exceed " + stringMax + " characters");
                }
            }
        }

        private void assertResultWithinLimits(Object result) {
            assertStringWithinLimit(result, limits);
            if (result != null && (result instanceof Collection<?> || result.getClass().isArray())
                    && weight(result) > limits.stringMaxChars()) {
                throw costLimit("collection larger than " + limits.stringMaxChars() + " elements");
            }
            ExpressionLimits.charge(weight(result));
        }

        /** Nombre de caractères d'une chaîne, ou de tous les éléments d'une collection ou d'un tableau. */
        private static long charCount(Object value) {
            if (value instanceof Collection<?> collection) {
                long total = 0;
                for (Object element : collection) {
                    total += String.valueOf(element).length();
                }
                return total;
            }
            if (value != null && value.getClass().isArray() && !value.getClass().getComponentType().isPrimitive()) {
                long total = 0;
                for (int i = 0; i < Array.getLength(value); i++) {
                    total += String.valueOf(Array.get(value, i)).length();
                }
                return total;
            }
            return String.valueOf(value).length();
        }

        /** Un entier dans la plage {@code int} (un décimal entier est accepté), sinon refus : pas de troncature. */
        private static int intValue(Number number) {
            if (number instanceof Double || number instanceof Float) {
                double value = number.doubleValue();
                if (value != Math.rint(value) || Math.abs(value) > Integer.MAX_VALUE) {
                    throw costLimit("numeric argument out of range");
                }
                return (int) value;
            }
            long value = number.longValue();
            if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
                throw costLimit("numeric argument out of range");
            }
            return (int) value;
        }

        private static int intArg(List<Object> args, int position) {
            if (position < args.size() && args.get(position) instanceof Number number) {
                return intValue(number);
            }
            throw costLimit("numeric argument expected");
        }

        private static Class<?> utilityType(String objectName) {
            return switch (objectName) {
                case "dates" -> Dates.class;
                case "numbers" -> Numbers.class;
                case "strings" -> Strings.class;
                case "lists" -> Lists.class;
                default -> throw unsupported(objectName);
            };
        }

        private static Object utilityInstance(String objectName, Locale locale) {
            Locale resolved = locale == null ? Locale.ROOT : locale;
            return switch (objectName) {
                case "dates" -> new Dates(resolved);
                case "numbers" -> new Numbers(resolved);
                case "strings" -> new Strings(resolved);
                case "lists" -> new Lists();
                default -> throw unsupported(objectName);
            };
        }

        private static List<Method> declaredMethods(Class<?> type, String name, int argCount) {
            List<Method> matches = new ArrayList<>();
            for (Method method : type.getDeclaredMethods()) {
                if (method.isSynthetic() || method.isBridge() || !method.getName().equals(name)) {
                    continue;
                }
                if (arityMatches(method, argCount)) {
                    matches.add(method);
                }
            }
            return matches;
        }

        private static boolean arityMatches(Method method, int argCount) {
            int params = method.getParameterCount();
            if (method.isVarArgs()) {
                return argCount >= params - 1;
            }
            return params == argCount;
        }

        private static Object[] coerceArguments(Method method, List<Object> args) {
            Class<?>[] types = method.getParameterTypes();
            if (!method.isVarArgs()) {
                Object[] coerced = new Object[types.length];
                for (int i = 0; i < types.length; i++) {
                    coerced[i] = coerce(types[i], args.get(i));
                }
                return coerced;
            }
            int fixed = types.length - 1;
            Object[] coerced = new Object[types.length];
            for (int i = 0; i < fixed; i++) {
                coerced[i] = coerce(types[i], args.get(i));
            }
            Class<?> component = types[fixed].getComponentType();
            int extra = args.size() - fixed;
            Object array = Array.newInstance(component, extra);
            for (int i = 0; i < extra; i++) {
                Array.set(array, i, coerce(component, args.get(fixed + i)));
            }
            coerced[fixed] = array;
            return coerced;
        }

        private static Object coerce(Class<?> param, Object value) {
            if (value == null) {
                if (param.isPrimitive()) {
                    throw new IllegalArgumentException("null primitive");
                }
                return null;
            }
            Class<?> boxed = box(param);
            if (boxed.isInstance(value)) {
                return value;
            }
            if (value instanceof Number number) {
                if (boxed == Integer.class) {
                    return intValue(number);
                }
                if (boxed == Long.class) {
                    return number.longValue();
                }
                if (boxed == Double.class) {
                    return number.doubleValue();
                }
                if (boxed == Float.class) {
                    return number.floatValue();
                }
                if (boxed == Short.class) {
                    return (short) narrow(number, Short.MIN_VALUE, Short.MAX_VALUE);
                }
                if (boxed == Byte.class) {
                    return (byte) narrow(number, Byte.MIN_VALUE, Byte.MAX_VALUE);
                }
                if (boxed == Number.class) {
                    return number;
                }
            }
            if (boxed == Date.class) {
                if (value instanceof Date date) {
                    return date;
                }
                if (value instanceof Instant instant) {
                    return Date.from(instant);
                }
            }
            if (boxed == String.class && value instanceof String string) {
                return string;
            }
            if (param == Object.class) {
                return value;
            }
            if (List.class.isAssignableFrom(param) && value instanceof List<?> list) {
                return list;
            }
            throw new IllegalArgumentException("Cannot coerce " + value.getClass().getName() + " to " + param.getName());
        }

        private static Class<?> box(Class<?> type) {
            if (!type.isPrimitive()) {
                return type;
            }
            if (type == int.class) {
                return Integer.class;
            }
            if (type == long.class) {
                return Long.class;
            }
            if (type == double.class) {
                return Double.class;
            }
            if (type == float.class) {
                return Float.class;
            }
            if (type == short.class) {
                return Short.class;
            }
            if (type == byte.class) {
                return Byte.class;
            }
            if (type == boolean.class) {
                return Boolean.class;
            }
            if (type == char.class) {
                return Character.class;
            }
            return type;
        }

        private String parseIdent() {
            skipWs();
            if (index >= source.length() || !isIdentStart(source.charAt(index))) {
                throw unsupported(source);
            }
            int start = index;
            index++;
            while (index < source.length() && isIdentPart(source.charAt(index))) {
                index++;
            }
            return source.substring(start, index);
        }

        private String parseStringLiteral() {
            char quote = source.charAt(index);
            index++;
            StringBuilder builder = new StringBuilder();
            while (index < source.length()) {
                char c = source.charAt(index);
                if (c == '\\' && index + 1 < source.length()) {
                    builder.append(source.charAt(index + 1));
                    index += 2;
                    continue;
                }
                if (c == quote) {
                    if (index + 1 < source.length() && source.charAt(index + 1) == quote) {
                        builder.append(quote);
                        index += 2;
                        continue;
                    }
                    index++;
                    return builder.toString();
                }
                builder.append(c);
                index++;
            }
            throw unsupported(source);
        }

        private Object parseNumberLiteral() {
            int start = index;
            if (peek('-')) {
                index++;
            }
            if (index >= source.length() || !Character.isDigit(source.charAt(index))) {
                throw unsupported(source);
            }
            while (index < source.length() && Character.isDigit(source.charAt(index))) {
                index++;
            }
            boolean decimal = false;
            if (peek('.') && index + 1 < source.length() && Character.isDigit(source.charAt(index + 1))) {
                decimal = true;
                index++;
                while (index < source.length() && Character.isDigit(source.charAt(index))) {
                    index++;
                }
            }
            String token = source.substring(start, index);
            if (decimal) {
                return Double.valueOf(token);
            }
            try {
                return Integer.valueOf(token);
            } catch (NumberFormatException ex) {
                return Long.valueOf(token);
            }
        }

        private void skipWs() {
            while (index < source.length() && Character.isWhitespace(source.charAt(index))) {
                index++;
            }
        }

        private boolean peek(char expected) {
            return index < source.length() && source.charAt(index) == expected;
        }

        /** Les appelants ont déjà sauté les blancs : consume ne le refait pas. */
        private void consume(char expected) {
            if (!peek(expected)) {
                throw unsupported(source);
            }
            index++;
        }

        /** Entier déjà contrôlé par {@link #intValue(Number)}, refusé s'il ne tient pas dans la cible. */
        private static int narrow(Number number, int min, int max) {
            int value = intValue(number);
            if (value < min || value > max) {
                throw costLimit("numeric argument out of range");
            }
            return value;
        }
    }

    private static void assertNotBlocked(String name) {
        if (BLOCKED_PROPERTIES.contains(name.toLowerCase(Locale.ROOT))) {
            throw unsupported(name);
        }
    }

    /**
     * Read-only property access (follow-up to D-40 Phase 9 finding). Only two shapes are
     * allowed, both {@code public} — no {@code setAccessible}, no arbitrary bare-name
     * method, no private/package/protected member reachable regardless of naming:
     *
     * <ul>
     *   <li>JavaBean getters — {@code get<Name>()} / {@code is<Name>()};
     *   <li>Java record canonical accessors — {@code <name>()}, resolved via
     *       {@link Class#getRecordComponents()} rather than by matching an arbitrary
     *       method name, so a record's own extra methods aren't reachable this way.
     * </ul>
     */
    private static Object readProperty(Object target, String name, String fullExpression) {
        assertNotBlocked(name);
        if (target instanceof Map<?, ?> map) {
            if (!map.containsKey(name)) {
                throw new TemplateProcessingException("Unknown template property: " + fullExpression);
            }
            Object value = map.get(name);
            if (value == null) {
                throw new TemplateProcessingException("Unknown template property: " + fullExpression);
            }
            return value;
        }
        Method method = beanGetter(target.getClass(), name);
        if (method == null && target.getClass().isRecord()) {
            method = recordAccessor(target.getClass(), name);
        }
        if (method == null) {
            throw new TemplateProcessingException("Unknown template property: " + fullExpression);
        }
        try {
            Object value = method.invoke(target);
            if (value == null) {
                throw new TemplateProcessingException("Unknown template property: " + fullExpression);
            }
            return value;
        } catch (TemplateProcessingException ex) {
            throw ex;
        } catch (ReflectiveOperationException ex) {
            throw new TemplateProcessingException("Unknown template property: " + fullExpression, ex);
        }
    }

    private static Method beanGetter(Class<?> type, String name) {
        String cap = name.substring(0, 1).toUpperCase(Locale.ROOT) + name.substring(1);
        Method method = findPublicNoArg(type, "get" + cap);
        if (method == null) {
            method = findPublicNoArg(type, "is" + cap);
        }
        return method;
    }

    private static Method recordAccessor(Class<?> type, String name) {
        for (RecordComponent component : type.getRecordComponents()) {
            if (component.getName().equals(name)) {
                return component.getAccessor();
            }
        }
        return null;
    }

    private static Method findPublicNoArg(Class<?> type, String methodName) {
        Class<?> current = type;
        while (current != null && current != Object.class) {
            for (Method method : current.getDeclaredMethods()) {
                if (!method.isSynthetic()
                        && !method.isBridge()
                        && Modifier.isPublic(method.getModifiers())
                        && method.getName().equals(methodName)
                        && method.getParameterCount() == 0) {
                    return method;
                }
            }
            current = current.getSuperclass();
        }
        return null;
    }

    private static boolean isIdentStart(char c) {
        return Character.isLetter(c) || c == '_';
    }

    private static boolean isIdentPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    /**
     * Même critère que {@code EvaluationUtils.evaluateAsNumber} : premier caractère chiffre, {@code +} ou {@code -},
     * et {@link java.math.BigDecimal} accepte le texte rogné. Ces chaînes restent des {@code String}, sinon
     * {@code +} concatène et {@code ==} ne compare plus les nombres (issue #43).
     */
    private static boolean thymeleafWouldAddAsNumber(String text) {
        if (text.isEmpty()) {
            return false;
        }
        char first = text.charAt(0);
        boolean numericStart = (first >= '0' && first <= '9') || first == '+' || first == '-';
        if (!numericStart) {
            return false;
        }
        try {
            new java.math.BigDecimal(text.trim());
            return true;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    /**
     * Chaîne dont {@link #toString()} pèse le {@code +} Thymeleaf avant l'allocation (issue #43). {@link #equals}
     * délègue au texte : {@code ==} compare les classes puis {@code equals}, et les tests comparent à une chaîne.
     */
    private static final class MeteredText implements CharSequence {
        private final String value;

        private MeteredText(String value) {
            this.value = value;
        }

        @Override
        public int length() {
            return value.length();
        }

        @Override
        public char charAt(int index) {
            return value.charAt(index);
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return value.subSequence(start, end);
        }

        @Override
        public String toString() {
            ExpressionLimits.accountMaterialized(value.length());
            return value;
        }

        @Override
        public boolean equals(Object other) {
            if (other instanceof MeteredText metered) {
                return value.equals(metered.value);
            }
            return value.equals(other);
        }

        @Override
        public int hashCode() {
            return value.hashCode();
        }
    }
}
