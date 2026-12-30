# §157 — http-rest : authentification Basic et en-têtes d'instance

> **Statut :** clos · point de premier niveau · [registre](README.md)

Livré (2026-11-30, mandat de l'utilisateur). Beaucoup d'API internes (SIRH, ITSM, GED) n'acceptent ni OAuth2 ni un
en-tête opaque que l'administrateur doit encoder à la main, et exigent une clé d'API ou un code de tenant dans un en-tête
fixe. Prolonge [§48](048-activation-du-connecteur-http-rest-en-role.md) (D-HTTP-AUTH-SHAPE), [§77](077-oauth2-client-credentials-sur-http-rest-d3a.md)
et [§112](112-orchestration-technique-requete-construite-par-le-bpmn.md).

**D-HTTP-BASIC** — `authMode` accepte `BASIC`, à côté de `STATIC_HEADER` (défaut) et `OAUTH2_CLIENT_CREDENTIALS`.
`basicUsername` (sans `:` ni caractère de contrôle) et `basicPassword` (`PASSWORD`, chiffré au repos) sont requis ; le
serveur construit `Authorization: Basic base64(utilisateur:mot de passe)` en UTF-8. Comme en OAuth2, `authHeaderValue` n'est
jamais envoyé et un `Authorization` fourni par l'appelant est supprimé. Pas de rejeu sur `401` : l'identifiant ne change pas.

**D-HTTP-INSTANCE-HEADERS** — champ d'instance `customHeaders` (`SECRET_TEXTAREA`, chiffré) : objet JSON `{"Nom":"valeur"}`
d'en-têtes ajoutés à chaque appel SERVICE. Validé à l'enregistrement : objet JSON, 20 entrées au plus, nom RFC 7230, valeur
sans caractère de contrôle, refus de `Host`, des en-têtes de cadrage, de `Proxy-*` et de `Authorization` (l'authentification
passe par `authMode`). Les contrôles sont partagés avec les `headers` de l'appelant. **L'instance prime** : un en-tête de même
nom (insensible à la casse) fourni par l'appelant est ignoré en silence. Écarté : le refuser avec une erreur, car un process
générique ne connaît pas les en-têtes posés par l'administrateur et ne devrait pas échouer pour cela.

**Revue adversariale.** `BASIC` exige `baseUrl` (« BASIC requires baseUrl so credentials cannot leave the base host ») et un
`customHeaders` non vide l'exige aussi (pour vider : envoyer `{}`) : sans `baseUrl` l'URL est libre à chaque appel et ces secrets
partiraient vers un hôte quelconque. Les valeurs d'en-tête d'instance sont limitées à l'ASCII imprimable (le client envoie `?` pour
le reste, d'où « header X must be ASCII »), à 4096 caractères chacune et 16384 caractères pour le JSON entier. Les en-têtes de l'appelant
ne sont pas soumis à ces bornes. Point ouvert résolu pour `BASIC` et `customHeaders` ; `authHeaderValue` reste inchangé : sans `baseUrl`,
il part vers l'URL donnée à chaque appel, comme en [§112](112-orchestration-technique-requete-construite-par-le-bpmn.md).

**D-HTTP-AUTH-PRECEDENCE** (point ouvert résolu, issue #162) — en `STATIC_HEADER`, quand `authHeaderValue` est renseigné
(non vide), un `Authorization` fourni par l'appelant (toute casse, espaces autour du nom ignorés) est supprimé, comme en `BASIC` et
OAuth2 : l'instance prime dans tous les modes. Avant, l'appelant pouvait écraser le secret d'instance avec `authorization`.
**Changement de comportement :** un process qui s'appuyait sur cet écrasement perd la main sur `Authorization` ; aucun BPMN du
dépôt n'en dépend. Si `authHeaderValue` est vide ou absent, il n'y a pas d'authentification d'instance et l'`Authorization`
de l'appelant est transmis tel quel.

*(Renvoi : la limite « `authHeaderValue` reste inchangé » ci-dessus est fermée depuis le
[§196](196-http-rest-authheadervalue-exige-baseurl.md) — un `authHeaderValue` réellement utilisé exige désormais `baseUrl`, à
l'enregistrement comme à l'exécution ; le texte ci-dessus reste celui d'avant §196.)*

**Impacte :** `docs/specs/06-connecteurs.md`, `docs/specs/18-connecteur-http-rest-service.md`,
`docs/guides/GUIDE-UTILISATEUR.md`.
