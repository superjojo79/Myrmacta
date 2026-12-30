import type { ConfigField, ConnectorDefinition } from '@/api/admin'

export type FormValue = string | number | boolean
export type FormValues = Record<string, FormValue>

export function schemaOf(
  definitions: ConnectorDefinition[],
  connectorType: string | undefined,
): ConfigField[] {
  if (!connectorType) {
    return []
  }
  const definition = definitions.find((item) => item.type === connectorType)
  return definition?.configSchema ?? []
}

export function defaultsFromSchema(schema: ConfigField[]): FormValues {
  const values: FormValues = {}
  for (const field of schema) {
    values[field.name] = defaultForField(field)
  }
  return values
}

function defaultForField(field: ConfigField): FormValue {
  if (field.type === 'BOOLEAN') {
    return field.defaultValue === 'true' || field.defaultValue === '1'
  }
  if (field.defaultValue != null && field.defaultValue !== '') {
    if (field.type === 'INTEGER') {
      const parsed = Number(field.defaultValue)
      return Number.isFinite(parsed) ? parsed : ''
    }
    return field.defaultValue
  }
  if (field.type === 'SELECT' && field.required && field.options?.[0]) {
    return field.options[0]
  }
  return ''
}

/** TODO §198 (D-CONN-JSON-ADMIN-OBJECTS) : un champ structuré (`JSON`) est saisi comme texte mais envoyé comme objet JSON. */
export function parseJsonObject(text: string): Record<string, unknown> | null {
  const trimmed = text.trim()
  if (trimmed === '') {
    return null
  }
  try {
    const parsed: unknown = JSON.parse(trimmed)
    if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) {
      return null
    }
    return parsed as Record<string, unknown>
  } catch {
    return null
  }
}

export function isJsonFieldInvalid(field: ConfigField, raw: FormValue | undefined): boolean {
  if (field.type !== 'JSON') {
    return false
  }
  const text = raw == null ? '' : String(raw).trim()
  return text !== '' && parseJsonObject(text) === null
}

/** Noms des champs `JSON` dont la saisie non vide n'est pas un objet JSON valide. */
export function invalidJsonFields(schema: ConfigField[], values: FormValues): string[] {
  return schema
    .filter((field) => isJsonFieldInvalid(field, values[field.name]))
    .map((field) => field.name)
}

/**
 * Reconstruit les valeurs du formulaire depuis la configuration enregistrée d'un connecteur
 * (réouverture) : les objets `JSON` sont réaffichés en texte indenté et redeviennent les mêmes
 * objets à l'enregistrement. Les secrets masqués (`********`) restent tels quels, le serveur les
 * conserve à la mise à jour.
 */
export function formValuesFromConfig(
  schema: ConfigField[],
  config: Record<string, unknown> | null | undefined,
): FormValues {
  const values: FormValues = {}
  for (const field of schema) {
    const raw = config?.[field.name]
    if (raw === undefined || raw === null) {
      values[field.name] = defaultForField(field)
      continue
    }
    if (field.type === 'BOOLEAN') {
      values[field.name] = raw === true || raw === 'true' || raw === '1'
      continue
    }
    if (field.type === 'INTEGER') {
      const parsed = typeof raw === 'number' ? raw : Number(raw)
      values[field.name] = Number.isFinite(parsed) ? parsed : defaultForField(field)
      continue
    }
    if (field.type === 'JSON') {
      values[field.name] =
        typeof raw === 'string'
          ? raw
          : typeof raw === 'object' && !Array.isArray(raw)
            ? JSON.stringify(raw, null, 2)
            : String(raw)
      continue
    }
    values[field.name] = String(raw)
  }
  return values
}

function isSecretField(field: ConfigField): boolean {
  return field.type === 'PASSWORD' || field.type === 'SECRET_TEXTAREA'
}

/**
 * TODO §198 (D-CONN-EDIT-REOPEN) : à la création, un champ facultatif vide est omis ; en édition,
 * il est envoyé à `null` pour que la fusion serveur retire la clé (hors secrets, dont le masque ou
 * le vide conservent la valeur existante côté serveur).
 */
export function configFromFormValues(
  schema: ConfigField[],
  values: FormValues,
  editing = false,
): Record<string, unknown> {
  const config: Record<string, unknown> = {}
  for (const field of schema) {
    const raw = values[field.name]
    if (field.type === 'BOOLEAN') {
      config[field.name] = Boolean(raw)
      continue
    }
    if (field.type === 'INTEGER') {
      if (raw === '' || raw === undefined || raw === null) {
        if (editing && !field.required) {
          config[field.name] = null
        }
        continue
      }
      const parsed = typeof raw === 'number' ? raw : Number(raw)
      if (!Number.isFinite(parsed)) {
        continue
      }
      config[field.name] = parsed
      continue
    }
    if (field.type === 'JSON') {
      const text = raw == null ? '' : String(raw).trim()
      if (text === '') {
        if (editing && !field.required) {
          config[field.name] = null
        }
        // Champ requis vide : le navigateur l'empêche avant l'envoi ; on n'envoie jamais une chaîne.
        continue
      }
      const parsed = parseJsonObject(text)
      if (parsed === null) {
        throw new Error(`${field.name} must be a JSON object`)
      }
      config[field.name] = parsed
      continue
    }
    const text = raw == null ? '' : String(raw)
    if (!field.required && text === '') {
      if (editing && !isSecretField(field)) {
        config[field.name] = null
      }
      continue
    }
    config[field.name] = text
  }
  return config
}

export type ConnectorIngress = {
  kind: 'webhook' | 'callback'
  method: 'POST'
  url: string
}

const INGRESS_BY_TYPE: Record<string, { kind: ConnectorIngress['kind']; path: string }> = {
  'http-rest': { kind: 'webhook', path: '/api/webhooks' },
  'flowable-callback': { kind: 'callback', path: '/api/callbacks' },
}

/** TODO §112 : une instance « service seul » (`webhookEnabled` faux) n'a pas d'URL d'entrée — le serveur répond 404. */
function webhookDisabled(config: Record<string, unknown> | undefined): boolean {
  const value = config?.webhookEnabled
  return value === false || (typeof value === 'string' && value.trim().toLowerCase() === 'false')
}

export function ingressUrlFor(
  connector: { id: string; connectorType: string; config?: Record<string, unknown> },
  origin: string,
  apiBase = '',
): ConnectorIngress | null {
  const mapping = INGRESS_BY_TYPE[connector.connectorType]
  if (!mapping || !connector.id) {
    return null
  }
  if (mapping.kind === 'webhook' && webhookDisabled(connector.config)) {
    return null
  }
  const originClean = origin.replace(/\/$/, '')
  const base = apiBase.replace(/\/$/, '')
  return {
    kind: mapping.kind,
    method: 'POST',
    url: `${originClean}${base}${mapping.path}/${connector.id}`,
  }
}
