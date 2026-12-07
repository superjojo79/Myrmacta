# PostgreSQL embarqué (zonky) — tests et démos/QA

> **Statut : livré** (TODO §91). Remplace la décision de test **D-TESTCONTAINERS-EXEC** et la partie
> PostgreSQL de **D-TESTCONTAINERS** (feature `fiabilisation-tests-plateforme`). Docs SDD :
> [requirements](https://github.com/superjojo79/FlowForge/blob/e91aa7b0f1d781e02e8418a72da40cf6b027d9ce/docs/ai/requirements/2026-10-02-feature-zonky-embedded-postgres.md),
> [design](https://github.com/superjojo79/FlowForge/blob/e91aa7b0f1d781e02e8418a72da40cf6b027d9ce/docs/ai/design/2026-10-02-feature-zonky-embedded-postgres.md),
> [implementation](https://github.com/superjojo79/FlowForge/blob/e91aa7b0f1d781e02e8418a72da40cf6b027d9ce/docs/ai/implementation/2026-10-02-feature-zonky-embedded-postgres.md).

## Décision

| Sujet | Choix |
|---|---|
| Moteur de test | PostgreSQL **réel et embarqué** (`io.zonky.test:embedded-postgres`), version majeure **17** alignée sur docker-compose. H2 et son mode `PostgreSQL` sont supprimés. |
| Isolation | Une instance par JVM de test, **une base par contexte Spring**, initialisée par `docker/postgres/init/01-init-tenant-schema.sql` (schéma `tenant_dev` + rôle applicatif non-superuser). |
| Exécution | Sans Docker. `initdb` refuse root : utilisateur non-root, ou `MYRMACTA_TEST_PG_URL` pour un PostgreSQL externe. |
| `*IT` | Inclus dans `./mvnw verify` (ils n'y étaient pas : pas de Failsafe). |
| Changelogs | Plus aucune branche `dbms: h2` ; checksums PostgreSQL inchangés, gardés par `ChangelogChecksumStabilityIT`. |
| Démo/QA | Profil Spring `embedded-db` + profil Maven `embedded-db` : base **persistante** (`APP_EMBEDDED_DB_DATA_DIR`), absente du jar de production, interdite avec un profil `prod`/`production` ou `APP_ENVIRONMENT=production` (défaut). |

## Démo par paquets (profil `demo`, TODO §127)

Sur la base embarquée, le profil Spring `demo` installe une démo complète, pour les présentations et les captures du
site ([§127](../decisions/127-demo-par-paquets-et-captures-du-site.md), issue #55) :

- **Paquets** (`DemoPack`) : chacun installe un exemple, ou un jeu d'états, par les vrais cas d'usage. `DemoSeeder`
  les installe dans l'ordre (`order()`, unique), au démarrage de l'application, et passe ceux que `installed()` dit
  présents. `installed()` ne regarde que le **dernier** effet du paquet (D-DEMO-INSTALL, §135) : le brouillon
  `routageCourrier` pour les états (proposé seulement si l'incident SIRH existe), la tâche `validationAcces` de Sarah
  pour l'onboarding (Élise, qui passe par la même tâche, ne compte pas). Un dossier dont le processus n'a jamais
  démarré est relancé sur place ; un processus déjà terminé ne l'est pas. Un paquet interrompu avant est rejoué, sans
  dupliquer les factures, l'incident ou les arrivées déjà créés. Un paquet en échec arrête la démo.
- **Paquets livrés :**
  - mail room (`MailRoomDemoPack`, ordre 10) ; le profil `demo-mailroom` n'active que lui (§113) ;
  - onboarding collaborateur (`OnboardingDemoPack`, ordre 20) : connecteurs sur les faux SIRH, IAM et ITSM de
    `DemoFakeApis` (D-DEMO-FAKE-APIS, serveur HTTP du JDK sur la boucle locale, corps borné à 64 Kio et journal des
    requêtes plafonné à 256, D-DEMO-FAKE-BOUNDS ; port `app.demo.fake-apis.port`, 18090
    par défaut, fixe pour que les connecteurs installés restent valables au redémarrage) ; trois arrivées semées par le
    vrai processus (provisionnée, en attente du manager, en attente de l'IT). Le paquet attend que ses processus
    atteignent la tâche attendue (délai de 120 s) : en démo réelle, l'exécuteur asynchrone de Flowable mène les jobs ;
    quand cet exécuteur est coupé (tests), le paquet les exécute lui-même et relance aussitôt un job en attente de relance ;
  - « états » (`StatesDemoPack`, ordre 40) : objectifs SLA (FACTURE 72 h, COURRIER 24 h) ; onze factures sur quatre
    semaines, menées par les cas d'usage puis antidatées par `DossierRepository` (D-DEMO-BACKDATE) : traitées dans le
    délai, en retard, ouvertes dans le délai et au SLA dépassé ; une arrivée « Nadia Claes » dont l'appel au SIRH tombe
    sur une coupure (adresse en `.invalid`) et finit en incident rejouable ; un brouillon MCP de la table
    `routageCourrier` (une règle « imprimerie » de plus), en attente de publication.
- **Langue** (D-DEMO-LOCALE, D-DEMO-LOCALE-FILES) : `app.demo.locale` (`APP_DEMO_LOCALE`), `fr` ou `en`, une langue
  par démarrage. `DemoExample` lit un exemple dans cette langue : en anglais, la copie JSON traduite `en/<chemin>` si
  elle existe, et les BPMN et DMN dont les attributs `name` et `label` et les éléments `description` passent par
  `en/names.json` (texte brut, échappé pour le XML) ; le `name` d'un élément qui le lit comme un code (message, signal,
  sortie ou donnée d'entrée DMN, élément `flowable:…`) n'est jamais traduit ; les textes écrits dans les paquets ont leurs deux langues. `DemoTranslationsTest` (suite normale)
  garde les copies alignées sur le français : mêmes clés, mêmes codes, mêmes expressions `${…}`, et une traduction
  pour chaque nom des BPMN et DMN, et aucune pour un code.
- **Compte de démo** (D-DEMO-MEMBERS) : `DemoGroupMembership` ajoute, à sa connexion, le compte `demo` à tous les
  groupes (après l'avoir inscrit dans l'annuaire), pour que ses tâches de groupe s'affichent.
- **Captures du site** (D-DEMO-CAPTURE) : `frontend/playwright.capture.config.ts` et `frontend/capture/`
  (`npm run capture`, `CAPTURE_LANG=fr|en`) pilotent une démo démarrée par `scripts/demo.sh` : connexion Keycloak
  mémorisée, puis 14 screenshots (S1 à S15 sans S13) dans `frontend/capture/out/<langue>/`, non versionnés. Procédure :
  [GETTING-STARTED](../guides/GETTING-STARTED.md), « Captures du site ».
- **Capsule vidéo « Digital Mail Room »** (§128, D-VIDEO-MAIL, D-VIDEO-DEADLINE) : profil `demo-video-mailroom`. La
  mail room s'installe sans ses trois courriers d'exemple ; `VideoMailRoomDemoPack` (ordre 30) crée la boîte IMAP de
  l'exemple pointée sur le GreenMail local (`localhost:3143`, sans chiffrement : D-IMAP-LOCAL-LOOPBACK, seulement si `APP_ENVIRONMENT=local`, TODO §132), inscrit l'agent
  IA de la capsule (`app.demo.video.agent-subject`, défaut `agent-ia-tri`) dans l'annuaire et la file de tri (COURRIER),
  et fait arriver deux factures du fournisseur connu dont l'échéance tombe dans 3 jours et avant-hier : le vrai job des
  échéances envoie le rappel et escalade la seconde vers DIRECTION_FINANCIERE. Les e-mails du tournage partent en SMTP
  vers GreenMail (`scripts/video/send_mail.py`) et suivent le vrai chemin ; ceux que Myrmacta envoie vont à Mailpit.
  L'agent IA (D-VIDEO-AGENT, `scripts/video/agent.py`) relie un modèle local (Ollama, `gemma4:12b`) au serveur MCP M2M
  avec un jeton de développement (HS256, `M2M_JWT_SECRET` ; sujet de l'agent, rôle `API_SERVICE`, tenant) et cinq outils
  seulement (`list_my_tasks`, `get_mail_thread`, `search_dossiers`, `attach_mail_to_dossier`, `complete_task`) ; un même
  appel rejoué plus de deux fois n'est pas refait. Son journal (lignes JSON) s'affiche dans
  `frontend/capture/panel/agent-panel.html`.
  Tournage (D-VIDEO-PIPELINE, D-VIDEO-TTS) : `scripts/video.sh capsule` enchaîne la voix off (`scripts/video/voice.py`,
  edge-tts : une phrase à la fois, durées mesurées par ffprobe, repères de sous-titres), le tournage
  (`frontend/playwright.film.config.ts`, `frontend/capture/film/` : un test et une vidéo par chapitre ; le metteur en
  scène tient chaque plan le temps de la voix, note les attentes à couper et les passages à accélérer, pose le bandeau
  « Sous le capot ») et le montage (`scripts/video/assemble.py`, ffmpeg : H.264 et AAC, chapitres, sous-titres en piste
  et en `.vtt`/`.srt`). Texte de la capsule : `scripts/video/capsules/l1-mailroom.json` ; cartons :
  `frontend/capture/panel/card.html`. La scène propose aussi le brouillon de la table de routage (règle « imprimerie »,
  DMN 1.3) que montre la conclusion.
  Commandes : `scripts/video.sh build | mail-servers | start [capsule] | mail <scénario> | capsule [capsule] | shorts | reset` ;
  capsule `l1-mailroom` par défaut. Sorties par capsule : `frontend/capture/out/film/<capsule>/<langue>/` (§136).
- **Capsule vidéo L2 « onboarding »** (§136) : profil `demo-video-onboarding`. `OnboardingDemoPack` installe l'exemple
  sans arrivée (D-VIDEO-OFFSCREEN-PREP) ; le paquet est installé dès que le processus est déployé. Les faux SIRH, IAM et
  ITSM répondent en erreur sur commande (D-DEMO-FAKE-FAULTS) : `POST /_demo/faults` avec
  `{"step":"sirh|iam|groups|itsm","status":400-599,"times":1-10}` arme une panne, `DELETE /_demo/faults` les désarme ;
  les compensations ne sont jamais en panne et la route n'entre pas dans le journal des requêtes. Une requête avec un
  en-tête `Origin` (page web) reçoit 403 ; un `POST` sans `Content-Type: application/json`, 415.
  Tournage (D-VIDEO-PIP) : `scripts/video.sh start l2-onboarding` puis `capsule l2-onboarding`. Texte :
  `scripts/video/capsules/l2-onboarding.json` (huit chapitres en deux parties, carton de partie) ; tournage :
  `frontend/capture/film/l2-onboarding.film.ts`. La partie 1 est jouée dans l'interface ; le metteur en scène pose le
  diagramme de l'instance (`BpmnViewer`) en vignette, réduit dans le coin inférieur droit, nœuds parcourus et en cours
  remplis. Les arrivées de la partie 2 sont encodées et approuvées par l'API après la commande de panne, hors champ.
- **Teaser du site, cartons** (§148, D-VIDEO-REMOTION, en cours) : `scripts/video.sh cards` rend les cinq cartons du
  teaser `t00-teaser` (ouverture, punchlines « Myrmacta flow / decide / sign », fin) avec Remotion
  (`scripts/video/remotion`, versions exactes, installé par `npm ci` au premier rendu) et le Chromium headless de
  Playwright. Textes et durées : `scripts/video/capsules/t00-teaser.json` ; `scripts/video/cards.py` refuse un texte
  absent d'une langue ou un carton trop court pour être lu. Sortie : `frontend/capture/out/film/t00-teaser/<langue>/cards/`.
  Pas de démo à lancer.
- **Teaser du site, montage** (§148, D-VIDEO-TEASER, en cours) : `scripts/video.sh teaser` rend les cartons, puis
  monte la suite de `t00-teaser.json` (`"sequence"`) : cartons et coupes prises dans les plans des capsules déjà
  tournées dans la langue (`<capsule>/<langue>/clips/`). Une coupe désigne des repères de sous-titres de son plan
  (`"cues"`) et remplace leur texte par le sien, au même moment ; `"from"` écarte le début du plan (carton de chapitre
  d'une capsule longue). `scripts/video/teaser.py` refuse un plan absent (avec la commande qui le tourne), un texte
  illisible dans le temps de son repère et un teaser de plus de 90 s ; il ramène cartons et plans en `yuv420p` échelle
  limitée. Sortie : `t00-teaser-<langue>.mp4`, muet, sous-titres incrustés, avec `.vtt` et `.srt`. Le thème sign
  prend ses coupes dans C13 (envoi, signature chez Yousign, retour au dossier) : environ 84 s au total. Un texte minuté
  sur son propre repère y tient malgré l'arrondi à la milliseconde de `voice.json`. Chaque texte à l'écran est un fait
  vérifié (§148) ; une phrase sans preuve est retirée :

  | Où | Texte (FR) | Preuve |
  |---|---|---|
  | Ouverture | Vos flux métier, du courrier à la signature. | L1 (courrier entrant), C13 (signature) ; specs 49 et 30 |
  | flow, accroche | Décrivez le parcours, Myrmacta l'orchestre. | C2 `parcours` ; spec 44 (parcours compilé en BPMN) |
  | flow, C2 `parcours` | Le parcours devient un processus BPMN, prêt à relire. | C2, filmé ; spec 44 |
  | flow, C11 `groupes` | Chaque tâche va à l'équipe qui doit la traiter. | C11, filmé |
  | flow, L2 `provisioning` | Le processus pilote vos applications : SIRH, puis IAM. | L2, filmé ; spec 06 |
  | flow, C8 `rejeu` | Une panne ? Un clic rejoue l'étape, le dossier reprend. | C8, filmé |
  | decide, accroche | Les règles changent, pas le code. | C2 `dmn` et C10 (nouvelle version de table, aucun code) ; specs 25 et 28 |
  | decide, C2 `dmn` | Une nouvelle version de la règle se teste sur un cas. Erreur ? Un clic restaure la précédente. | C2, filmé ; spec 28 |
  | decide, C10 | Un agent IA propose une règle par MCP… une personne la relit et la publie. | C10, filmé ; spec 46 |
  | sign, accroche | Signé, et le dossier avance. | C13 `retour` : workflow « Signée », processus terminé après le webhook ; spec 30 |
  | sign, C13 `envoi` | Le document part en signature électronique chez Yousign. | C13, filmé ; demande active lue dans l'API du bac à sable |
  | sign, C13 `signature` | Signé en ligne, sans compte Myrmacta. | C13 : lien du portail, page Yousign, aucune session Myrmacta ; spec 30 |
  | sign, C13 `retour` | Le PDF signé et sa preuve rejoignent le dossier. | C13 : éléments « Document signé » et « Preuve de signature » |
  | Fin | Des flux métier configurés, pas développés. Conçus par l'intégrateur, ajustés par le métier. | spec 31 (D-POSITIONING = C, `scriptTask` écarté) ; C9, L2 |
  | Fin | Avec une IA qui peut tourner sur vos postes. | L1 (modèle local, D-VIDEO-AGENT), C6 ; spec 48 |

  Les textes anglais sont leur traduction, dans `t00-teaser.json`.
- **Capsules courtes du site** (§140, D-VIDEO-SHORT) : scène = démo complète (`scripts/video.sh start cNN-…`, profil
  `demo`). Une capsule `"format": "short"` n'a pas de voix. `voice.py` minute ses sous-titres à la lecture et écrit le
  même `voice.json`. `assemble.py` sort un MP4 sans piste audio, sans chapitres, avec les sous-titres incrustés (libass).
  Tournage : `frontend/capture/film/cNN-*.film.ts`, avec les aides de `short.ts` : carton d'ouverture avec le bénéfice,
  carte « Sous le capot » tenue 4,5 s, toutes deux avec le logo. `scripts/video.sh shorts` enchaîne les capsules
  courtes dans l'ordre. Livrées :
  - C1 `c01-dossier` : création, puis suivi d'une arrivée en cours ;
  - C2 `c02-flux` : parcours compilé en BPMN, palette de l'éditeur BPMN, table DMN `delaiTraitement` testée puis
    restaurée ;
  - C3 `c03-question` : schéma de question avec son aperçu, réponse « à corriger » du manager ;
  - C4 `c04-courrier` : modèle de document créé, aperçu PDF, activation puis nouvelle version ; tourné avec Edge
    (lecteur PDF) ;
  - C7 `c07-delais` : rapport SLA, réglage des alertes de franchissement et de l'export BI ;
  - C8 `c08-panne` : incident SIRH du paquet « états », adresse corrigée sur la fiche, rejeu jusqu'au provisioning ;
  - C9 `c09-connecteurs` : formulaires de plusieurs types de connecteurs, instance suspendue puis réactivée ;
  - C10 `c10-brouillons` : brouillon MCP de la table de routage relu, publié, puis visible dans la table en ligne ;
  - C11 `c11-equipes` : groupe créé avec son membre, puis « Mes tâches » sur mobile. Un plan `"device": "mobile"` est
    filmé à la taille d'un téléphone et centré sur un fond sombre au montage ;
  - C12 `c12-promotion` : export de la configuration, paquet avancé hors champ par `scripts/video/recette_bundle.py`,
    puis import (plan à blanc, application).
- **Scène signature et capsule C13** (§148, D-VIDEO-SIGN, D-VIDEO-SIGN-WEBHOOK) : profil `demo-video-signature`, lancé
  par `scripts/video.sh start c13-…`. `SignatureDemoPack` installe `exemples/convention-fournisseur`
  (`APP_DEMO_SIGNATURE_DIR`) par les vrais cas d'usage : type, configuration, modèle de la convention (actif, avec
  l'ancre de signature Yousign), processus ; puis un dossier d'exemple ouvert, dont le processus attend la relecture.
  Signataire externe : la scène active le portail (liens vers Mailpit). Fournisseur (`VIDEO_SIGNATURE_PROVIDER`, passé
  en `APP_SIGNATURE_PROVIDER` : la valeur de `.env`, souvent `none`, ne s'applique pas à la scène) : `yousign` par
  défaut, sur le bac à sable, connecteur `signature` créé depuis `YOUSIGN_SANDBOX_API_KEY` et `YOUSIGN_WEBHOOK_SECRET`
  (`.env`) ; `stub` pour répéter sans Yousign. Le bac à sable refuse tout signataire hors de l'organisation du compte :
  `YOUSIGN_SANDBOX_SIGNER_EMAIL` remplace l'adresse de l'exemple. Sans ces trois valeurs, la scène refuse de démarrer
  et les nomme. Le libellé d'un signataire (`flowable:signer name`) se traduit en anglais par `en/names.json`.
  - Capsule C13 `c13-signature` (`frontend/capture/film/c13-signature.film.ts`) : relecture validée, demande envoyée
    chez Yousign ; invitation dans Mailpit ; le portail redirige vers la page Yousign, le fournisseur signe (lecture du
    document hors champ) ; retour au dossier avec le PDF signé, la preuve et le statut « Signée ». Yousign ne joint pas
    le poste : `scripts/video/sign_webhook.py` retrouve chez Yousign la demande de la prise par son `external_id`
    (l'identifiant Myrmacta de la demande), lit son état réel, refuse si elle n'est pas signée, puis poste
    `signature_request.done` signé HMAC (`X-Yousign-Signature-256`) au point d'entrée du connecteur. La suite est
    celle du produit (téléchargement du PDF signé et de la preuve, reprise du processus). Un refus 401 ou 403 dit de
    relancer la scène après `reset` : le connecteur garde le secret de son installation.
  - À l'écran seulement, l'adresse réelle du signataire et le nom du titulaire du compte Yousign
    (`YOUSIGN_SANDBOX_ACCOUNT_NAME`, obligatoire) sont remplacés par ceux de l'exemple (`maskPersonalData`,
    `director.ts`) : texte, attributs et valeur affichée des champs ; l'état des applications n'est pas touché et le
    tournage ne soumet aucun champ masqué. Sans ces valeurs, le tournage s'arrête. Avant de ranger un plan masqué,
    `assertMasked` vérifie que ni l'adresse ni le nom ne sont à l'écran.
  - Le lien de signature Yousign est à usage unique : la version anglaise change la langue par le menu de la page.
  - Tests : `SignatureDemoPackIT` (stub : relecture, attente, retour `SIGNED`, statut « Signée » ; EN ; connecteur
    Yousign et signataire du bac à sable ; refus sans clés ou sans signataire), `DemoTranslationsTest`,
    `DemoExampleTest`, `scripts/video/test_sign_webhook.py`.
- **Scène riverain** (§143, D-VIDEO-RIVERAIN-SCENE) : profil `demo-video-riverain`, lancé par `scripts/video.sh start
  c05-…`. `RiverainDemoPack` installe `exemples/autorisation-riverain` (`APP_DEMO_RIVERAIN_DIR`) par les vrais cas
  d'usage : type et types de pièces, questionnaires, configuration, modèle de décision et gabarit activés, puis une
  variante du processus, traduite comme le reste : `app.demo.riverain.variant` (`APP_DEMO_RIVERAIN_VARIANT`) vaut
  `portal` (défaut, C5 et S13) ou `preverification` (C6), et `scripts/video.sh start` choisit d'après la capsule. La scène active le portail (`APP_PORTAL_ENABLED`, liens vers Mailpit) et la
  pré-vérification IA par le modèle local d'Ollama (`APP_PRECHECK_MODEL`, défaut `gemma4:12b`). L'exemple a sa variante
  anglaise (`en/`), y compris les consignes (`<documentation>`) des BPMN. Tests : `RiverainDemoPackIT` (FR et EN, variante de C6 en EN),
  `DemoTranslationsTest`, `DemoExampleTest`. Capsule C5 `c05-portail` : demande d'informations, lien dans Mailpit,
  réponse sur le portail mobile sans session, retour sur la fiche ; son tournage produit aussi le screenshot S13.
  Capsule C6 `c06-preverification` (scène `start c06-preverification`) : trois cas du jeu d'évaluation
  (conforme, autre titulaire, consigne injectée) pré-vérifiés par le modèle local ; le tournage échoue si l'écart des
  deux derniers n'est pas signalé. La scène fixe `APP_PRECHECK_TIMEOUT_SECONDS=600` et
  `APP_PRECHECK_REASONING_EFFORT=none`.
- **Screenshots** (§127, §140) : S1 à S15 sans S13 (issue #101). S3 pose l'éditeur BPMN en vignette sur le concepteur de
  parcours. S5 (`capture/screenshots-pdf.capture.ts`, Edge) montre le modèle de lettre `accuse-facture` du paquet
  « états » à côté de son aperçu PDF.
- **Code :** sous `src/embedded` seulement, donc absent du jar de production (`scripts/check-no-embedded-db-in-jar.sh`
  refuse `infrastructure/demo/`).
- **Commandes :** `scripts/demo.sh build | start | reset`.
- **Tests :** `DemoSeederTest` (ordre, paquet déjà installé, échec), `DemoSeederIT` (profil `demo` sur base vide, puis
  redémarrage sans réinstallation), `MailRoomDemoSeederIT` (contenu du paquet mail room), `DemoFakeApisTest` et `OnboardingDemoPackIT` (paquet onboarding), `StatesDemoPackIT` (paquet « états »), `DemoExampleTest` et `DemoLocaleIT` (démo en anglais), `DemoGroupMembershipTest`,
  `VideoMailRoomDemoPackIT` (scène de la capsule : pas de courriers d'exemple, boîte IMAP relevée par le vrai connecteur
  sur un GreenMail, agent dans la file de tri, rappel et escalade des factures semées),
  `VideoOnboardingDemoPackIT` (scène de la capsule L2 : exemple sans arrivée, IAM en panne puis « Réessayer », ITSM en
  panne puis « Abandonner » avec la compensation IAM puis SIRH).

## Pourquoi pas Supabase / un PostgreSQL managé

Supabase est PostgreSQL + services (Auth, PostgREST, Realtime, Storage) ; seule la base serait utile et
Myrmacta garde Keycloak (BFF), un domaine Java hexagonal et un stockage S3 abstrait. Pour la CI, une base
distante partagée n'est ni hermétique ni parallélisable, et l'absence de superuser / le pooler
(`SET search_path` par connexion) s'écartent du modèle réel de production (rôle et schéma par tenant).

## Nettoyage des orphelins au démarrage (TODO §160)

Une JVM de test tuée de force (timeout PIT, `kill -9`, `TerminateProcess`) n'exécute pas le shutdown hook de zonky.
Le postmaster survit, déjà fils du pid 1 **dès son démarrage** (`pg_ctl` le détache), avec son répertoire
`{java.io.tmpdir}/epg` + chiffres et les binaires sous `{java.io.tmpdir}/embedded-pg`.

`EmbeddedPostgresSupport` repère ces processus **avant** de démarrer l'instance partagée de la JVM
([§160](../decisions/160-nettoyage-des-postgresql-embarques-orphelins.md), D-EMBEDDED-PG-ORPHAN) :

- la ligne de commande doit viser `embedded-pg` ou `epg` + chiffres **sous le dossier temporaire** ;
- la JVM propriétaire est tenue pour vivante si le parent immédiat l'est et n'est pas le pid 1, ou si `epg-lock` est tenu ;
- une ligne de commande vide n'est jamais sélectionnée ;
- l'arrêt est doux (`destroy`), puis forcé après quelques secondes ;
- seul un répertoire de données enfant direct du temporaire, sans lien symbolique, est ensuite supprimé.

Limite connue : si le système n'expose pas la ligne de commande (`ProcessHandle` vide, fréquent sous Windows sans droit),
aucun processus n'est tué. Les JVM esclaves de PIT peuvent alors partager un seul PostgreSQL externe
(`MYRMACTA_TEST_PG_URL`, voir GETTING-STARTED) au lieu d'en démarrer un chacune.

## Nettoyage en fin de mesure PIT (TODO §161)

`scripts/mutation.sh` (arguments transmis à Maven) lance la mesure, puis `EmbeddedPostgresReaper`
([§161](../decisions/161-nettoyage-en-fin-de-mesure-pit.md), D-EMBEDDED-PG-REAP-END), même si PIT échoue. Sous Windows,
les lignes de commande viennent de CIM : la limite ci-dessus ne vaut pas pour ce nettoyage. Il affiche le nombre de
processus arrêtés et restants, et échoue s'il en reste. Un `./mvnw … pitest:mutationCoverage` lancé sans le script ne
nettoie qu'au démarrage. Tests : `EmbeddedPostgresReaperTest`.

## Limites assumées

- Le mode embarqué écoute 127.0.0.1 en authentification `trust` (zonky) : démos/QA sur machine ou
  conteneur non partagé uniquement, jamais en production.
- Un seul tenant (`tenant_dev`) en mode embarqué.
- Changer la version majeure des binaires exige une migration des données (`pg_dump`/restauration) :
  le lanceur refuse un cluster d'une autre version.
- Un PostgreSQL embarqué dont la JVM a été tuée reste en mémoire jusqu'au prochain démarrage de
  `EmbeddedPostgresSupport` sur la même machine, et seulement s'il est identifiable (TODO §160).
