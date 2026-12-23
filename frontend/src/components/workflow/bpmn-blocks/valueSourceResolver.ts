import axios from 'axios'
import { listAllDossierTypes } from '@/api/dossierTypes'
import { listAllWorkflowTypeConfigs, getWorkflowTypeConfig } from '@/api/workflows'
import { listAllPages } from '@/api/page'
import { listTaskQuestionSchemas } from '@/api/taskQuestionSchemas'
import { listUserGroupOptions } from '@/api/userGroups'
import type { ValueOption } from './types'

// Résout les sources de valeurs du catalogue (`valueSource`) en options {value,label}. Les sources
// réservées à l'administration, et les tables DMN (pas d'API REST de liste), passent par `/api/bpmn-building-blocks/references/{source}` (D-PALETTE-REFERENCES).
// `null` = source non listable (saisie libre : la vérification se fait au déploiement) ; un échec réseau
// renvoie aussi `null` sans lever (D-PALETTE-FALLBACK).

const SERVER_SOURCES = new Set(['documentTemplates', 'connectorInstances', 'notificationWebhooks', 'dmnTables', 'eboxSenders'])

interface ContractOperationRow {
  operationId: string
  method: string
  pathTemplate: string
  summary?: string | null
}

export interface ResolveContext {
  /** Clé du process ouvert dans l'éditeur (pour `workflowStatuses`). */
  processKey?: string | null
  /** Instance de connecteur choisie dans le même bloc (pour `connectorOperations`). */
  instanceId?: string | null
}

export async function resolveValueSource(source: string, context: ResolveContext = {}): Promise<ValueOption[] | null> {
  try {
    if (SERVER_SOURCES.has(source)) {
      const { data } = await axios.get<ValueOption[]>(`/api/bpmn-building-blocks/references/${source}`)
      return Array.isArray(data) ? data : null
    }
    switch (source) {
      case 'dossierTypes':
        return (await listAllDossierTypes()).map((t) => ({ value: t.code, label: t.label }))
      case 'workflowTypes':
        return (await listAllWorkflowTypeConfigs()).map((c) => ({ value: c.workflowKey, label: c.workflowKey }))
      case 'workflowStatuses': {
        if (!context.processKey) return null
        const config = await getWorkflowTypeConfig(context.processKey)
        return (config.statusDefinitions ?? []).map((s) => ({ value: s.code, label: s.label || s.code }))
      }
      case 'connectorOperations': {
        // TODO §158 (D-CONTRACT-EDITOR-PICKER) : opérations du contrat actif de l'instance choisie ; sans instance ou sans contrat, saisie libre.
        if (!context.instanceId || !/^[0-9a-fA-F-]{36}$/.test(context.instanceId)) return null
        const { data } = await axios.get<{ operations: ContractOperationRow[] }>(
          `/api/connectors/${context.instanceId}/contract`,
        )
        return data.operations.map((o) => ({
          value: o.operationId,
          label: `${o.operationId} — ${o.method} ${o.pathTemplate}${o.summary ? ` (${o.summary})` : ''}`,
        }))
      }
      case 'questionSchemas':
        return (await listAllPages((page, size) => listTaskQuestionSchemas({ page, size }))).map((s) => ({
          value: s.schemaKey,
          label: s.label || s.schemaKey,
        }))
      case 'userGroups':
        return (await listUserGroupOptions()).map((g) => ({ value: g.code, label: `${g.label} (${g.code})` }))
      case 'formKeys': {
        const schemas = await listAllPages((page, size) => listTaskQuestionSchemas({ page, size }))
        return [
          { value: 'dossier-fields', label: 'Champs du dossier' },
          { value: 'document-generation', label: 'Génération de document' },
          ...schemas.map((s) => ({ value: `user-question:${s.schemaKey}`, label: `Question : ${s.label || s.schemaKey}` })),
        ]
      }
      case 'dossierFields': {
        // Champs des types de dossier qui démarrent ce process ; aucun : saisie libre seule.
        if (!context.processKey) return null
        const fields = new Map<string, string>()
        for (const type of await listAllDossierTypes()) {
          if (type.workflowKey !== context.processKey) continue
          for (const field of type.fieldDefinitions) {
            if (field.type !== 'REPEATABLE_GROUP') fields.set(`dossierField:${field.name}`, `${field.label} (${field.name})`)
          }
        }
        return fields.size ? [...fields].map(([value, label]) => ({ value, label })) : null
      }
      default:
        // Source inconnue : saisie libre, existence vérifiée au déploiement.
        return null
    }
  } catch {
    return null
  }
}

// Cache de la session d'édition : les listes servent à chaque sélection d'élément. Les échecs (`null`) ne sont pas
// mémorisés (nouvel essai à la sélection suivante) ; vidé à l'ouverture de l'éditeur (setBlockCatalog).
const cache = new Map<string, Promise<ValueOption[] | null>>()
const resolved = new Map<string, ValueOption[]>()
const loadedAt = new Map<string, number>()
// Revue M7 : une ressource créée pendant la session (template, connecteur…) doit apparaître sans rouvrir l'éditeur.
const TTL_MS = 60_000

function cacheKey(source: string, context: ResolveContext): string {
  const scope =
    source === 'workflowStatuses' || source === 'dossierFields' ? (context.processKey ?? '') : source === 'connectorOperations' ? (context.instanceId ?? '') : ''
  return `${source}|${scope}`
}

export function resolveValueSourceCached(source: string, context: ResolveContext = {}): Promise<ValueOption[] | null> {
  const key = cacheKey(source, context)
  let pending = cache.get(key)
  if (pending && Date.now() - (loadedAt.get(key) ?? 0) > TTL_MS) {
    cache.delete(key)
    pending = undefined
  }
  if (!pending) {
    loadedAt.set(key, Date.now())
    pending = resolveValueSource(source, context).then((options) => {
      if (options === null) cache.delete(key)
      else resolved.set(key, options)
      return options
    })
    cache.set(key, pending)
  }
  return pending
}

/** Liste déjà résolue (synchrone) ou `undefined` : sert aux diagnostics du canevas, qui ne peuvent pas attendre. */
export function peekValueSource(source: string, context: ResolveContext = {}): ValueOption[] | undefined {
  return resolved.get(cacheKey(source, context))
}

export function resetValueSourceCache(): void {
  cache.clear()
  resolved.clear()
  loadedAt.clear()
}
