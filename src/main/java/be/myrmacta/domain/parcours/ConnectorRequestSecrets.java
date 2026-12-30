package be.myrmacta.domain.parcours;

import be.myrmacta.domain.parcours.model.InvalidParcoursException;
import be.myrmacta.domain.parcours.model.RequestNode;
import be.myrmacta.domain.parcours.model.RequestNode.Computed;
import be.myrmacta.domain.parcours.model.RequestNode.Concat;
import be.myrmacta.domain.parcours.model.RequestNode.Entry;
import be.myrmacta.domain.parcours.model.RequestNode.Obj;
import be.myrmacta.domain.parcours.model.RequestNode.Read;
import be.myrmacta.domain.parcours.model.RequestNode.Str;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * TODO #315 / registre §194 (D-PARCOURS-HTTP) — aucun secret dans la requête d'un parcours : ils restent dans la
 * configuration chiffrée du connecteur. Le contrôle porte sur l'arbre syntaxique de l'expression bornée
 * (voir {@link be.myrmacta.domain.parcours.port.out.ConnectorRequestParser}) : un nom construit par concaténation,
 * un échappement unicode ou un commentaire ne décale plus le découpage. Il refuse les <b>formes reconnues</b>, pas
 * tout secret possible ; le message nomme l'étape et la clé, jamais la valeur.
 *
 * <p>Règles (revue de sécurité #315, H1 + relecture point 4, N1/N2/N7/N8) :
 * <ul>
 * <li>la racine est un <b>objet littéral simple</b> : un regroupement {@code {…}{…}}, un prédicat, une étape de
 * parcours ou un tri la rend refusée, de même qu'un objet choisi par une condition — seules les formes dont les clés
 * peuvent toutes être lues sont acceptées ;</li>
 * <li>au <b>premier niveau</b>, chaque clé est un littéral pris dans une liste blanche fermée — {@code method, path,
 * pathParams, query, headers, body, url} — et, avec une opération du contrat, uniquement les arguments du contrat
 * ({@code pathParams, query, headers, body} : la méthode et le chemin viennent du contrat, l'exécution les refuse
 * déjà) ;</li>
 * <li>{@code headers} (premier niveau seulement) est un objet littéral simple aux noms littéraux ; un nom
 * d'authentification ou de session est refusé quelle que soit sa valeur ; plus bas, {@code headers} n'est qu'une
 * clé ordinaire (N7) ;</li>
 * <li>{@code url} (premier niveau seulement) : identifiants ({@code user:pass@host}) refusés sur les parties
 * littérales ; un paramètre de secret ({@code ?api_key=…}) n'accepte que la valeur lue du dossier qui le suit —
 * un littéral, ou rien, est refusé ;</li>
 * <li>partout dans l'arbre — y compris dans un tableau, un appel, une condition ou un {@code $merge}, dont les
 * valeurs calculées portent leurs enfants — chaque clé d'objet est un <b>littéral</b> (une clé calculée pourrait
 * s'évaluer en nom de secret), et une clé de secret courante est refusée si sa valeur contient un littéral sans
 * rien lire du dossier ou des variables.</li>
 * </ul>
 * Seules les CLÉS sont visées : {@code {'body': {'category': 'cookie'}}} ou
 * {@code {'body': {'note': 'see git://x@y'}}} passent. Limites assumées et documentées (spec 44 § 12) : la valeur
 * d'une clé ordinaire n'est pas inspectée au-delà de la recherche de clés de secret, et {@code headers} et
 * {@code url} ne sont contrôlés qu'au premier niveau.
 */
final class ConnectorRequestSecrets {

    /** Noms d'en-tête d'authentification ou de session : refusés sous headers, quelle que soit la valeur. */
    private static final Set<String> AUTH_HEADERS = Set.of(
            "authorization", "proxy-authorization", "cookie", "set-cookie",
            "x-api-key", "api-key", "x-auth-token", "x-auth-key", "x-api-token", "x-access-token",
            "private-token", "x-gitlab-token", "x-vault-token", "x-functions-key", "ocp-apim-subscription-key");

    /** Clés de secret courantes : refusées quand leur valeur contient un littéral sans rien lire. */
    private static final Set<String> SECRET_KEYS = Set.of(
            "password", "client_secret", "secret", "secret_key", "private_key",
            "api_key", "apikey", "access_token", "refresh_token", "token");

    /** Clés permises au premier niveau d'une requête sans opération. */
    private static final Set<String> REQUEST_KEYS = Set.of(
            "method", "path", "pathParams", "query", "headers", "body", "url");

    /** Clés permises au premier niveau d'une requête qui vise une opération du contrat. */
    private static final Set<String> OPERATION_KEYS = Set.of("pathParams", "query", "headers", "body");

    /** Une URL avec identifiants ({@code https://user:pass@host}) : le secret serait en clair dans le parcours. */
    private static final Pattern URL_WITH_CREDENTIALS =
            Pattern.compile("[A-Za-z][A-Za-z0-9+.-]*://[^/'\"?\\s#]*@");

    /** Un paramètre d'URL qui porte un secret ({@code ?api_key=…}), mêmes noms que les clés de secret. */
    private static final Pattern SECRET_URL_PARAM =
            Pattern.compile("(?:[?&#])(access_token|api_key|apikey|client_secret|password|refresh_token|secret|secret_key|private_key|token)=",
                    Pattern.CASE_INSENSITIVE);

    private ConnectorRequestSecrets() {}

    /**
     * @param withOperation la requête vise une opération du contrat : seuls les arguments du contrat sont permis
     * @throws InvalidParcoursException dès qu'une forme reconnue de secret apparaît ; le message ne répète jamais la valeur
     */
    static void check(RequestNode root, boolean withOperation) {
        if (!(root instanceof Obj(var entries))) {
            throw new InvalidParcoursException("connectorRequest must be a plain object literal (no grouping, predicate"
                    + " or condition), so its keys can be checked"
                    + ": secrets belong to the connector configuration, not the parcours");
        }
        for (Entry entry : entries) {
            String key = literal(entry.key());
            if (key == null) {
                throw new InvalidParcoursException("connectorRequest top-level keys must be literals (a computed key"
                        + " cannot be checked): secrets belong to the connector configuration, not the parcours");
            }
            // les clés du premier niveau sont comparées exactement : la forme canonique ({@code pathParams}) fait
            // partie du contrat — une casse différente serait silencieusement ignorée à l'exécution
            Set<String> allowed = withOperation ? OPERATION_KEYS : REQUEST_KEYS;
            if (!allowed.contains(key)) {
                throw new InvalidParcoursException("connectorRequest key '" + key + "' is not allowed"
                        + (withOperation
                                ? " (with an operation, only pathParams, query, headers and body: the method and the"
                                        + " path come from the contract)"
                                : " (allowed: method, path, pathParams, query, headers, body, url): the rest belongs"
                                        + " to the connector configuration, not the parcours"));
            }
            if (key.equals("headers")) {
                checkHeaders(entry.value());
            } else if (key.equals("url")) {
                checkUrl(entry.value());
            }
        }
        // la règle des clés de secret vaut partout dans l'arbre, au premier niveau comme au fond
        checkSecretKeys(root);
    }

    /** Règle {@code headers}, au premier niveau seulement : objet littéral simple, noms littéraux, aucun nom d'auth. */
    private static void checkHeaders(RequestNode value) {
        if (!(value instanceof Obj(var headerEntries))) {
            throw new InvalidParcoursException("connectorRequest headers must be a plain object literal, so their"
                    + " names can be checked: secrets belong to the connector configuration, not the parcours");
        }
        for (Entry header : headerEntries) {
            String name = literal(header.key());
            if (name == null) {
                throw new InvalidParcoursException("connectorRequest header names must be literals (a computed header"
                        + " name cannot be checked): secrets belong to the connector configuration, not the parcours");
            }
            if (AUTH_HEADERS.contains(name.toLowerCase(Locale.ROOT))) {
                throw new InvalidParcoursException("connectorRequest must not set the '" + name
                        + "' header (authentication or session): secrets belong to the connector configuration, not the parcours");
            }
        }
    }

    /** Règle {@code url}, au premier niveau seulement : identifiants et paramètres de secret sur les parties littérales. */
    private static void checkUrl(RequestNode value) {
        List<RequestNode> parts = new ArrayList<>();
        flatten(value, parts);
        StringBuilder literals = new StringBuilder();
        for (RequestNode part : parts) {
            if (part instanceof Str(var text)) {
                literals.append(text);
            }
        }
        if (URL_WITH_CREDENTIALS.matcher(literals).find()) {
            throw new InvalidParcoursException("connectorRequest must not use a URL with credentials (user:password@):"
                    + " they belong to the connector configuration, not the parcours");
        }
        // un paramètre de secret n'accepte que la valeur lue du dossier qui le suit : jamais un littéral, ni rien
        boolean pendingParam = false;
        boolean readingValue = false;
        for (RequestNode part : parts) {
            if (part instanceof Read) {
                if (pendingParam) {
                    pendingParam = false;
                    readingValue = true;
                }
                continue;
            }
            if (!(part instanceof Str(var text))) {
                continue;
            }
            if (readingValue && !text.isEmpty() && text.charAt(0) != '&' && text.charAt(0) != '#') {
                throw new InvalidParcoursException("connectorRequest must not pass a literal as the value of a secret"
                        + " URL parameter: it belongs to the connector configuration, not the parcours");
            }
            readingValue = false;
            Matcher param = SECRET_URL_PARAM.matcher(text);
            int from = 0;
            while (param.find(from)) {
                int valueEnd = text.length();
                for (int i = param.end(); i < text.length(); i++) {
                    char c = text.charAt(i);
                    if (c == '&' || c == '#') {
                        valueEnd = i;
                        break;
                    }
                }
                if (param.end() == valueEnd) {
                    // la valeur ne suit pas dans ce littéral : elle doit venir d'une lecture du dossier
                    pendingParam = true;
                } else {
                    throw new InvalidParcoursException("connectorRequest must not pass '" + param.group(1).toLowerCase(Locale.ROOT)
                            + "' as a URL parameter: it belongs to the connector configuration, not the parcours");
                }
                from = valueEnd;
            }
        }
        if (pendingParam) {
            throw new InvalidParcoursException("connectorRequest must not leave a secret URL parameter empty"
                    + " (or set it to a literal): it belongs to the connector configuration, not the parcours");
        }
    }

    /** La règle des clés de secret, partout : un littéral dans la valeur sans aucune lecture du dossier. */
    private static void checkSecretKeys(RequestNode node) {
        switch (node) {
            case Obj(var entries) -> {
                for (Entry entry : entries) {
                    String key = literal(entry.key());
                    if (key == null) {
                        // une clé calculée pourrait s'évaluer en nom de secret : elle doit être un littéral, partout
                        throw new InvalidParcoursException("connectorRequest object keys must be literals anywhere in"
                                + " the request (a computed key cannot be checked): secrets belong to the connector"
                                + " configuration, not the parcours");
                    }
                    if (SECRET_KEYS.contains(key.toLowerCase(Locale.ROOT))
                            && containsLiteral(entry.value()) && !containsRead(entry.value())) {
                        throw new InvalidParcoursException("connectorRequest must not set the key '" + key
                                + "' to a literal: secrets belong to the connector configuration, not the parcours");
                    }
                }
                for (Entry entry : entries) {
                    checkSecretKeys(entry.value());
                }
            }
            case Concat(var parts) -> parts.forEach(ConnectorRequestSecrets::checkSecretKeys);
            case Computed(var children) -> children.forEach(ConnectorRequestSecrets::checkSecretKeys);
            default -> { }
        }
    }

    /** Le texte d'un littéral, ou {@code null} si la clé est calculée. */
    private static String literal(RequestNode node) {
        return node instanceof Str(var value) ? value : null;
    }

    /** Les parties d'une valeur dans l'ordre d'écriture : littéraux, lectures, et le contenu des calculs. */
    private static void flatten(RequestNode node, List<RequestNode> out) {
        switch (node) {
            case Str(var ignored) -> out.add(node);
            case Read(var ignored) -> out.add(node);
            case Concat(var parts) -> parts.forEach(part -> flatten(part, out));
            case Computed(var children) -> children.forEach(child -> flatten(child, out));
            case Obj(var ignored) -> { }
        }
    }

    /** Vrai si la valeur contient un littéral (texte, nombre ou booléen), où qu'il soit dans son arbre. */
    private static boolean containsLiteral(RequestNode node) {
        return switch (node) {
            case Str(var ignored) -> true;
            case Read(var ignored) -> false;
            case Concat(var parts) -> parts.stream().anyMatch(ConnectorRequestSecrets::containsLiteral);
            case Computed(var children) -> children.stream().anyMatch(ConnectorRequestSecrets::containsLiteral);
            case Obj(var entries) -> entries.stream().anyMatch(e -> containsLiteral(e.key()) || containsLiteral(e.value()));
        };
    }

    /** Vrai si la valeur lit quelque chose du dossier ou d'une variable du parcours. */
    private static boolean containsRead(RequestNode node) {
        return switch (node) {
            case Read(var ignored) -> true;
            case Str(var ignored) -> false;
            case Concat(var parts) -> parts.stream().anyMatch(ConnectorRequestSecrets::containsRead);
            case Computed(var children) -> children.stream().anyMatch(ConnectorRequestSecrets::containsRead);
            case Obj(var entries) -> entries.stream().anyMatch(e -> containsRead(e.key()) || containsRead(e.value()));
        };
    }
}
