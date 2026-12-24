import type { ParcoursDefinition } from '@/api/parcours'

export const DOSSIER_STATUSES = ['DRAFT', 'OUVERT', 'EN_COURS', 'SUSPENDU', 'CLOTURE', 'ARCHIVE']

export function blankDefinition(): ParcoursDefinition {
  return {
    statuses: [
      { code: 'OUVERT', label: 'Ouvert', initial: true, outcome: 'NONE' },
      { code: 'TERMINE', label: 'Terminé', initial: false, outcome: 'COMPLETED' },
    ],
    allowedDossierStatuses: ['OUVERT', 'EN_COURS'],
    onStartDossierStatus: null,
    steps: [],
    dossierTypeCode: null,
    closeDossierOnEnd: true,
  }
}

/** La définition telle qu'envoyée au serveur : sans paramètre vide ni branche hors d'une décision. */
export function cleanedDefinition(definition: ParcoursDefinition): ParcoursDefinition {
  return {
    ...definition,
    dossierTypeCode: definition.dossierTypeCode || null,
    steps: definition.steps.map((s) => ({
      ...s,
      label: s.label?.trim() || null,
      params: Object.fromEntries(Object.entries(s.params).filter(([, v]) => v !== undefined && String(v).trim() !== '')),
      next: s.next || null,
      defaultNext: s.defaultNext || null,
      branches: s.kind === 'DECISION' ? s.branches : [],
    })),
  }
}
