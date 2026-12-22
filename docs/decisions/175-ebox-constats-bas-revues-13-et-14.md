# §175 — eBox : constats bas des revues de #223 et #224

> **Statut :** clos · point de premier niveau · [registre](README.md)

**Contexte.** Issues [#225](https://github.com/superjojo79/Myrmacta/issues/225) à
[#233](https://github.com/superjojo79/Myrmacta/issues/233). L'issue #222 (signature) était déjà couverte par le §164.

**Décisions.**

- **D-EBOX-FAILURE.** Une instance garde au plus 500 lignes d'échec, et aucune sans nouvel échec depuis 90 jours (la
  fenêtre de lecture). La purge a lieu à l'écriture d'un échec ; index de tri au changeset 064. Le motif vient d'une
  liste fermée (`HTTP_403` et quelques noms d'erreurs) ; tout autre texte devient `FAILURE`.
- **D-EBOX-DOSSIER.** La prise en charge d'un message échoue, comme la recopie du lien, si le dossier est déjà lié à un
  autre message.
- **D-EBOX-PURGE.** Une pièce dont la ligne n'a pas été écrite et que le stockage n'a pas pu effacer fait échouer la
  remise eBox : l'effacement est repris à l'annulation et le message est relu. Les autres connecteurs gardent le
  comportement précédent : le dossier part avec ses pièces signalées écartées.
- **D-EBOX-PARTITION-NOTICE.** Une liste de partitions vérifiable met le constat à jour au classement comme à la
  lecture. Le warn d'une liste vide ou illisible n'est écrit qu'une fois par instance, jusqu'à la prochaine liste
  vérifiable ou au redémarrage.

**Impacte.** `docs/guides/GUIDE-UTILISATEUR.md`, `docs/specs/06-connecteurs.md`, `openapi/openapi.yaml`, changeset 064.
