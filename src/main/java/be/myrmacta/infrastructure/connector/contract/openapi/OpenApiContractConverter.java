package be.myrmacta.infrastructure.connector.contract.openapi;

import be.myrmacta.domain.connector.contract.ConnectorOperation;
import be.myrmacta.domain.connector.contract.ConnectorOperation.BodySpec;
import be.myrmacta.domain.connector.contract.ContractDraft;
import be.myrmacta.domain.connector.contract.ContractRules;
import be.myrmacta.domain.connector.contract.OpenApiImportResult;
import be.myrmacta.domain.connector.contract.OpenApiImportResult.SkippedOperation;
import be.myrmacta.domain.connector.model.ConnectorValidationException;
import be.myrmacta.domain.connector.port.out.OpenApiContractReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Lit un document OpenAPI 3.0/3.1 et en tire un contrat (TODO §158, D-CONTRACT-OPENAPI-SUBSET).
 *
 * <p>Principe : le contrat produit est <b>au plus aussi strict</b> que le document. Tout ce qui n'est pas repris
 * (mot-clé hors sous-ensemble, format inconnu, motif trop long, cycle entre schémas) est écarté avec un avertissement, jamais
 * transformé en contrainte différente. Seuls les {@code $ref} locaux vers {@code #/components/…} sont suivis ; un
 * {@code $ref} distant refuse l'import entier. {@code servers} et {@code securitySchemes} sont ignorés : l'URL et
 * les secrets restent dans la configuration de l'instance (D-CONTRACT-NO-FETCH).
 */
@Component
public class OpenApiContractConverter implements OpenApiContractReader {

    private static final List<String> METHODS = List.of("get", "post", "put", "patch", "delete");
    private static final Set<String> TYPES = Set.of("string", "number", "integer", "boolean", "object", "array", "null");
    private static final Set<String> SILENT_KEYWORDS = Set.of(
            "example", "examples", "default", "xml", "externalDocs", "deprecated", "readOnly", "writeOnly", "discriminator",
            "$schema", "$id", "$comment", "contentMediaType", "contentEncoding", "nullable");
    private static final Pattern SCHEMA_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_.-]{0,63}");
    private static final Pattern JSON_MEDIA = Pattern.compile("(?i)application/json(\\s*;.*)?");
    private static final String SCHEMA_REF = "#/components/schemas/";
    private static final int MAX_SCHEMA_DEPTH = 14;
    private static final int MAX_REF_CHAIN = 10;
    private static final int MAX_WARNINGS = 100;

    @Override
    public OpenApiImportResult read(byte[] document, String tag, Set<String> operationIds) {
        Map<String, Object> root = OpenApiDocumentParser.parse(document, MAX_BYTES);
        return new Run(root, tag, operationIds == null ? Set.of() : operationIds).execute();
    }

    private static final class Run {
        private final Map<String, Object> root;
        private final String tag;
        private final Set<String> wantedIds;
        private final boolean v30;
        private final Map<String, Object> rawSchemas;
        private final Map<String, Map<String, Object>> converted = new LinkedHashMap<>();
        private final Set<String> inProgress = new LinkedHashSet<>();
        private final Map<String, String> safeToOriginal = new LinkedHashMap<>();
        private final Set<String> warnings = new LinkedHashSet<>();
        private int droppedWarnings;

        Run(Map<String, Object> root, String tag, Set<String> wantedIds) {
            this.root = root;
            this.tag = tag == null || tag.isBlank() ? null : tag;
            this.wantedIds = wantedIds;
            Object version = root.get("openapi");
            if (!(version instanceof String v) || !(v.startsWith("3.0.") || v.startsWith("3.1."))) {
                throw new ConnectorValidationException("openapi: only OpenAPI 3.0.x and 3.1.x documents are supported");
            }
            this.v30 = v.startsWith("3.0.");
            this.rawSchemas = map(components().get("schemas"));
        }

        OpenApiImportResult execute() {
            List<Candidate> candidates = candidates();
            if (candidates.size() > ContractRules.MAX_OPERATIONS) {
                throw new ConnectorValidationException("openapi: " + candidates.size() + " operations; at most "
                        + ContractRules.MAX_OPERATIONS + " per contract (filter by tag or operationId)");
            }
            List<ConnectorOperation> operations = new ArrayList<>();
            List<SkippedOperation> skipped = new ArrayList<>();
            Set<String> usedIds = new LinkedHashSet<>();
            for (Candidate candidate : candidates) {
                try {
                    ConnectorOperation operation = operation(candidate, uniqueId(candidate, usedIds));
                    ContractRules.validate(new ContractDraft(closure(operation), List.of(operation)));
                    operations.add(operation);
                } catch (ConnectorValidationException e) {
                    if (e.getMessage() != null && e.getMessage().startsWith("openapi:")) {
                        throw e;
                    }
                    skipped.add(new SkippedOperation(candidate.method.toUpperCase(Locale.ROOT), shorten(candidate.path), e.getMessage()));
                }
            }
            Map<String, Map<String, Object>> schemas = new LinkedHashMap<>();
            Set<String> reachable = new LinkedHashSet<>();
            for (ConnectorOperation operation : operations) {
                reachable.addAll(closure(operation).keySet());
            }
            converted.forEach((name, schema) -> {
                if (reachable.contains(name)) {
                    schemas.put(name, schema);
                }
            });
            if (droppedWarnings > 0) {
                warnings.add("… " + droppedWarnings + " more warning(s) not listed");
            }
            return new OpenApiImportResult(
                    new ContractDraft(schemas, operations),
                    skipped,
                    new ArrayList<>(warnings),
                    root.get("servers") instanceof List<?> servers ? servers.size() : 0,
                    map(components().get("securitySchemes")).size());
        }

        // ---- opérations ---------------------------------------------------------------------------------------------

        private record Candidate(String method, String path, Map<String, Object> item, Map<String, Object> raw) {}

        private List<Candidate> candidates() {
            List<Candidate> result = new ArrayList<>();
            Map<String, Object> paths = map(root.get("paths"));
            for (Map.Entry<String, Object> entry : paths.entrySet()) {
                Map<String, Object> item = map(entry.getValue());
                if (item.containsKey("$ref")) {
                    throw refuse("a path item with $ref is not supported");
                }
                for (String method : METHODS) {
                    Map<String, Object> raw = map(item.get(method));
                    if (raw.isEmpty() && !(item.get(method) instanceof Map)) {
                        continue;
                    }
                    if (tag != null && !(raw.get("tags") instanceof List<?> tags && tags.contains(tag))) {
                        continue;
                    }
                    if (!wantedIds.isEmpty() && !(raw.get("operationId") instanceof String id && wantedIds.contains(id))) {
                        continue;
                    }
                    result.add(new Candidate(method, entry.getKey(), item, raw));
                }
                for (String other : List.of("head", "options", "trace")) {
                    if (item.containsKey(other)) {
                        warn("method " + other.toUpperCase(Locale.ROOT) + " is not supported and was ignored");
                    }
                }
            }
            return result;
        }

        private ConnectorOperation operation(Candidate c, String operationId) {
            Map<String, Object> pathParams = null;
            Map<String, Object> query = null;
            Map<String, Object> headers = null;
            Map<String, Map<String, Object>> byKey = new LinkedHashMap<>();
            for (Object source : List.of(list(c.item.get("parameters")), list(c.raw.get("parameters")))) {
                for (Object param : (List<?>) source) {
                    Map<String, Object> resolved = resolve(param, "parameters");
                    if (resolved.get("name") instanceof String name && resolved.get("in") instanceof String in) {
                        byKey.put(in + ":" + name, resolved);
                    }
                }
            }
            Map<String, Map<String, Object>> path = new LinkedHashMap<>();
            Map<String, Map<String, Object>> queryProps = new LinkedHashMap<>();
            Map<String, Map<String, Object>> headerProps = new LinkedHashMap<>();
            Set<String> pathRequired = new LinkedHashSet<>();
            Set<String> queryRequired = new LinkedHashSet<>();
            Set<String> headerRequired = new LinkedHashSet<>();
            for (Map<String, Object> param : byKey.values()) {
                String name = (String) param.get("name");
                String in = (String) param.get("in");
                if (!(param.get("schema") instanceof Map)) {
                    warn("a " + in + " parameter without a schema is not constrained");
                }
                Map<String, Object> schema = param.get("schema") instanceof Map ? schema(param.get("schema"), 1) : new LinkedHashMap<>();
                boolean required = Boolean.TRUE.equals(param.get("required"));
                switch (in) {
                    case "path" -> {
                        path.put(name, schema);
                        pathRequired.add(name);
                    }
                    case "query" -> {
                        queryProps.put(name, schema);
                        if (required) {
                            queryRequired.add(name);
                        }
                    }
                    case "header" -> {
                        if (ContractRules.platformHeader(name)) {
                            warn("header " + shorten(name) + " is managed by the platform and was ignored");
                        } else {
                            headerProps.put(name, schema);
                            if (required) {
                                headerRequired.add(name);
                            }
                        }
                    }
                    default -> warn("parameters in " + shorten(in) + " are not supported and were ignored");
                }
            }
            pathParams = objectSchema(path, pathRequired);
            query = objectSchema(queryProps, queryRequired);
            headers = objectSchema(headerProps, headerRequired);

            BodySpec requestBody = null;
            if (c.raw.containsKey("requestBody")) {
                Map<String, Object> body = resolve(c.raw.get("requestBody"), "requestBodies");
                Map<String, Object> json = jsonContent(body);
                if (json == null) {
                    throw new ConnectorValidationException("request body is not application/json");
                }
                requestBody = new BodySpec("application/json", json.get("schema") instanceof Map ? schema(json.get("schema"), 0) : new LinkedHashMap<>(),
                        Boolean.TRUE.equals(body.get("required")));
            }
            Map<String, BodySpec> responses = new LinkedHashMap<>();
            boolean rangeSeen = false;
            for (Map.Entry<String, Object> entry : map(c.raw.get("responses")).entrySet()) {
                String status = entry.getKey();
                if (!"default".equals(status) && !status.matches("[1-5][0-9]{2}")) {
                    warn("response range or key " + shorten(status) + " is not supported: its body is not validated");
                    rangeSeen = true;
                    continue;
                }
                Map<String, Object> json = jsonContent(resolve(entry.getValue(), "responses"));
                responses.put(status, json == null ? null
                        : new BodySpec("application/json", json.get("schema") instanceof Map ? schema(json.get("schema"), 0) : null));
            }
            if (rangeSeen) {
                responses.putIfAbsent("default", null);
            }
            return new ConnectorOperation(
                    operationId, c.method.toUpperCase(Locale.ROOT), c.path, summary(c.raw),
                    pathParams, query, headers, requestBody, responses);
        }

        private static Map<String, Object> objectSchema(Map<String, Map<String, Object>> properties, Set<String> required) {
            if (properties.isEmpty()) {
                return null;
            }
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            schema.put("properties", new LinkedHashMap<>(properties));
            if (!required.isEmpty()) {
                schema.put("required", new ArrayList<>(required));
            }
            return schema;
        }

        private Map<String, Object> jsonContent(Map<String, Object> holder) {
            Map<String, Object> content = map(holder.get("content"));
            for (Map.Entry<String, Object> entry : content.entrySet()) {
                if (JSON_MEDIA.matcher(entry.getKey()).matches()) {
                    return map(entry.getValue());
                }
            }
            return null;
        }

        private static String summary(Map<String, Object> raw) {
            Object text = raw.get("summary") instanceof String ? raw.get("summary") : raw.get("description");
            return text instanceof String s ? clean(s.lines().findFirst().orElse(""), 200) : null;
        }

        private String uniqueId(Candidate c, Set<String> used) {
            String base = c.raw.get("operationId") instanceof String id && !id.isBlank()
                    ? id
                    : c.method + "_" + c.path;
            String safe = base.replaceAll("[^A-Za-z0-9_]", "_");
            if (!Character.isLetter(safe.charAt(0))) {
                safe = "op_" + safe;
            }
            safe = safe.length() > 56 ? safe.substring(0, 56) : safe;
            String candidate = safe;
            for (int i = 2; !used.add(candidate); i++) {
                candidate = safe + "_" + i;
            }
            if (!candidate.equals(base)) {
                warn("operationId " + shorten(base) + " was renamed " + candidate);
            }
            return candidate;
        }

        // ---- schémas ------------------------------------------------------------------------------------------------

        @SuppressWarnings("unchecked")
        private Map<String, Object> schema(Object node, int depth) {
            if (!(node instanceof Map<?, ?> raw)) {
                if (Boolean.FALSE.equals(node)) {
                    warn("a schema \"false\" was replaced by an unconstrained schema");
                }
                return new LinkedHashMap<>();
            }
            Map<String, Object> in = (Map<String, Object>) raw;
            boolean nullable = !v30 ? false : Boolean.TRUE.equals(in.get("nullable"));
            if (in.get("$ref") instanceof String ref) {
                String name = namedSchema(ref);
                Map<String, Object> out = new LinkedHashMap<>();
                if (name == null) {
                    return out;
                }
                out.put("$ref", ContractRules.REF_PREFIX + name);
                return nullable ? nullableRef(out) : out;
            }
            if (depth >= MAX_SCHEMA_DEPTH) {
                warn("a schema nested more than " + MAX_SCHEMA_DEPTH + " levels was truncated");
                return new LinkedHashMap<>();
            }
            Map<String, Object> out = new LinkedHashMap<>();
            Object exclusiveMin = null;
            Object exclusiveMax = null;
            for (Map.Entry<String, Object> entry : in.entrySet()) {
                String key = entry.getKey();
                Object value = entry.getValue();
                switch (key) {
                    case "type" -> {
                        if (value instanceof String t && TYPES.contains(t)) {
                            out.put("type", t);
                        } else if (value instanceof List<?> types) {
                            List<String> kept = types.stream().filter(t -> t instanceof String s && TYPES.contains(s)).map(String.class::cast).toList();
                            if (!kept.isEmpty() && kept.size() == types.size()) {
                                out.put("type", new ArrayList<>(kept));
                            }
                        } else {
                            warn("an unknown schema type was ignored");
                        }
                    }
                    case "title", "description" -> {
                        if (value instanceof String s) {
                            out.put(key, clean(s, ContractRules.MAX_TEXT));
                        }
                    }
                    case "format" -> {
                        if (value instanceof String f && ContractRules.knownFormat(f)) {
                            out.put(key, f);
                        } else {
                            warn("format " + shorten(String.valueOf(value)) + " is not enforced");
                        }
                    }
                    case "pattern" -> {
                        if (value instanceof String p && ContractRules.acceptablePattern(p)) {
                            out.put(key, p);
                        } else {
                            warn("a pattern outside the supported subset (too long, nested quantifier or invalid) is not enforced");
                        }
                    }
                    case "uniqueItems" -> {
                        if (value instanceof Boolean) {
                            out.put(key, value);
                        }
                    }
                    case "const" -> {
                        if (scalarOk(value)) {
                            out.put(key, value);
                        } else {
                            warn("a const outside the supported subset is not enforced");
                        }
                    }
                    case "enum" -> {
                        if (value instanceof List<?> items && !items.isEmpty() && items.size() <= ContractRules.MAX_ENUM
                                && items.stream().allMatch(Run::scalarOk)) {
                            out.put(key, new ArrayList<>(items));
                        } else {
                            warn("an enum outside the supported subset (size, value types) is not enforced");
                        }
                    }
                    case "required" -> {
                        if (value instanceof List<?> names && names.size() <= ContractRules.MAX_PROPERTIES
                                && names.stream().allMatch(String.class::isInstance)) {
                            out.put(key, new ArrayList<>(names));
                        } else {
                            warn("a required list outside the supported subset is not enforced");
                        }
                    }
                    case "properties" -> out.put(key, properties(value, depth));
                    case "items" -> {
                        if (value instanceof Map) {
                            out.put(key, schema(value, depth + 1));
                        } else {
                            warn("items must be a single schema; ignored");
                        }
                    }
                    case "additionalProperties" -> {
                        if (value instanceof Boolean) {
                            out.put(key, value);
                        } else if (value instanceof Map) {
                            out.put(key, schema(value, depth + 1));
                        }
                    }
                    case "oneOf", "anyOf", "allOf" -> {
                        if (value instanceof List<?> items && !items.isEmpty() && items.size() <= ContractRules.MAX_COMBINATOR) {
                            List<Object> converted = new ArrayList<>();
                            items.forEach(item -> converted.add(schema(item, depth + 1)));
                            out.put(key, converted);
                        } else {
                            warn(key + " outside the supported subset is not enforced");
                        }
                    }
                    case "minimum", "maximum", "multipleOf" -> {
                        if (value instanceof Number) {
                            out.put(key, value);
                        }
                    }
                    case "exclusiveMinimum" -> {
                        if (value instanceof Number) {
                            out.put(key, value);
                        } else {
                            exclusiveMin = value;
                        }
                    }
                    case "exclusiveMaximum" -> {
                        if (value instanceof Number) {
                            out.put(key, value);
                        } else {
                            exclusiveMax = value;
                        }
                    }
                    case "minLength", "maxLength", "minItems", "maxItems", "minProperties", "maxProperties" -> {
                        if ((value instanceof Integer || value instanceof Long) && ((Number) value).longValue() >= 0) {
                            out.put(key, value);
                        }
                    }
                    default -> {
                        if (!SILENT_KEYWORDS.contains(key) && !key.startsWith("x-")) {
                            warn("keyword " + shorten(key) + " is not supported; its constraint is not enforced");
                        }
                    }
                }
            }
            if (Boolean.TRUE.equals(exclusiveMin) && out.get("minimum") instanceof Number min) {
                out.remove("minimum");
                out.put("exclusiveMinimum", min);
            }
            if (Boolean.TRUE.equals(exclusiveMax) && out.get("maximum") instanceof Number max) {
                out.remove("maximum");
                out.put("exclusiveMaximum", max);
            }
            dropReadWriteOnlyFromRequired(in, out);
            if (nullable) {
                makeNullable(out);
            }
            return out;
        }

        /** Un champ en lecture seule ou en écriture seule n'est obligatoire que d'un seul côté : on ne l'impose d'aucun. */
        private void dropReadWriteOnlyFromRequired(Map<String, Object> in, Map<String, Object> out) {
            if (!(out.get("required") instanceof List<?> required)) {
                return;
            }
            List<Object> kept = new ArrayList<>(required);
            boolean changed = kept.removeIf(name -> name instanceof String n
                    && map(map(in.get("properties")).get(n)) instanceof Map<String, Object> property
                    && (Boolean.TRUE.equals(property.get("readOnly")) || Boolean.TRUE.equals(property.get("writeOnly"))));
            if (changed) {
                out.put("required", kept);
                warn("readOnly/writeOnly properties are not required (they apply to one direction only)");
            }
        }

        private Map<String, Object> properties(Object value, int depth) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<String, Object> property : map(value).entrySet()) {
                if (out.size() >= ContractRules.MAX_PROPERTIES) {
                    warn("more than " + ContractRules.MAX_PROPERTIES + " properties: the others are not described");
                    break;
                }
                if (property.getKey().length() > 128) {
                    warn("a property with a name longer than 128 characters was ignored");
                    continue;
                }
                out.put(property.getKey(), schema(property.getValue(), depth + 1));
            }
            return out;
        }

        private static void makeNullable(Map<String, Object> out) {
            Object type = out.get("type");
            if (type instanceof String t) {
                out.put("type", new ArrayList<>(List.of(t, "null")));
            } else if (type instanceof List<?> types && !types.contains("null")) {
                List<Object> extended = new ArrayList<>(types);
                extended.add("null");
                out.put("type", extended);
            }
            if (out.get("enum") instanceof List<?> items && !items.contains(null) && items.size() < ContractRules.MAX_ENUM) {
                List<Object> extended = new ArrayList<>(items);
                extended.add(null);
                out.put("enum", extended);
            }
        }

        private static Map<String, Object> nullableRef(Map<String, Object> ref) {
            Map<String, Object> wrapper = new LinkedHashMap<>();
            wrapper.put("oneOf", new ArrayList<>(List.of(ref, new LinkedHashMap<>(Map.of("type", "null")))));
            return wrapper;
        }

        private static boolean scalarOk(Object value) {
            return value == null || value instanceof Boolean || value instanceof Number
                    || (value instanceof String s && s.length() <= 256);
        }

        /** Convertit à la demande le schéma nommé visé par {@code ref} ; {@code null} : à remplacer par « tout ». */
        private String namedSchema(String ref) {
            String original = localName(ref, SCHEMA_REF);
            if (!rawSchemas.containsKey(original)) {
                throw refuse("a $ref targets a schema that the document does not define");
            }
            String safe = original.replaceAll("[^A-Za-z0-9_.-]", "_");
            if (!Character.isLetter(safe.charAt(0))) {
                safe = "S" + safe;
            }
            safe = safe.length() > 64 ? safe.substring(0, 64) : safe;
            if (!SCHEMA_NAME.matcher(safe).matches()) {
                warn("a schema name that cannot be represented was replaced by an unconstrained schema");
                return null;
            }
            String owner = safeToOriginal.putIfAbsent(safe, original);
            if (owner != null && !owner.equals(original)) {
                warn("two schemas map to the name " + safe + "; the second is not enforced");
                return null;
            }
            if (converted.containsKey(safe)) {
                return safe;
            }
            if (!inProgress.add(safe)) {
                warn("a cyclic reference through schema " + safe + " was cut (the recursion is not enforced)");
                return null;
            }
            try {
                Map<String, Object> schema = schema(rawSchemas.get(original), 0);
                converted.put(safe, schema);
            } finally {
                inProgress.remove(safe);
            }
            return safe;
        }

        /** Schémas nommés atteignables depuis l'opération, transitivement. */
        private Map<String, Map<String, Object>> closure(ConnectorOperation operation) {
            Set<String> names = new LinkedHashSet<>();
            List<Object> pending = new ArrayList<>(List.of(operation.pathParams() == null ? Map.of() : operation.pathParams(),
                    operation.query() == null ? Map.of() : operation.query(),
                    operation.headers() == null ? Map.of() : operation.headers()));
            if (operation.requestBody() != null && operation.requestBody().schema() != null) {
                pending.add(operation.requestBody().schema());
            }
            operation.responses().values().stream()
                    .filter(body -> body != null && body.schema() != null)
                    .forEach(body -> pending.add(body.schema()));
            while (!pending.isEmpty()) {
                Object node = pending.remove(pending.size() - 1);
                if (node instanceof Map<?, ?> map) {
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        if ("$ref".equals(entry.getKey()) && entry.getValue() instanceof String ref
                                && ref.startsWith(ContractRules.REF_PREFIX)) {
                            String name = ref.substring(ContractRules.REF_PREFIX.length());
                            if (names.add(name) && converted.containsKey(name)) {
                                pending.add(converted.get(name));
                            }
                        } else {
                            pending.add(entry.getValue());
                        }
                    }
                } else if (node instanceof List<?> items) {
                    pending.addAll(items);
                }
            }
            Map<String, Map<String, Object>> result = new LinkedHashMap<>();
            converted.forEach((name, schema) -> {
                if (names.contains(name)) {
                    result.put(name, schema);
                }
            });
            return result;
        }

        // ---- références et utilitaires -------------------------------------------------------------------------------

        private Map<String, Object> resolve(Object node, String section) {
            Map<String, Object> current = map(node);
            for (int i = 0; i < MAX_REF_CHAIN; i++) {
                if (!(current.get("$ref") instanceof String ref)) {
                    return current;
                }
                String prefix = "#/components/" + section + "/";
                Object target = map(components().get(section)).get(localName(ref, prefix));
                if (!(target instanceof Map)) {
                    throw refuse("a $ref targets a " + section + " entry that the document does not define");
                }
                current = map(target);
            }
            throw refuse("$ref chain too long");
        }

        private Map<String, Object> components() {
            return map(root.get("components"));
        }

        @SuppressWarnings("unchecked")
        private static Map<String, Object> map(Object value) {
            return value instanceof Map<?, ?> m && m.keySet().stream().allMatch(String.class::isInstance)
                    ? (Map<String, Object>) m
                    : Map.of();
        }

        private static List<?> list(Object value) {
            return value instanceof List<?> l ? l : List.of();
        }

        private void warn(String message) {
            if (warnings.size() < MAX_WARNINGS) {
                warnings.add(message);
            } else if (!warnings.contains(message)) {
                droppedWarnings++;
            }
        }

        /** Nom après {@code #/components/…/}. Vide ou contenant un {@code /} : ce n'est pas un nom, on refuse avant tout accès. */
        private static String localName(String ref, String prefix) {
            if (!ref.startsWith(prefix) || ref.length() == prefix.length() || ref.indexOf('/', prefix.length()) >= 0) {
                throw refuse("only local references to " + prefix + "Name are followed");
            }
            return ref.substring(prefix.length());
        }

        private static ConnectorValidationException refuse(String message) {
            return new ConnectorValidationException("openapi: " + message);
        }

        private static String shorten(String text) {
            String clean = clean(text, 60);
            return clean == null ? "" : clean;
        }

        private static String clean(String text, int max) {
            String stripped = text.chars()
                    .filter(c -> !Character.isISOControl(c) || c == '\n' || c == '\t')
                    .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                    .toString()
                    .trim();
            return stripped.length() > max ? stripped.substring(0, max) : stripped;
        }
    }
}
