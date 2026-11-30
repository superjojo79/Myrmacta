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

Sans `baseUrl`, les identifiants Basic et les en-têtes d'instance partent vers l'URL donnée à chaque appel, comme
`authHeaderValue` ([§112](112-orchestration-technique-requete-construite-par-le-bpmn.md)) : le guide recommande de fixer `baseUrl`.

**Impacte :** `docs/specs/06-connecteurs.md`, `docs/specs/18-connecteur-http-rest-service.md`,
`docs/guides/GUIDE-UTILISATEUR.md`.
