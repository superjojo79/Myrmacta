import { describe, expect, it } from 'vitest'
import { DOSSIER_STATUSES, MANUAL_ELEMENT_TYPES, RELATION_TYPES } from './types'

/** Ces listes alimentent les choix des écrans : leurs valeurs sont celles que le serveur accepte. */
describe('API value lists', () => {
  it('lists the relation types', () => {
    expect(RELATION_TYPES).toEqual(['PARENT_CHILD', 'SUBSEQUENT', 'LINKED', 'DUPLICATE', 'MERGED_INTO'])
  })

  it('lists the element types a user may add by hand', () => {
    expect(MANUAL_ELEMENT_TYPES).toEqual(['ATTACHMENT', 'INFORMATION', 'NOTE', 'LINK'])
  })

  it('lists the dossier statuses', () => {
    expect(DOSSIER_STATUSES).toEqual(['DRAFT', 'OUVERT', 'EN_COURS', 'SUSPENDU', 'CLOTURE', 'ARCHIVE'])
  })
})
