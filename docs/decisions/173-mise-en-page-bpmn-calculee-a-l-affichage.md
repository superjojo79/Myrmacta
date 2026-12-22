# §173 — Mise en page BPMN calculée à l'affichage

> **Statut :** clos · point de premier niveau · [registre](README.md)

**Constat (2026-12-22).** Un BPMN sans coordonnées de dessin (BPMN DI), comme ceux des flavors publiques, se déploie et
s'exécute, mais bpmn-js refuse de l'afficher (« no diagram to display ») : aperçu avant dépôt, éditeur et vue d'un dossier
restaient vides.

**Décision.** L'interface calcule la mise en page à l'affichage (`bpmn-auto-layout`, MIT) quand le XML n'a aucune forme
dessinée. Seuls le dessin et ses espaces de noms sont ajoutés, le processus n'est pas réécrit. Un XML déjà dessiné reste
intact. Écarté : ajouter des coordonnées aux fichiers des flavors, qui laisserait sans schéma les BPMN écrits par les
intégrateurs ou les agents.

**Conséquences.** L'éditeur BPMN, à l'enregistrement ou au déploiement, écrit le dessin calculé dans le fichier. La mise
en page automatique ne dessine que le premier participant d'une collaboration.
