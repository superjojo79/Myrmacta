package be.myrmacta.domain.promotion.artifact;

import be.myrmacta.domain.promotion.model.ArtifactType;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * §159 (D-PROMO-PARAMS2, bundle de format 3) — paramètres d'environnement dans les BPMN, les tables DMN, les templates de documents et
 * les gabarits de notification, et références de connecteur par nom dans les BPMN.
 *
 * <ul>
 *   <li>{@code {{NOM}}} est remplacé par la valeur fournie à l'import ; un paramètre absent bloque l'artefact
 *       ({@link EnvironmentParameters.MissingParameterException}). La valeur est <b>échappée</b> selon le fichier qui la reçoit
 *       ({@link Escape}) : elle ne peut ni ouvrir un attribut XML, ni une balise HTML.
 *   <li>{@code {{connector:NOM}}} (BPMN seulement) est remplacé par l'identifiant de l'instance de connecteur de ce nom sur la
 *       cible. Sans instance de ce nom : {@link UnresolvedConnectorException}.
 * </ul>
 *
 * <p>Un bundle antérieur au format 3 n'est jamais transformé : {@code {{…}}} y reste littéral, comme avant.
 */
public final class BundleParameters {

    /** Premier format de bundle dont les BPMN, DMN et templates portent des paramètres. */
    public static final int SINCE_FORMAT = 3;

    public static final int MAX_VALUE_CHARS = 1024;

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{([A-Za-z0-9_.-]{1,64})}}");
    private static final Pattern CONNECTOR_REF = Pattern.compile("\\{\\{connector:([A-Za-z0-9 _.-]{1,128})}}");
    private static final Pattern CONNECTOR_ATTRIBUTE =
            Pattern.compile("flowable:connectorInstanceId=\"([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})\"");

    private BundleParameters() {}

    /** Échappement de la valeur selon le fichier qui la reçoit. */
    public enum Escape {
        /** Attribut ou texte XML (BPMN, DMN). */
        XML,
        /** Texte ou attribut HTML (template de document, corps HTML d'un gabarit). */
        HTML,
        /** Texte brut (objet et corps texte d'un gabarit) : les caractères de contrôle sont déjà refusés. */
        TEXT
    }

    /** Le bundle déclare une référence de connecteur sans instance de ce nom sur la cible. */
    public static final class UnresolvedConnectorException extends RuntimeException {
        private final String connectorName;

        public UnresolvedConnectorException(String connectorName, String message) {
            super(message);
            this.connectorName = connectorName;
        }

        public String connectorName() {
            return connectorName;
        }
    }

    /** Les paramètres ne valent que pour ces artefacts, et seulement à partir du format 3. */
    public static boolean applies(ArtifactType type, int formatVersion) {
        return formatVersion >= SINCE_FORMAT
                && (type == ArtifactType.BPMN || type == ArtifactType.DMN || type == ArtifactType.DOCUMENT_TEMPLATE
                        || type == ArtifactType.NOTIFICATION_TEMPLATE);
    }

    /** Une valeur de paramètre : jamais de caractère de contrôle (ni saut de ligne), bornée. */
    public static void requireSafeValues(Map<String, String> parameters) {
        for (Map.Entry<String, String> p : parameters.entrySet()) {
            String value = p.getValue();
            if (value == null || value.length() > MAX_VALUE_CHARS || value.chars().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("the value of the parameter '" + p.getKey() + "' is missing, longer than "
                        + MAX_VALUE_CHARS + " characters or holds a control character");
            }
        }
    }

    /** Remplace {@code {{NOM}}} par la valeur échappée ; un paramètre absent lève {@code MissingParameterException}. */
    public static String substitute(String text, Map<String, String> parameters, Escape escape, String owner) {
        if (text == null || !text.contains("{{")) {
            return text;
        }
        Matcher m = PLACEHOLDER.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String value = parameters.get(m.group(1));
            if (value == null) {
                // même exception et même message que pour un connecteur : le plan bloque l'artefact qui le porte
                EnvironmentParameters.substitute("{{" + m.group(1) + "}}", parameters, owner);
            }
            m.appendReplacement(out, Matcher.quoteReplacement(escape(value, escape)));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** Remplace {@code {{connector:NOM}}} par l'identifiant de l'instance de ce nom. */
    public static String resolveConnectors(String xml, Function<String, Optional<String>> idByName, String owner) {
        if (xml == null || !xml.contains("{{connector:")) {
            return xml;
        }
        Matcher m = CONNECTOR_REF.matcher(xml);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String name = m.group(1);
            String id = idByName.apply(name).orElseThrow(() -> new UnresolvedConnectorException(name,
                    owner + " references the connector '" + name + "', which does not exist on this instance"));
            m.appendReplacement(out, Matcher.quoteReplacement(id));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** Noms de connecteur référencés par {@code {{connector:NOM}}}. */
    public static Set<String> connectorReferences(String xml) {
        Set<String> names = new LinkedHashSet<>();
        Matcher m = CONNECTOR_REF.matcher(xml == null ? "" : xml);
        while (m.find()) {
            names.add(m.group(1));
        }
        return names;
    }

    /**
     * À l'export : {@code flowable:connectorInstanceId="UUID"} devient {@code "{{connector:NOM}}"} quand l'identifiant est celui d'une
     * instance dont le nom est une référence valide ; sinon il reste tel quel.
     */
    public static String exportConnectorReferences(String xml, Function<String, Optional<String>> nameById) {
        Matcher m = CONNECTOR_ATTRIBUTE.matcher(xml);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            Optional<String> name = nameById.apply(m.group(1).toLowerCase(java.util.Locale.ROOT))
                    .filter(n -> Pattern.matches("[A-Za-z0-9 _.-]{1,128}", n));
            m.appendReplacement(out, Matcher.quoteReplacement(
                    name.map(n -> "flowable:connectorInstanceId=\"{{connector:" + n + "}}\"").orElse(m.group())));
        }
        m.appendTail(out);
        return out.toString();
    }

    private static String escape(String value, Escape escape) {
        if (escape == Escape.TEXT) {
            return value;
        }
        StringBuilder sb = new StringBuilder(value.length() + 8);
        for (char c : value.toCharArray()) {
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }
}
