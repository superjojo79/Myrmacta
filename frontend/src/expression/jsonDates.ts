/**
 * D-EXPR-DATE — fonctions de date et de durée du JSONata borné de Myrmacta, portage JavaScript.
 *
 * La sémantique est celle de `JsonDates.java` côté serveur, et les deux lisent la même batterie de cas
 * (`src/test/resources/expression/date-cases.json`). Pour la retrouver dans une expression évaluée par la bibliothèque
 * `jsonata` 2.x : `registerDateFunctions(expression)` remplace `$toMillis`/`$fromMillis` par leurs versions strictes et
 * ajoute `$date`, `$dateAdd`, `$dateSub`, `$dateDiff`, `$dateTrunc`, `$dayOfWeek` et `$durationMillis`.
 *
 * Deux types de texte : la date civile `AAAA-MM-JJ` et l'instant `AAAA-MM-JJThh:mm[:ss[.f{1,9}]](Z|±hh:mm)`
 * (décalage obligatoire, au plus ±14:00), années 0000 à 9999. Pas de regex, pas de `Date`, pas d'`Intl` : arithmétique
 * entière sur les jours depuis 1970-01-01. Les messages d'erreur sont des gabarits fixes, jamais une valeur de donnée.
 */

export const MIN_DAY = -719_528; // 0000-01-01
export const MAX_DAY = 2_932_896; // 9999-12-31
const DAY_MS = 86_400_000;
const MIN_MS = MIN_DAY * DAY_MS;
const MAX_MS = (MAX_DAY + 1) * DAY_MS - 1;
const MAX_DURATION_PART = 100_000;
const MAX_OFFSET_MS = 14 * 3_600_000;

/** Erreur d'évaluation d'une fonction de date : message fixe, sans valeur de donnée. */
export class DateFunctionError extends Error {
  readonly code = 'D-EXPR-DATE'
  constructor(message: string) {
    super(message)
    this.name = 'DateFunctionError'
  }
}

type Temporal = { date: boolean; value: number }
type Duration = { years: number; months: number; weeks: number; days: number; timeMillis: number }

const floorDiv = (a: number, b: number): number => Math.floor(a / b)
const floorMod = (a: number, b: number): number => ((a % b) + b) % b
/** Quotient entier tronqué vers zéro, sans -0. */
const truncDiv = (a: number, b: number): number => (a - (a % b)) / b + 0

export function isLeap(year: number): boolean {
  return floorMod(year, 4) === 0 && (floorMod(year, 100) !== 0 || floorMod(year, 400) === 0)
}

export function daysInMonth(year: number, month: number): number {
  if (month === 2) return isLeap(year) ? 29 : 28
  return month === 4 || month === 6 || month === 9 || month === 11 ? 30 : 31
}

/** Jours depuis 1970-01-01 du jour civil (algorithme de Howard Hinnant, grégorien proleptique). */
export function daysFromCivil(year: number, month: number, day: number): number {
  const y = month <= 2 ? year - 1 : year
  const era = floorDiv(y, 400)
  const yoe = y - era * 400
  const doy = floorDiv(153 * (month + (month > 2 ? -3 : 9)) + 2, 5) + day - 1
  const doe = yoe * 365 + floorDiv(yoe, 4) - floorDiv(yoe, 100) + doy
  return era * 146_097 + doe - 719_468
}

/** [année, mois, jour] du jour `epochDay` depuis 1970-01-01. */
export function civil(epochDay: number): [number, number, number] {
  const z = epochDay + 719_468
  const era = floorDiv(z, 146_097)
  const doe = z - era * 146_097
  const yoe = floorDiv(doe - floorDiv(doe, 1460) + floorDiv(doe, 36_524) - floorDiv(doe, 146_096), 365)
  const doy = doe - (365 * yoe + floorDiv(yoe, 4) - floorDiv(yoe, 100))
  const mp = floorDiv(5 * doy + 2, 153)
  const day = doy - floorDiv(153 * mp + 2, 5) + 1
  const month = mp < 10 ? mp + 3 : mp - 9
  return [yoe + era * 400 + (month <= 2 ? 1 : 0), month, day]
}

// ---- formats ------------------------------------------------------------------------------------------------------

const pad = (value: number, width: number): string => String(value).padStart(width, '0')

export function formatDate(epochDay: number): string {
  const [y, m, d] = civil(epochDay)
  return `${pad(y, 4)}-${pad(m, 2)}-${pad(d, 2)}`
}

export function formatInstant(ms: number): string {
  const tod = floorMod(ms, DAY_MS)
  return (
    `${formatDate(floorDiv(ms, DAY_MS))}T${pad(floorDiv(tod, 3_600_000), 2)}:${pad(floorDiv(tod, 60_000) % 60, 2)}:` +
    `${pad(floorDiv(tod, 1000) % 60, 2)}.${pad(tod % 1000, 3)}Z`
  )
}

/** Valeur des `length` chiffres ASCII à partir de `from`, ou -1 (ni signe, ni espace, ni chiffre non ASCII). */
function digits(s: string, from: number, length: number): number {
  if (from + length > s.length) return -1
  let value = 0
  for (let i = from; i < from + length; i++) {
    const c = s.charCodeAt(i)
    if (c < 48 || c > 57) return -1
    value = value * 10 + (c - 48)
  }
  return value
}

const isDigit = (s: string, i: number): boolean => s.charCodeAt(i) >= 48 && s.charCodeAt(i) <= 57

/** Jour depuis l'époque des dix premiers caractères `AAAA-MM-JJ`, ou null. */
function parseDay(s: string): number | null {
  if (s.length < 10 || s[4] !== '-' || s[7] !== '-') return null
  const year = digits(s, 0, 4)
  const month = digits(s, 5, 2)
  const day = digits(s, 8, 2)
  if (year < 0 || month < 1 || month > 12 || day < 1 || day > daysInMonth(year, month)) return null
  return daysFromCivil(year, month, day)
}

/** Décalage en millisecondes de `Z` ou `±hh:mm` (au plus ±14:00), ou null. */
function parseOffset(s: string): number | null {
  if (s === 'Z') return 0
  if (s.length !== 6 || (s[0] !== '+' && s[0] !== '-') || s[3] !== ':') return null
  const hours = digits(s, 1, 2)
  const minutes = digits(s, 4, 2)
  if (hours < 0 || minutes < 0 || minutes > 59) return null
  const total = hours * 3_600_000 + minutes * 60_000
  if (total > MAX_OFFSET_MS) return null
  return s[0] === '-' ? -total : total
}

function parseTemporal(s: string, allowDate: boolean): Temporal | null {
  const day = parseDay(s)
  if (day === null) return null
  if (s.length === 10) return allowDate ? { date: true, value: day } : null
  if (s.length < 17 || s[10] !== 'T' || s[13] !== ':') return null
  const hour = digits(s, 11, 2)
  const minute = digits(s, 14, 2)
  if (hour < 0 || hour > 23 || minute < 0 || minute > 59) return null
  let pos = 16
  let second = 0
  let millis = 0
  if (s[pos] === ':') {
    second = digits(s, pos + 1, 2)
    if (second < 0 || second > 59) return null
    pos += 3
    if (pos < s.length && s[pos] === '.') {
      const start = pos + 1
      let end = start
      while (end < s.length && isDigit(s, end)) end++
      if (end === start || end - start > 9) return null
      for (let i = 0; i < 3; i++) millis = millis * 10 + (start + i < end ? s.charCodeAt(start + i) - 48 : 0)
      pos = end
    }
  }
  const offset = parseOffset(s.substring(pos))
  if (offset === null) return null
  const ms = (day * 86_400 + hour * 3_600 + minute * 60 + second) * 1000 + millis - offset
  return ms < MIN_MS || ms > MAX_MS ? null : { date: false, value: ms }
}

/** Durée ISO 8601 `P[nY][nM][nW][nD][T[nH][nM][n[.fff]S]]`, entiers de 0 à 100 000, au moins un élément. */
function parseDuration(s: string): Duration | null {
  if (s.length === 0 || s[0] !== 'P') return null
  const parts = [0, 0, 0, 0, 0, 0] // Y M W D H Min
  let seconds = 0
  let fractionMillis = 0
  let inTime = false
  let any = false
  let timeAny = false
  let lastRank = -1
  let pos = 1
  while (pos < s.length) {
    if (s[pos] === 'T') {
      if (inTime) return null
      inTime = true
      lastRank = -1
      pos++
      if (pos === s.length) return null
      continue
    }
    const start = pos
    while (pos < s.length && isDigit(s, pos)) pos++
    if (pos === start || pos - start > 6 || pos === s.length) return null
    const value = digits(s, start, pos - start)
    let millis = 0
    let fractional = false
    if (s[pos] === '.') {
      const fractionStart = pos + 1
      let fractionEnd = fractionStart
      while (fractionEnd < s.length && isDigit(s, fractionEnd)) fractionEnd++
      if (fractionEnd === fractionStart || fractionEnd - fractionStart > 3 || fractionEnd === s.length) return null
      for (let i = 0; i < 3; i++) {
        millis = millis * 10 + (fractionStart + i < fractionEnd ? s.charCodeAt(fractionStart + i) - 48 : 0)
      }
      fractional = true
      pos = fractionEnd
    }
    const designator = s[pos++]
    if (value > MAX_DURATION_PART || (fractional && !(inTime && designator === 'S'))) return null
    let rank = -2
    if (designator === 'Y' && !inTime) rank = 0
    else if (designator === 'M') rank = inTime ? 5 : 1
    else if (designator === 'W' && !inTime) rank = 2
    else if (designator === 'D' && !inTime) rank = 3
    else if (designator === 'H' && inTime) rank = 4
    else if (designator === 'S' && inTime) rank = 6
    if (rank < 0 || rank <= lastRank) return null
    lastRank = rank
    any = true
    timeAny = timeAny || inTime
    if (rank === 6) {
      seconds = value
      fractionMillis = millis
    } else {
      parts[rank] = value
    }
  }
  if (!any || (inTime && !timeAny)) return null
  return {
    years: parts[0]!,
    months: parts[1]!,
    weeks: parts[2]!,
    days: parts[3]!,
    timeMillis: parts[4]! * 3_600_000 + parts[5]! * 60_000 + seconds * 1000 + fractionMillis,
  }
}

// ---- arguments et erreurs -------------------------------------------------------------------------------------------

type Args = readonly unknown[]

const error = (name: string, message: string): DateFunctionError => new DateFunctionError(`$${name}: ${message}`)
const rangeError = (name: string): DateFunctionError => error(name, 'result out of range (years 0000 to 9999)')
const absent = (args: Args, index: number): boolean => args[index] === undefined || args[index] === null

function arity(name: string, args: Args, max: number): void {
  // Même règle que le serveur : seul un argument présent (ni absent ni null) au-delà du maximum compte.
  for (let i = max; i < args.length; i++) {
    if (!absent(args, i)) throw error(name, 'too many arguments')
  }
}

function text(name: string, args: Args, index: number): string {
  const value = args[index]
  if (typeof value !== 'string') throw error(name, `argument ${index + 1} must be text`)
  return value
}

function parseAny(name: string, args: Args, index: number, allowDate = true): Temporal {
  const s = text(name, args, index)
  const t = parseTemporal(s, allowDate)
  if (t === null) throw error(name, `argument ${index + 1} is not a valid ${allowDate ? 'instant or date' : 'instant'}`)
  return t
}

function offset(name: string, args: Args, index: number): number {
  if (absent(args, index)) return 0
  const parsed = parseOffset(text(name, args, index))
  if (parsed === null) {
    throw error(name, `argument ${index + 1} is not a valid offset (Z, +hh:mm or -hh:mm, at most 14:00)`)
  }
  return parsed
}

function duration(name: string, args: Args, index: number): Duration {
  const s = text(name, args, index)
  const parsed = parseDuration(s)
  if (parsed === null) throw error(name, `argument ${index + 1} is not a valid duration`)
  return parsed
}

const noOffsetOnDate = (name: string): DateFunctionError => error(name, 'an offset cannot apply to a date')
const noTimeOnDate = (name: string): DateFunctionError => error(name, 'a time part or time unit cannot apply to a date')

// ---- arithmétique ---------------------------------------------------------------------------------------------------

/** Années et mois d'abord (écrêtage au dernier jour du mois), puis semaines et jours. */
function addCalendar(epochDay: number, d: Duration, sign: number): number {
  const [y, m, day] = civil(epochDay)
  const months = y * 12 + (m - 1) + sign * (d.years * 12 + d.months)
  const year = floorDiv(months, 12)
  const month = floorMod(months, 12) + 1
  return daysFromCivil(year, month, Math.min(day, daysInMonth(year, month))) + sign * (d.weeks * 7 + d.days)
}

/** Nombre entier de mois (M) ou d'années (y) de a à b, tronqué vers zéro. */
function calendarDiff(dayA: number, todA: number, dayB: number, todB: number, unit: string): number {
  if (dayB < dayA || (dayB === dayA && todB < todA)) return -calendarDiff(dayB, todB, dayA, todA, unit) + 0
  const [ya, ma, da] = civil(dayA)
  const [yb, mb] = civil(dayB)
  let months = (yb - ya) * 12 + (mb - ma)
  const total = ya * 12 + (ma - 1) + months
  const year = floorDiv(total, 12)
  const month = floorMod(total, 12) + 1
  const shifted = daysFromCivil(year, month, Math.min(da, daysInMonth(year, month)))
  if (shifted > dayB || (shifted === dayB && todA > todB)) months--
  return unit === 'y' ? Math.trunc(months / 12) : months
}

function truncDay(epochDay: number, unit: string): number {
  if (unit === 'd') return epochDay
  const [y, m] = civil(epochDay)
  return daysFromCivil(y, unit === 'y' ? 1 : m, 1)
}

// ---- fonctions ------------------------------------------------------------------------------------------------------

type DateFunction = (...args: unknown[]) => unknown

function toMillis(...args: unknown[]): unknown {
  arity('toMillis', args, 1)
  if (absent(args, 0)) return undefined
  return parseAny('toMillis', args, 0, false).value
}

function fromMillis(...args: unknown[]): unknown {
  arity('fromMillis', args, 1)
  if (absent(args, 0)) return undefined
  const n = args[0]
  if (typeof n !== 'number') throw error('fromMillis', 'argument 1 must be a number')
  if (!Number.isInteger(n)) throw error('fromMillis', 'argument 1 must be an integer number of milliseconds')
  if (n < MIN_MS || n > MAX_MS) throw rangeError('fromMillis')
  return formatInstant(n)
}

function date(...args: unknown[]): unknown {
  arity('date', args, 2)
  if (absent(args, 0)) return undefined
  const t = parseAny('date', args, 0)
  if (t.date) {
    if (!absent(args, 1)) throw noOffsetOnDate('date')
    return formatDate(t.value)
  }
  const day = floorDiv(t.value + offset('date', args, 1), DAY_MS)
  if (day < MIN_DAY || day > MAX_DAY) throw rangeError('date')
  return formatDate(day)
}

function dateAdd(name: string, sign: number): DateFunction {
  return (...args) => {
    arity(name, args, 3)
    if (absent(args, 0)) return undefined
    const t = parseAny(name, args, 0)
    const d = duration(name, args, 1)
    if (t.date) {
      if (!absent(args, 2)) throw noOffsetOnDate(name)
      if (d.timeMillis !== 0) throw noTimeOnDate(name)
      const day = addCalendar(t.value, d, sign)
      if (day < MIN_DAY || day > MAX_DAY) throw rangeError(name)
      return formatDate(day)
    }
    const off = offset(name, args, 2)
    const local = t.value + off
    const day = addCalendar(floorDiv(local, DAY_MS), d, sign)
    const result = day * DAY_MS + floorMod(local, DAY_MS) + sign * d.timeMillis - off
    if (result < MIN_MS || result > MAX_MS) throw rangeError(name)
    return formatInstant(result)
  }
}

const DIVISORS: Record<string, number> = { ms: 1, s: 1000, min: 60_000, h: 3_600_000, d: 0, M: 0, y: 0 }

function dateDiff(...args: unknown[]): unknown {
  arity('dateDiff', args, 4)
  if (absent(args, 0)) return undefined
  const a = parseAny('dateDiff', args, 0)
  const b = parseAny('dateDiff', args, 1)
  if (a.date !== b.date) throw error('dateDiff', 'arguments 1 and 2 must be both dates or both instants')
  const unit = absent(args, 2) ? (a.date ? 'd' : 'ms') : text('dateDiff', args, 2)
  if (!Object.hasOwn(DIVISORS, unit)) throw error('dateDiff', 'argument 3 is not a valid unit')
  const divisor = DIVISORS[unit]!
  if (a.date) {
    if (!absent(args, 3)) throw noOffsetOnDate('dateDiff')
    if (divisor > 0) throw noTimeOnDate('dateDiff')
    return unit === 'd' ? b.value - a.value : calendarDiff(a.value, 0, b.value, 0, unit)
  }
  const off = offset('dateDiff', args, 3)
  if (divisor > 0) return truncDiv(b.value - a.value, divisor)
  if (unit === 'd') return truncDiv(b.value - a.value, DAY_MS)
  const la = a.value + off
  const lb = b.value + off
  return calendarDiff(floorDiv(la, DAY_MS), floorMod(la, DAY_MS), floorDiv(lb, DAY_MS), floorMod(lb, DAY_MS), unit)
}

function dateTrunc(...args: unknown[]): unknown {
  arity('dateTrunc', args, 3)
  if (absent(args, 0)) return undefined
  const t = parseAny('dateTrunc', args, 0)
  const unit = text('dateTrunc', args, 1)
  if (unit !== 'd' && unit !== 'M' && unit !== 'y') throw error('dateTrunc', 'argument 2 is not a valid unit')
  if (t.date) {
    if (!absent(args, 2)) throw noOffsetOnDate('dateTrunc')
    return formatDate(truncDay(t.value, unit))
  }
  const off = offset('dateTrunc', args, 2)
  const result = truncDay(floorDiv(t.value + off, DAY_MS), unit) * DAY_MS - off
  if (result < MIN_MS || result > MAX_MS) throw rangeError('dateTrunc')
  return formatInstant(result)
}

function dayOfWeek(...args: unknown[]): unknown {
  arity('dayOfWeek', args, 2)
  if (absent(args, 0)) return undefined
  const t = parseAny('dayOfWeek', args, 0)
  let day: number
  if (t.date) {
    if (!absent(args, 1)) throw noOffsetOnDate('dayOfWeek')
    day = t.value
  } else {
    day = floorDiv(t.value + offset('dayOfWeek', args, 1), DAY_MS)
  }
  return floorMod(day + 3, 7) + 1
}

function durationMillis(...args: unknown[]): unknown {
  arity('durationMillis', args, 1)
  if (absent(args, 0)) return undefined
  const d = duration('durationMillis', args, 0)
  if (d.years !== 0 || d.months !== 0) {
    throw error('durationMillis', 'a duration with years or months has no fixed length')
  }
  return (d.weeks * 7 + d.days) * DAY_MS + d.timeMillis
}

/** Les fonctions de date, par nom (sans le `$`). */
export const dateFunctions: Readonly<Record<string, DateFunction>> = {
  toMillis,
  fromMillis,
  date,
  dateAdd: dateAdd('dateAdd', 1),
  dateSub: dateAdd('dateSub', -1),
  dateDiff,
  dateTrunc,
  dayOfWeek,
  durationMillis,
}

/** Une expression `jsonata` 2.x sur laquelle on peut enregistrer des fonctions. */
export interface FunctionRegistry {
  registerFunction(name: string, implementation: (...args: never[]) => unknown, signature?: string): void
}

/** Enregistre les fonctions de date (et remplace `$toMillis` et `$fromMillis`) sur une expression `jsonata`. */
export function registerDateFunctions(expression: FunctionRegistry): void {
  for (const [name, implementation] of Object.entries(dateFunctions)) {
    expression.registerFunction(name, implementation as (...args: never[]) => unknown)
  }
}
