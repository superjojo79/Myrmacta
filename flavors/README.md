# Flavors

Une **flavor** est une solution métier de Myrmacta, autoportante, versionnée et rejouable : spec métier, configuration (bundle de promotion), jeu de recette,
étapes manuelles. Définition, manifeste et règles : [docs/specs/50-flavors-et-skills-de-conception.md](../docs/specs/50-flavors-et-skills-de-conception.md).

| Flavor | Maturité | Domaine |
|---|---|---|
| [notes-de-frais](notes-de-frais/README.md) | example | Finance : notes de frais, barème DMN, minuteurs ouvrables, e-mails FR/EN |
| [onboarding-collaborateur](onboarding-collaborateur/README.md) | example | RH : arrivée d'un collaborateur, orchestration SIRH, IAM, ITSM |

Produire une flavor : skill `myrmacta-flavor` du plugin `plugins/myrmacta-design/`. Contrôle : `FlavorBundleImportIT` importe le bundle de chaque flavor.
