import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import jsonata from 'jsonata'
import { describe, expect, it } from 'vitest'
import { civil, daysFromCivil, daysInMonth, formatDate, isLeap, registerDateFunctions } from './jsonDates'

/**
 * D-EXPR-DATE — la batterie de cas partagée avec le serveur (`JsonDatesCasesTest`) : même fichier, mêmes résultats,
 * mêmes messages d'erreur, évalués par la bibliothèque `jsonata` 2.x de référence.
 */
interface DateCase {
  expr: string
  context?: Record<string, unknown>
  result?: unknown
  undefined?: boolean
  error?: string
}

const file = resolve(process.cwd(), '../src/test/resources/expression/date-cases.json')
const cases = (JSON.parse(readFileSync(file, 'utf8')) as { cases: DateCase[] }).cases

async function evaluate(c: DateCase): Promise<unknown> {
  const expression = jsonata(c.expr)
  registerDateFunctions(expression)
  return expression.evaluate(c.context ?? {})
}

describe('fonctions de date : batterie partagée avec le serveur', () => {
  it('contient plus de 200 cas', () => {
    expect(cases.length).toBeGreaterThan(200)
  })

  it.each(cases.map((c) => [c.expr, c] as const))('%s', async (_name, c) => {
    if (c.error !== undefined) {
      await expect(evaluate(c)).rejects.toMatchObject({ message: c.error, code: 'D-EXPR-DATE' })
    } else if (c.undefined) {
      expect(await evaluate(c)).toBeUndefined()
    } else {
      expect(JSON.parse(JSON.stringify(await evaluate(c)))).toEqual(c.result)
    }
  })
})

describe('calendrier civil', () => {
  it('convertit tous les jours de 0000 à 9999 dans les deux sens, et reste cohérent avec Date (UTC)', () => {
    for (let day = -719_528; day <= 2_932_896; day += 1) {
      const [y, m, d] = civil(day)
      if (daysFromCivil(y, m, d) !== day) throw new Error(`aller-retour civil faux au jour ${day}`)
      if (y >= 100 && day % 997 === 0) {
        const reference = new Date(Date.UTC(y, m - 1, d))
        expect([reference.getUTCFullYear(), reference.getUTCMonth() + 1, reference.getUTCDate()]).toEqual([y, m, d])
        expect(reference.getTime()).toBe(day * 86_400_000)
      }
    }
  }, 60_000)

  it('applique la règle grégorienne des années bissextiles', () => {
    expect([1900, 2000, 2023, 2024, 2100, 0].map(isLeap)).toEqual([false, true, false, true, false, true])
    expect(daysInMonth(2024, 2)).toBe(29)
    expect(daysInMonth(2026, 2)).toBe(28)
    expect(daysInMonth(2026, 4)).toBe(30)
    expect(daysInMonth(2026, 12)).toBe(31)
    expect(formatDate(0)).toBe('1970-01-01')
  })
})
