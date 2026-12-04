# Flavor manifest (`flavor.yaml`)

A flavor is a self-contained, versioned, replayable business solution built on Myrmacta: business spec, full
configuration, demo data and recipe scenario, and the list of manual steps. Integrators start from it; it must be a
usable MVP in its domain.

## Layout of `flavors/<id>/`
- `flavor.yaml`: the manifest below.
- `SPEC.md`: the business spec every artifact derives from, with traceability rule -> artifact.
- `bundle/`: configuration in the promotion bundle format (same directories as `export_configuration`: `dossier-types/`,
  `bpmn/`, `dmn/`, `connectors/`, `document-templates/`, `notification-templates/`, `user-groups/`, `deadlines/`,
  `calendar/`, `parcours/`, `workflow-configs/`, `task-question-schemas/`, `reply-workflows/`). Never contains a secret.
- `demo/`: sample dossiers and a reproducible recipe scenario.
- `i18n/`: translations. `README.md`: for humans.

## Manifest fields
```yaml
id: digital-mail-room            # kebab-case, unique
name: Digital Mail Room
version: 0.1.0                   # semantic version of the flavor
maturity: mvp                    # mvp | example (an mvp passes its recipe end to end)
sector: public-administration
languages: [fr, en]
requires:
  myrmacta: ">=0.1.0"
  flavors:                       # other flavors this one builds on: id + version range
    - {id: ebox-sending, version: ">=0.1.0"}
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
- Dependencies between flavors are declared, never copied. A key present in two flavors is a conflict.
- Bump `version` on any change to `bundle/`.
- Validate the bundle with `import_configuration` in dry-run mode before releasing.
