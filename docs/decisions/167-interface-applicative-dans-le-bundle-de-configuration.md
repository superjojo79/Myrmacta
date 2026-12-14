# §167 — Interface applicative dans le bundle de configuration

> **Statut :** ouvert · point de premier niveau · [registre](README.md)

**Décision (2026-12-12, l'auteur).** L'interface applicative d'une flavor (dossier `ui/` : manifeste, thème, écrans, textes) devient
un artefact du bundle de configuration (spec [35](../specs/35-promotion-configuration.md)), **une seule entrée `UI_APP` de clé
`app`**, remplacée en bloc. Dans l'archive ZIP, l'arborescence est conservée (`ui/app.yaml`, `ui/screens/…`) : les fichiers restent
lisibles et diffables dans Git. En mémoire, l'entrée est un document JSON canonique `{"files": {chemin: texte}}` aux clés triées,
ce qui fonde l'empreinte, le plan (créé, modifié, inchangé) et le journal d'import.

**Format 4, seulement quand il le faut.** L'export écrit le format 4 si une interface est en place, le format 3 sinon : une instance
plus ancienne importe encore les bundles qui n'en portent pas. L'import lit les formats 1 à 4 ; un bundle de format 3 qui porte
`UI_APP` est refusé.

**Échec fermé.** Rien n'est écrit tant qu'un validateur d'interface n'est pas en service et que l'interface n'est pas valide : sans
validateur, la ligne du plan est `BLOCKED`. Le validateur est une ressource interne de l'instance, fournie à l'exploitation par un
chemin de configuration `app.ui.validator.wasm` (jamais commitée dans ce dépôt). Même moteur que les overlays (§163, Chicory
en bytecode, une instance par appel), même contrat d'ABI (`alloc`, `process`, aucun import), sans manifeste ni signature :
l'appelant est l'exploitant. Plafonds par défaut : 64 Mio de mémoire, 10 s, 2 appels simultanés, module de 8 Mio. Chemin
illisible ou module non conforme : l'instance ne démarre pas. Une panne, un délai dépassé ou une réponse illisible refusent
l'interface avec un message fixe, jamais un texte du module.

**Bornes.** 2 000 fichiers, 2 Mio par fichier, 8 Mio au total (11 Mio échappés en JSON), chemins relatifs simples de 200 caractères et 8 niveaux au plus
(segments `[A-Za-z0-9_][A-Za-z0-9_.-]*`, jamais `..`, jamais absolu). Texte UTF-8 strict.

**Contexte de validation.** Le validateur lit une flavor entière : Myrmacta lui soumet un manifeste synthétique, les artefacts de
configuration qu'il reconnaît (dossiers, workflows, schémas de tâches, groupes, connecteurs, BPMN, DMN, calendrier, gabarits de
notification ; les autres types sont omis pour ne pas produire d'avertissements « fichier non reconnu ») et l'interface sous `ui/`.
L'état est celui qui résultera de l'import : la configuration actuelle de la cible (lue avec l'acteur de l'import, seulement si un
validateur est en service), recouverte par les seules entrées du bundle qui seront appliquées (ni bloquées, ni en conflit), avec leurs
paramètres résolus. Un connecteur s'apparie par son nom, pas par sa clé d'export. Au-delà de 12 Mio de contenu rassemblé, le plan est
`BLOCKED` d'un message fixe. À l'application, le contexte est relu après les écritures. Les résultats favorables sont mémorisés par
empreinte (cache borné, en mémoire) ; un refus ou une panne ne l'est jamais. Un diagnostic du module peut citer un nom ou une valeur du
contexte du tenant : il n'est montré qu'à l'administrateur de l'import.

**Hors du canal MCP.** L'interface ne passe que par l'archive ZIP de l'écran d'administration : l'export MCP la liste sous
`omitted`, sans son contenu.

**Reste ouvert.** Contenus binaires (images) dans `ui/` : aujourd'hui texte seul. Service des écrans (portail) et lectures exposées :
points distincts.

**Complété par §169 (2026-12-14) :** plusieurs interfaces par instance ; la clé de l'entrée `UI_APP` est l'identifiant de l'interface (plus la clé fixe `app`) et l'archive range chacune sous `ui/<id>/`.
