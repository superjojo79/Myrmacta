package be.myrmacta.infrastructure.web.promotion;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.Tag;

/**
 * Ce que le serveur lit de {@code ui/app.yaml} (§170, A3b.2) : les types de dossier que l'interface déclare ({@code dossier-types}) et
 * ses rôles ({@code roles}: identifiant -> groupes {@code maps-to}). Le reste du fichier est ignoré : le serveur n'interprète pas
 * l'interface, il borne seulement ce qu'elle peut lire. Lecture bornée (taille, profondeur, alias, clés dupliquées, types étendus) ;
 * tout document hors forme donne un manifeste vide (rien n'est déclaré : aucune lecture).
 */
record UiAppManifest(Set<String> dossierTypes, Map<String, Set<String>> roles) {

    static final int MAX_BYTES = 64 * 1024;
    static final int MAX_ENTRIES = 100;
    static final UiAppManifest EMPTY = new UiAppManifest(Set.of(), Map.of());

    private static final Pattern TYPE_CODE = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern ROLE_ID = Pattern.compile("[a-z][a-z0-9-]{0,63}");
    private static final Pattern GROUP_CODE = Pattern.compile("[A-Z][A-Z0-9_]{1,63}");

    static UiAppManifest parse(String text) {
        if (text == null || text.length() > MAX_BYTES) {
            return EMPTY;
        }
        Object root;
        try {
            root = yaml().load(text);
        } catch (RuntimeException e) {
            return EMPTY;
        }
        if (!(root instanceof Map<?, ?> map)) {
            return EMPTY;
        }
        return new UiAppManifest(dossierTypes(map.get("dossier-types")), roles(map.get("roles")));
    }

    private static Set<String> dossierTypes(Object value) {
        Set<String> result = new LinkedHashSet<>();
        if (value instanceof List<?> list && list.size() <= MAX_ENTRIES) {
            for (Object item : list) {
                if (item instanceof String code && TYPE_CODE.matcher(code).matches()) {
                    result.add(code);
                }
            }
        }
        return Set.copyOf(result);
    }

    private static Map<String, Set<String>> roles(Object value) {
        Map<String, Set<String>> result = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map && map.size() <= MAX_ENTRIES) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() instanceof String id && ROLE_ID.matcher(id).matches() && entry.getValue() instanceof Map<?, ?> role) {
                    result.put(id, groups(role.get("maps-to")));
                }
            }
        }
        return Map.copyOf(result);
    }

    private static Set<String> groups(Object value) {
        List<Object> raw = new ArrayList<>();
        if (value instanceof String single) {
            raw.add(single);
        } else if (value instanceof List<?> list && list.size() <= MAX_ENTRIES) {
            raw.addAll(list);
        }
        Set<String> result = new LinkedHashSet<>();
        for (Object item : raw) {
            if (item instanceof String code && GROUP_CODE.matcher(code).matches()) {
                result.add(code);
            }
        }
        return Set.copyOf(result);
    }

    private static Yaml yaml() {
        LoaderOptions options = new LoaderOptions();
        options.setMaxAliasesForCollections(0);
        options.setAllowDuplicateKeys(false);
        options.setAllowRecursiveKeys(false);
        options.setNestingDepthLimit(16);
        options.setCodePointLimit(MAX_BYTES);
        return new Yaml(new PlainConstructor(options), new org.yaml.snakeyaml.representer.Representer(new org.yaml.snakeyaml.DumperOptions()),
                new org.yaml.snakeyaml.DumperOptions(), options);
    }

    /** {@link SafeConstructor} qui garde les dates en texte : une valeur n'a pas à devenir un objet. */
    private static final class PlainConstructor extends SafeConstructor {
        PlainConstructor(LoaderOptions options) {
            super(options);
            yamlConstructors.put(Tag.TIMESTAMP, new ConstructYamlStr());
        }
    }
}
