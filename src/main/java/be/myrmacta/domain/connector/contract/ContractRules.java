package be.myrmacta.domain.connector.contract;

import be.myrmacta.domain.connector.contract.ConnectorOperation.BodySpec;
import be.myrmacta.domain.connector.model.ConnectorValidationException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Règles statiques d'un contrat avant stockage (TODO §158, D-CONTRACT-SUBSET, D-CONTRACT-LIMITS).
 *
 * <p>Le contrat ne contient que du sous-ensemble JSON Schema ci-dessous, jamais un {@code $ref} hors du contrat ni un mot-clé qui
 * ferait lire une ressource ({@code $id}, {@code $schema}, {@code $anchor}, {@code $dynamicRef}…). Tout est borné en
 * profondeur, en nombre de nœuds (y compris après résolution des {@code $ref}, contre les « bombes de références »), en longueur
 * de motif. Les messages nomment un chemin et une règle, jamais une valeur.
 */
public final class ContractRules {

    public static final int MAX_OPERATIONS = 200;
    public static final int MAX_SCHEMAS = 200;
    public static final int MAX_RESPONSES = 20;
    public static final int MAX_DEPTH = 16;
    public static final int MAX_EXPANDED_NODES = 20_000;
    public static final int MAX_PROPERTIES = 200;
    public static final int MAX_ENUM = 500;
    public static final int MAX_COMBINATOR = 20;
    public static final int MAX_PATTERN = 256;
    public static final int MAX_TEXT = 500;
    public static final String REF_PREFIX = "#/schemas/";

    private static final Pattern OPERATION_ID = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,63}");
    private static final Pattern SCHEMA_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_.-]{0,63}");
    private static final Pattern PATH_TEMPLATE = Pattern.compile("/[A-Za-z0-9._~/{}-]{0,511}");
    private static final Pattern MARKER = Pattern.compile("\\{([A-Za-z][A-Za-z0-9_]{0,63})}");
    private static final Pattern PARAM_NAME = Pattern.compile("[A-Za-z0-9_.$-]{1,64}");
    private static final Pattern HEADER_NAME = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]{1,64}");
    private static final Pattern STATUS = Pattern.compile("[1-5][0-9]{2}");
    /** Un groupe qui contient déjà un quantificateur, lui-même quantifié : l'amorce classique d'un ReDoS. */
    private static final Pattern NESTED_QUANTIFIER = Pattern.compile("\\([^)]*[*+}|(][^)]*\\)\\s*[*+{]|\\)\\)\\s*[*+{]");

    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");
    private static final Set<String> BODYLESS_METHODS = Set.of("GET", "DELETE");
    private static final Set<String> TYPES = Set.of("string", "number", "integer", "boolean", "object", "array", "null");
    private static final Set<String> FORMATS = Set.of(
            "date", "date-time", "time", "uuid", "email", "uri", "int32", "int64", "float", "double");
    private static final Set<String> FORBIDDEN_HEADERS = Set.of(
            "host", "authorization", "proxy-authorization", "content-length", "transfer-encoding", "connection",
            "expect", "upgrade", "te", "trailer", "keep-alive", "cookie", "content-type");
    private static final Set<String> NUMBER_KEYWORDS =
            Set.of("minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum", "multipleOf");
    private static final Set<String> COUNT_KEYWORDS =
            Set.of("minLength", "maxLength", "minItems", "maxItems", "minProperties", "maxProperties");
    private static final Set<String> COMBINATORS = Set.of("oneOf", "anyOf", "allOf");

    private ContractRules() {}

    /** Vrai si le motif serait accepté dans un contrat (aide à l'import : on écarte plutôt que de tout refuser). */
    public static boolean acceptablePattern(String pattern) {
        try {
            pattern(pattern, "pattern");
            return true;
        } catch (ConnectorValidationException e) {
            return false;
        }
    }

    /** Vrai si le format fait partie de ceux que le contrat connaît. */
    public static boolean knownFormat(String format) {
        return FORMATS.contains(format);
    }

    /** Vrai si l'en-tête est géré par la plateforme et ne peut pas figurer dans un contrat. */
    public static boolean platformHeader(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return FORBIDDEN_HEADERS.contains(lower) || lower.startsWith("proxy-");
    }

    public static void validate(ContractDraft draft) {
        if (draft.operations().isEmpty()) {
            throw fail("operations", "at least one operation is required");
        }
        if (draft.operations().size() > MAX_OPERATIONS) {
            throw fail("operations", "at most " + MAX_OPERATIONS + " operations");
        }
        if (draft.schemas().size() > MAX_SCHEMAS) {
            throw fail("schemas", "at most " + MAX_SCHEMAS + " named schemas");
        }
        Context context = new Context(draft.schemas());
        for (Map.Entry<String, Map<String, Object>> entry : draft.schemas().entrySet()) {
            String path = "schemas." + safe(entry.getKey());
            if (!SCHEMA_NAME.matcher(entry.getKey()).matches()) {
                throw fail(path, "schema name must match " + SCHEMA_NAME.pattern());
            }
            context.schema(entry.getValue(), path, 0);
        }
        for (String name : draft.schemas().keySet()) {
            context.expandedSizeOfNamed(name, "schemas." + safe(name));
        }
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < draft.operations().size(); i++) {
            ConnectorOperation operation = draft.operations().get(i);
            String path = "operations[" + i + "]";
            validateOperation(operation, path, context);
            if (!ids.add(operation.operationId())) {
                throw fail(path + ".operationId", "duplicate operationId");
            }
        }
    }

    // ---- opération ----------------------------------------------------------------------------------------------

    private static void validateOperation(ConnectorOperation op, String path, Context context) {
        if (!OPERATION_ID.matcher(op.operationId()).matches()) {
            throw fail(path + ".operationId", "must match " + OPERATION_ID.pattern());
        }
        if (!METHODS.contains(op.method())) {
            throw fail(path + ".method", "must be one of GET, POST, PUT, PATCH, DELETE");
        }
        if (op.summary() != null) {
            text(op.summary(), path + ".summary", 200);
        }
        Set<String> markers = pathMarkers(op.pathTemplate(), path + ".pathTemplate");
        parameters(op.pathParams(), path + ".pathParams", context, ParamKind.PATH, markers);
        parameters(op.query(), path + ".query", context, ParamKind.QUERY, null);
        parameters(op.headers(), path + ".headers", context, ParamKind.HEADER, null);
        if (op.requestBody() != null) {
            if (BODYLESS_METHODS.contains(op.method())) {
                throw fail(path + ".requestBody", op.method() + " does not accept a body");
            }
            body(op.requestBody(), path + ".requestBody", context, true);
        }
        if (op.responses().size() > MAX_RESPONSES) {
            throw fail(path + ".responses", "at most " + MAX_RESPONSES + " responses");
        }
        for (Map.Entry<String, BodySpec> response : op.responses().entrySet()) {
            String key = response.getKey();
            String responsePath = path + ".responses." + safe(key);
            if (!"default".equals(key) && !STATUS.matcher(key).matches()) {
                throw fail(responsePath, "status must be a three-digit HTTP status or default");
            }
            if (response.getValue() != null) {
                body(response.getValue(), responsePath, context, false);
            }
        }
    }

    private static Set<String> pathMarkers(String template, String path) {
        if (template.length() > 512 || !PATH_TEMPLATE.matcher(template).matches()) {
            throw fail(path, "must start with / and use only letters, digits, . _ ~ - / and {name} (512 characters at most)");
        }
        if (template.contains("//")) {
            throw fail(path, "must not contain //");
        }
        for (String segment : template.substring(1).split("/", -1)) {
            if (segment.isEmpty() && template.length() > 1 && !template.endsWith("/")) {
                throw fail(path, "must not contain an empty segment");
            }
            if (segment.chars().allMatch(c -> c == '.') && !segment.isEmpty()) {
                throw fail(path, "must not contain a segment made of dots");
            }
        }
        Set<String> markers = new HashSet<>();
        Matcher matcher = MARKER.matcher(template);
        int consumed = 0;
        while (matcher.find()) {
            if (!markers.add(matcher.group(1))) {
                throw fail(path, "a {name} marker appears twice");
            }
            consumed += matcher.end() - matcher.start();
        }
        long braces = template.chars().filter(c -> c == '{' || c == '}').count();
        if (braces != 2L * markers.size()) {
            throw fail(path, "unbalanced or invalid {name} marker");
        }
        return markers;
    }

    private enum ParamKind { PATH, QUERY, HEADER }

    private static void parameters(
            Map<String, Object> schema, String path, Context context, ParamKind kind, Set<String> markers) {
        if (schema == null) {
            if (kind == ParamKind.PATH && !markers.isEmpty()) {
                throw fail(path, "required: the path has {name} markers");
            }
            return;
        }
        if (!"object".equals(schema.get("type"))) {
            throw fail(path, "must be a schema of type object");
        }
        context.schema(schema, path, 0);
        Object properties = schema.get("properties");
        Set<String> names = properties instanceof Map<?, ?> map ? stringKeys(map) : Set.of();
        for (String name : names) {
            String propertyPath = path + ".properties." + safe(name);
            switch (kind) {
                case PATH -> {
                    if (!markers.contains(name)) {
                        throw fail(propertyPath, "has no {" + safe(name) + "} marker in pathTemplate");
                    }
                }
                case QUERY -> {
                    if (!PARAM_NAME.matcher(name).matches()) {
                        throw fail(propertyPath, "invalid query parameter name");
                    }
                }
                case HEADER -> {
                    String lower = name.toLowerCase(Locale.ROOT);
                    if (!HEADER_NAME.matcher(name).matches()) {
                        throw fail(propertyPath, "invalid header name");
                    }
                    if (FORBIDDEN_HEADERS.contains(lower) || lower.startsWith("proxy-")) {
                        throw fail(propertyPath, "this header is managed by the platform and cannot be declared");
                    }
                }
            }
        }
        if (kind == ParamKind.PATH) {
            for (String marker : markers) {
                if (!names.contains(marker)) {
                    throw fail(path + ".properties", "missing a schema for the {" + safe(marker) + "} marker");
                }
            }
            Object required = schema.get("required");
            Set<String> requiredNames = required instanceof List<?> list ? new HashSet<>(strings(list)) : Set.of();
            if (!requiredNames.containsAll(markers)) {
                throw fail(path + ".required", "every {name} marker is required");
            }
        }
    }

    private static void body(BodySpec body, String path, Context context, boolean schemaRequired) {
        if (!"application/json".equals(body.contentType())) {
            throw fail(path + ".contentType", "only application/json is supported");
        }
        if (body.schema() == null) {
            if (schemaRequired) {
                throw fail(path + ".schema", "required");
            }
            return;
        }
        context.schema(body.schema(), path + ".schema", 0);
    }

    // ---- schéma -------------------------------------------------------------------------------------------------

    private static final class Context {
        private final Map<String, Map<String, Object>> named;
        private final Map<String, Long> memo = new HashMap<>();
        private final Set<String> inProgress = new HashSet<>();

        Context(Map<String, Map<String, Object>> named) {
            this.named = named;
        }

        /** Vérifie un schéma et lève s'il dépasse la limite après résolution des références. */
        void schema(Object node, String path, int depth) {
            long size = size(node, path, depth);
            if (size > MAX_EXPANDED_NODES) {
                throw fail(path, "schema too large once its references are expanded (limit " + MAX_EXPANDED_NODES + ")");
            }
        }

        long expandedSizeOfNamed(String name, String path) {
            return named(name, path);
        }

        private long named(String name, String path) {
            Long known = memo.get(name);
            if (known != null) {
                return known;
            }
            if (!inProgress.add(name)) {
                throw fail(path, "cyclic reference through schema " + safe(name));
            }
            long size = size(named.get(name), "schemas." + safe(name), 0);
            inProgress.remove(name);
            if (size > MAX_EXPANDED_NODES) {
                throw fail(path, "schema too large once its references are expanded (limit " + MAX_EXPANDED_NODES + ")");
            }
            memo.put(name, size);
            return size;
        }

        private long size(Object node, String path, int depth) {
            if (depth > MAX_DEPTH) {
                throw fail(path, "schema nested more than " + MAX_DEPTH + " levels");
            }
            if (!(node instanceof Map<?, ?> raw)) {
                throw fail(path, "a schema must be an object");
            }
            long total = 1;
            for (Map.Entry<?, ?> entry : raw.entrySet()) {
                if (!(entry.getKey() instanceof String key)) {
                    throw fail(path, "keys must be strings");
                }
                Object value = entry.getValue();
                String at = path + "." + safe(key);
                switch (key) {
                    case "type" -> type(value, at);
                    case "title", "description" -> text(value, at, MAX_TEXT);
                    case "format" -> {
                        if (!(value instanceof String format) || !FORMATS.contains(format)) {
                            throw fail(at, "unsupported format");
                        }
                    }
                    case "pattern" -> pattern(value, at);
                    case "uniqueItems" -> {
                        if (!(value instanceof Boolean)) {
                            throw fail(at, "must be a boolean");
                        }
                    }
                    case "const" -> scalar(value, at);
                    case "enum" -> {
                        if (!(value instanceof List<?> list) || list.isEmpty() || list.size() > MAX_ENUM) {
                            throw fail(at, "must be a list of 1 to " + MAX_ENUM + " values");
                        }
                        for (Object item : list) {
                            scalar(item, at);
                        }
                    }
                    case "required" -> {
                        if (!(value instanceof List<?> list) || list.size() > MAX_PROPERTIES) {
                            throw fail(at, "must be a list of at most " + MAX_PROPERTIES + " names");
                        }
                        strings(list);
                    }
                    case "properties" -> {
                        if (!(value instanceof Map<?, ?> properties) || properties.size() > MAX_PROPERTIES) {
                            throw fail(at, "must be an object of at most " + MAX_PROPERTIES + " properties");
                        }
                        for (Map.Entry<?, ?> property : properties.entrySet()) {
                            if (!(property.getKey() instanceof String name) || name.length() > 128) {
                                throw fail(at, "property names must be strings of 128 characters at most");
                            }
                            total += size(property.getValue(), at + "." + safe(name), depth + 1);
                        }
                    }
                    case "items" -> total += size(value, at, depth + 1);
                    case "additionalProperties" -> {
                        if (!(value instanceof Boolean)) {
                            total += size(value, at, depth + 1);
                        }
                    }
                    case "oneOf", "anyOf", "allOf" -> {
                        if (!(value instanceof List<?> list) || list.isEmpty() || list.size() > MAX_COMBINATOR) {
                            throw fail(at, "must be a list of 1 to " + MAX_COMBINATOR + " schemas");
                        }
                        for (int i = 0; i < list.size(); i++) {
                            total += size(list.get(i), at + "[" + i + "]", depth + 1);
                        }
                    }
                    case "$ref" -> {
                        if (!(value instanceof String ref) || !ref.startsWith(REF_PREFIX)) {
                            throw fail(at, "only a reference of the form " + REF_PREFIX + "Name is supported");
                        }
                        String name = ref.substring(REF_PREFIX.length());
                        if (!named.containsKey(name)) {
                            throw fail(at, "unknown schema " + safe(name));
                        }
                        total += named(name, at);
                    }
                    default -> {
                        if (NUMBER_KEYWORDS.contains(key)) {
                            if (!(value instanceof Number)) {
                                throw fail(at, "must be a number");
                            }
                        } else if (COUNT_KEYWORDS.contains(key)) {
                            if (!(value instanceof Integer || value instanceof Long) || ((Number) value).longValue() < 0) {
                                throw fail(at, "must be a non-negative integer");
                            }
                        } else {
                            throw fail(at, "keyword not supported in a contract");
                        }
                    }
                }
                if (total > MAX_EXPANDED_NODES * 2L) {
                    throw fail(path, "schema too large once its references are expanded (limit " + MAX_EXPANDED_NODES + ")");
                }
            }
            return total;
        }
    }

    private static void type(Object value, String path) {
        if (value instanceof String single && TYPES.contains(single)) {
            return;
        }
        if (value instanceof List<?> list && !list.isEmpty() && list.size() <= TYPES.size()
                && list.stream().allMatch(item -> item instanceof String type && TYPES.contains(type))) {
            return;
        }
        throw fail(path, "must be a JSON type or a list of JSON types");
    }

    private static void pattern(Object value, String path) {
        if (!(value instanceof String pattern) || pattern.isEmpty() || pattern.length() > MAX_PATTERN) {
            throw fail(path, "must be a regular expression of 1 to " + MAX_PATTERN + " characters");
        }
        if (NESTED_QUANTIFIER.matcher(pattern).find()) {
            throw fail(path, "a quantified group containing a quantifier, an alternation or another group is refused (catastrophic backtracking)");
        }
        try {
            Pattern.compile(pattern);
        } catch (PatternSyntaxException e) {
            throw fail(path, "invalid regular expression");
        }
    }

    private static void scalar(Object value, String path) {
        if (value != null && !(value instanceof String || value instanceof Number || value instanceof Boolean)) {
            throw fail(path, "must be a string, a number, a boolean or null");
        }
        if (value instanceof String text && text.length() > 256) {
            throw fail(path, "values are limited to 256 characters");
        }
    }

    private static void text(Object value, String path, int max) {
        if (!(value instanceof String text) || text.length() > max
                || text.chars().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\t')) {
            throw fail(path, "must be a text of at most " + max + " characters without control characters");
        }
    }

    private static Set<String> stringKeys(Map<?, ?> map) {
        Set<String> keys = new HashSet<>();
        for (Object key : map.keySet()) {
            if (key instanceof String text) {
                keys.add(text);
            }
        }
        return keys;
    }

    private static List<String> strings(List<?> list) {
        for (Object item : list) {
            if (!(item instanceof String)) {
                throw fail("required", "must contain only names");
            }
        }
        @SuppressWarnings("unchecked")
        List<String> strings = (List<String>) list;
        return strings;
    }

    /** Texte sûr à citer dans un message : court, imprimable. */
    static String safe(String value) {
        String trimmed = value == null ? "" : value.length() > 40 ? value.substring(0, 40) + "..." : value;
        return trimmed.replaceAll("[^\\p{Print}]", "?");
    }

    private static ConnectorValidationException fail(String path, String message) {
        return new ConnectorValidationException("contract." + path + ": " + message);
    }
}
