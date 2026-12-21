# Flavor manifest (`flavor.yaml`)

A flavor is a self-contained, versioned, replayable business solution built on Myrmacta: business spec, full
configuration, demo data and recipe scenario, and the list of manual steps. Integrators start from it; it must be a
usable MVP in its domain.

## Layout of `flavors/<id>/`
- `flavor.yaml`: the manifest below.
- `SPEC.md`: the business spec every artifact derives from (input, not edited when producing the flavor).
- `bundle/`: configuration in the promotion bundle format (same directories as `export_configuration`: `dossier-types/`,
  `bpmn/`, `dmn/`, `connectors/`, `document-templates/`, `notification-templates/`, `user-groups/`, `deadlines/`,
  `calendar/`, `parcours/`, `workflow-configs/`, `task-question-schemas/`, `reply-workflows/`). Never contains a secret.
- `demo/`: sample dossiers and a reproducible recipe scenario.
- `i18n/<language>/`: copy of `bundle/` with translated labels, same keys. `TRACABILITE.md`: rule -> artifact. `README.md`, `CHANGELOG.md`: for humans.

## Manifest fields
```yaml
id: digital-mail-room            # kebab-case, unique
name: Digital Mail Room
version: 0.1.0                   # semantic version of the flavor
bundle-format: 3                 # formatVersion of the bundle files (what export_configuration writes)
maturity: mvp                    # mvp | example (an mvp passes its recipe end to end)
sector: public-administration
languages: [fr, en]
requires:
  myrmacta: ">=0.1.0"
  flavors:                       # other flavors this one builds on: id + version range
    - {id: ebox-sending, version: ">=0.1.0"}
  overlays:                      # signed overlays the instance must have installed (bundle-format 5): id + range
    - {id: zip-reader, version: ">=1.2.0 <2.0.0"}
provides:                        # concepts delivered, by bundle directory
  dossier-types: [COURRIER]
  bpmn: [tri-courrier]
prerequisites:
  identity-groups: [COURRIER, COMPTABILITE]
  connectors:                    # instances needing a human-entered secret
    - {key: imap-courrier, type: imap-inbound, secrets: [password]}
  environment-parameters: [IMAP_HOST]
manual-steps:                    # what a bundle cannot carry
  - Create the identity-provider groups and add their members
  - Enter connector secrets in Admin > Connectors
  - Set ACLs, retention and SLA settings of the tenant
  - Publish the pending drafts
recipe: demo/recipe.md
```

## Rules
- Environment-specific values are `{{NAME}}` placeholders (connectors, groups, BPMN, DMN, templates; bundle format 3). A BPMN names a
  connector as `flowable:connectorInstanceId="{{connector:NAME}}"`; the import substitutes the instance of that name. List each
  parameter under `prerequisites.environment-parameters`.
- `manual-steps` is mandatory: one line per human gesture with its screen path. Never claim groups, ACLs, tenant settings or secrets are configured.
- A BPMN that references a connector or a template that the same import creates is BLOCKED on the first run: run the import twice.
- `requires.overlays` is only for a flavor that really calls an overlay (`call-overlay` block); range = one or two comparators (`>=`, `>`, `<=`, `<`, `=`) on `X.Y.Z`, no pre-release. The whole import is refused (409) when an overlay is missing or out of range: list the overlay under `manual-steps` (an administrator installs it), and set `bundle-format: 5`.
- Dependencies between flavors are declared, never copied. A key present in two flavors is a conflict.
- Bump `version` on any change to `bundle/`.
- Validate the bundle with `import_configuration` in dry-run mode before releasing.
