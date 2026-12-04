package be.myrmacta.domain.connector.contract;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Empreinte SHA-256 d'un contenu de contrat, indépendante de l'ordre des clés (journal des révisions). */
public final class ContractDigest {

    private ContractDigest() {}

    public static String of(ContractDraft draft) {
        StringBuilder out = new StringBuilder();
        Map<String, Object> root = new TreeMap<>();
        root.put("schemas", draft.schemas());
        root.put("operations", draft.operations().stream().map(ContractDigest::operation).toList());
        write(root, out);
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(out.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Map<String, Object> operation(ConnectorOperation op) {
        Map<String, Object> map = new TreeMap<>();
        map.put("operationId", op.operationId());
        map.put("method", op.method());
        map.put("pathTemplate", op.pathTemplate());
        map.put("summary", op.summary());
        map.put("pathParams", op.pathParams());
        map.put("query", op.query());
        map.put("headers", op.headers());
        map.put("requestBody", body(op.requestBody()));
        Map<String, Object> responses = new TreeMap<>();
        op.responses().forEach((status, spec) -> responses.put(status, body(spec)));
        map.put("responses", responses);
        return map;
    }

    private static Object body(ConnectorOperation.BodySpec spec) {
        if (spec == null) {
            return null;
        }
        Map<String, Object> map = new TreeMap<>();
        map.put("contentType", spec.contentType());
        map.put("schema", spec.schema());
        if (!Boolean.TRUE.equals(spec.required())) {
            map.put("required", false);
        }
        return map;
    }

    private static void write(Object value, StringBuilder out) {
        if (value == null) {
            out.append("null");
        } else if (value instanceof Map<?, ?> map) {
            out.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> entry : new TreeMap<String, Object>(cast(map)).entrySet()) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                string(entry.getKey(), out);
                out.append(':');
                write(entry.getValue(), out);
            }
            out.append('}');
        } else if (value instanceof List<?> list) {
            out.append('[');
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                write(list.get(i), out);
            }
            out.append(']');
        } else if (value instanceof String text) {
            string(text, out);
        } else {
            out.append(value);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }

    private static void string(String text, StringBuilder out) {
        out.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') {
                out.append('\\').append(c);
            } else if (c < 0x20) {
                out.append(String.format("\\u%04x", (int) c));
            } else {
                out.append(c);
            }
        }
        out.append('"');
    }
}
