# onboarding-collaborateur

Flavor Myrmacta (MVP) : arrivée d'un collaborateur. RH encodent, le manager valide, le SIRH crée la fiche, l'IAM le compte, l'IT valide les accès
sensibles, l'ITSM reçoit la demande de poste. Erreur technique : réessayer ou abandonner avec compensation.

Contenu : `SPEC.md` (spec), `TRACABILITE.md`, `bundle/` (un fichier par artefact), `i18n/en/`, `demo/` (recette et données), `flavor.yaml`.
Installation : fournir les paramètres de `prerequisites.environment-parameters`, importer `bundle/` (deux fois si BPMN BLOCKED), puis dérouler `manual-steps`.
Les trois applications sont fictives : chemins et corps de requête du BPMN à confirmer.
