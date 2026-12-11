package be.myrmacta.infrastructure.connector.contract.openapi;

import be.myrmacta.domain.connector.model.ConnectorValidationException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.representer.Representer;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * (TODO §158, D-CONTRACT-OPENAPI-SAFE-PARSE) Lit un document JSON ou YAML en arbre de {@code Map}/{@code List}/scalaires, avec des bornes dures : taille en octets (JSON comme YAML, avant l'analyse), profondeur,
 * alias YAML (bombe « billion laughs »), clés dupliquées, types YAML étendus (constructeur sûr, dates gardées en texte).
 * Aucune classe n'est instanciée à partir du document.
 */
final class OpenApiDocumentParser {

    /** Même borne de profondeur pour le JSON et pour le YAML (D-CONTRACT-OPENAPI-SAFE-PARSE). */
    private static final int MAX_NESTING_DEPTH = 64;

    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
                    .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(MAX_NESTING_DEPTH).build())
                    .build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();

    private OpenApiDocumentParser() {}

    @SuppressWarnings("unchecked")
    static Map<String, Object> parse(byte[] document, int maxBytes) {
        if (document.length > maxBytes) {
            throw new ConnectorValidationException("openapi: le document dépasse la limite de " + maxBytes + " octets");
        }
        String decoded = decode(document);
        String text = decoded.startsWith("\uFEFF") ? decoded.substring(1) : decoded;
        Object root;
        try {
            root = firstNonSpace(text) == '{' ? JSON.readValue(text, Object.class) : yaml(maxBytes).load(text);
        } catch (RuntimeException e) {
            // Le message d'origine peut citer un extrait du document : on ne le recopie pas.
            throw new ConnectorValidationException("openapi: unreadable document (" + e.getClass().getSimpleName() + ")");
        }
        if (!(root instanceof Map<?, ?> map) || !map.keySet().stream().allMatch(String.class::isInstance)) {
            throw new ConnectorValidationException("openapi: the document must be an object with string keys");
        }
        return (Map<String, Object>) map;
    }

    private static String decode(byte[] document) {
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(document))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new ConnectorValidationException("openapi: the document must be UTF-8");
        }
    }

    private static char firstNonSpace(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!Character.isWhitespace(c) && c != '﻿') {
                return c;
            }
        }
        return ' ';
    }

    private static Yaml yaml(int maxBytes) {
        LoaderOptions options = new LoaderOptions();
        options.setMaxAliasesForCollections(20);
        options.setAllowDuplicateKeys(false);
        options.setAllowRecursiveKeys(false);
        options.setNestingDepthLimit(MAX_NESTING_DEPTH);
        options.setCodePointLimit(maxBytes);
        DumperOptions dumper = new DumperOptions();
        return new Yaml(new PlainConstructor(options), new Representer(dumper), dumper, options);
    }

    /** {@link SafeConstructor} qui garde les dates en texte : une valeur d'exemple n'a pas à devenir un objet. */
    private static final class PlainConstructor extends SafeConstructor {
        PlainConstructor(LoaderOptions options) {
            super(options);
            yamlConstructors.put(Tag.TIMESTAMP, new ConstructYamlStr());
        }
    }
}
