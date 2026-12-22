import { beforeEach, describe, expect, it, vi } from 'vitest'

/**
 * Ces listes alimentent les choix des écrans : leurs valeurs sont celles que le serveur accepte. Le module est rechargé
 * dans chaque test : une constante évaluée au premier import échapperait au test de mutation (`--ignoreStatic`).
 */
describe('API value lists', () => {
  beforeEach(() => vi.resetModules())

  it('lists the relation types', async () => {
    const { RELATION_TYPES } = await import('./types')

    expect(RELATION_TYPES).toEqual(['PARENT_CHILD', 'SUBSEQUENT', 'LINKED', 'DUPLICATE', 'MERGED_INTO'])
  })

  it('lists the element types a user may add by hand', async () => {
    const { MANUAL_ELEMENT_TYPES } = await import('./types')

    expect(MANUAL_ELEMENT_TYPES).toEqual(['ATTACHMENT', 'INFORMATION', 'NOTE', 'LINK'])
  })

  it('lists the dossier statuses', async () => {
    const { DOSSIER_STATUSES } = await import('./types')

    expect(DOSSIER_STATUSES).toEqual(['DRAFT', 'OUVERT', 'EN_COURS', 'SUSPENDU', 'CLOTURE', 'ARCHIVE'])
  })
})
