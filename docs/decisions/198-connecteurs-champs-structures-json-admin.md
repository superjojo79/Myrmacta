# §198 — Connecteurs : champs structurés JSON de l'écran admin et garde d'enregistrement

> **Statut :** clos · point de premier niveau · [registre](README.md)

[x] clos (2026-12-30, issue [#326](https://github.com/superjojo79/Myrmacta/issues/326)). Écart assumé par rapport à
D-SCOPE-CREATE ([§59](059-formulaire-admin-connecteurs-genere-depuis-configschema-lot.md)) pour la réouverture-édition.

**Constat.** L'écran Admin → Connecteurs envoyait les champs structurés `mapping` et `defaultFields` comme des chaînes,
alors que le connecteur `ebox-inbound` (et les autres connecteurs à champs `JSON`) attend des objets JSON : la création
depuis l'écran était impossible (constaté pendant #141, la démo contournait par `POST /api/connectors`). Par ailleurs,
l'écran ne savait que créer, basculer `enabled` ou supprimer une instance : un connecteur existant ne pouvait pas être
rouvert pour vérifier ou modifier sa configuration sans changer ses valeurs. Enfin, aucune garde centrale n'imposait le
type des champs `ConfigFieldType.JSON` pour huit types (`http-rest`, `flowable-signal`, `flowable-callback`,
`batch-import`, `kafka`, `azure-service-bus`, `imap-inbound`/`graph-mail-inbound` via `InboundMailRouting`) : une chaîne
passée dans `mapping` était acceptée à l'enregistrement puis silencieusement ignorée (repli `Map.of()` à l'exécution).

**D-CONN-JSON-ADMIN-OBJECTS.** L'écran Admin → Connecteurs envoie un **objet JSON** pour chaque champ de schéma de type
`JSON`, jamais une chaîne. Le champ reste saisi dans une zone de texte ; une saisie qui n'est pas un objet JSON valide est
signalée sous le champ et bloque l'envoi (création comme édition), sans appel API. **À la création**, un champ facultatif
laissé vide (JSON, texte ou entier) est omis de la configuration. **En édition**, vider un champ facultatif l'efface : le
frontend envoie `null` pour les champs JSON, texte et entier non secrets (les secrets `PASSWORD`/`SECRET_TEXTAREA`
vides ou masqués restent tels quels, sans suppression), et la fusion serveur retire la clé. Les champs texte destinés à
contenir du JSON brut sans contrat d'objet (`customHeaders`, `uiReads`) restent `SECRET_TEXTAREA` ou `STRING`. Un type
sans schéma poste `config: {}`.

**D-CONN-EDIT-REOPEN.** L'écran rouvre et modifie une instance existante via l'action **Modifier** : chargement par
`GET /api/connectors/{id}` (secrets masqués `********`), préremplissage avec le schéma du type et
`formValuesFromConfig`, titre et bouton **Modifier le connecteur** / **Enregistrer**, bouton **Annuler** pour revenir à
la création, type non modifiable. Les champs JSON s'affichent en texte indenté et sont revalidés avant envoi. La
sauvegarde passe par `PATCH /api/connectors/{id}` avec `{ name, config }` — **`enabled` n'est pas envoyé** : un
enregistrement de la fiche ne change pas le statut actif/inactif. Un champ facultatif vidé en édition est envoyé à
`null` ; dans `mergeConfig`, une valeur `null` non secrète retire la clé de la configuration fusionnée, tandis qu'un
secret nul, vide ou masqué (`isBlankOrMask`) reste conservé comme auparavant. Un aller-retour sans modification renvoie
exactement les mêmes objets JSON. Ce parcours est un **écart assumé à D-SCOPE-CREATE** de la décision §59 (formulaire
limité à la création), rendu nécessaire par l'issue #326 pour qu'un connecteur existant se rouvre et s'enregistre sans
changer ses valeurs. La création reste inchangée.

**D-CONN-JSON-OBJECT-GUARD.** Une validation centrale adossée au schéma dans `ManageConnectorInstanceUseCaseImpl`
(à côté d'`assertKnownConfigKeys`) impose, sur la création et sur la mise à jour **lorsque la configuration change**,
que tout champ de schéma de type `JSON` présent avec une valeur non nulle soit un **objet JSON** (`Map`), sinon
`ConnectorValidationException` (HTTP 400) dont le message nomme le champ et ne répète jamais la valeur. Un `null`
envoyé en édition est retiré par la fusion avant cette garde et ne la déclenche donc pas. Les gardes propres des
connecteurs (`ebox-inbound`, `sftp-pdf-inbound`, `mail-deposit`) restent exécutées avant. Une mise à jour qui ne touche
pas la configuration (basculer `enabled`, renommer) ne déclenche pas cette garde : une instance existante dont la
configuration héritée contient une chaîne reste administrable ; la réactivation revalide la définition du connecteur
comme auparavant (§196).

**Impacte :** `ConfigFieldType` et les schémas des connecteurs `http-rest`, `flowable-signal`, `flowable-callback`,
`batch-import`, `kafka`, `azure-service-bus`, `imap-inbound`, `graph-mail-inbound`, `ebox-inbound`,
`sftp-pdf-inbound`, `mail-deposit` ; `frontend/src/components/connectors/connectorConfig.ts`,
`ConnectorConfigForm.vue`, `SetupConnectionPanel.vue`, `frontend/src/views/admin/ConnectorsAdminView.vue`,
`frontend/src/api/admin.ts`, i18n FR/EN ; `ManageConnectorInstanceUseCaseImpl` ; OpenAPI ;
`docs/specs/06-connecteurs.md` ; `docs/guides/GUIDE-UTILISATEUR.md` ; registre §59 et [identifiants.md](identifiants.md).

**Tests.** Backend : `ManageConnectorInstanceUseCaseImplTest` (refus d'une chaîne sur création et sur changement de
configuration, message nommant le champ sans la valeur, objet accepté, `null` non secret retirant la clé, `null` de
secret conservant la valeur existante, `enabled` inchangé sans revalidation de configuration, bascule `enabled` sans
revalidation d'une configuration héritée) ; `ConnectorAdminApiTest` (POST/PATCH en chaîne → 400 pour les huit types,
objet → 201/200 et valeur conservée, PATCH `mapping: null` retirant la clé et préservant le statut désactivé et le
secret, bascule `enabled` d'une instance existante à configuration héritée inchangée, schémas déclarant les champs
structurés `JSON` et `customHeaders`/`uiReads` en texte). Frontend : `connectorConfig` (analyse d'objet JSON, valeurs
de formulaire depuis la configuration, `null` en édition pour les champs non secrets vidés mais omission à la création,
secrets jamais transformés en suppression), `ConnectorsAdminView.spec.ts` (ouverture, non-modification, vidage d'un
champ JSON envoyant `null`, secrets masqués conservés, erreur JSON bloquante, annulation, création inchangée) ;
Playwright `E2E-CONN-STRUCTURED-326` (création avec objets JSON) et `E2E-CONN-EDIT-326` (réouverture d'un
`ebox-inbound`, enregistrement sans changement en objets, vidage d'un champ puis réouverture avec champ vide, `enabled`
absent du PATCH, JSON invalide bloqué sans PATCH).
