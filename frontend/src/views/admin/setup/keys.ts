/** §187 — codes et clés proposés à partir d'un libellé : l'administrateur ne les saisit jamais. */
function words(label: string): string[] {
  return label.normalize('NFD').replace(/[\u0300-\u036f]/g, '').split(/[^A-Za-z0-9]+/).filter(Boolean)
}

/** Code d'un type de dossier ou d'un groupe : majuscules et `_`, commence par une lettre, deux caractères au moins. */
export function codeFrom(label: string, max = 40): string {
  const joined = words(label).join('_').toUpperCase().replace(/^[0-9_]+/, '').slice(0, max).replace(/_+$/, '')
  return joined.length >= 2 ? joined : ''
}

/** Clé de processus ou de formulaire : camelCase. */
export function camelFrom(label: string, max = 50): string {
  const camel = words(label)
    .map((w, i) => (i === 0 ? w.toLowerCase() : w.charAt(0).toUpperCase() + w.slice(1).toLowerCase()))
    .join('')
    .replace(/^[0-9]+/, '')
    .slice(0, max)
  return camel.charAt(0).toLowerCase() + camel.slice(1)
}

/** Clé de modèle : minuscules, chiffres et tirets, la forme exigée des gabarits de notification. */
export function slugFrom(label: string, max = 90): string {
  return words(label).join('-').toLowerCase().slice(0, max).replace(/-+$/, '')
}

/** La première valeur libre : `base`, `base2`, `base3`… La comparaison ignore la casse. */
export function firstFree(base: string, taken: Iterable<string>, separator = ''): string {
  const used = new Set([...taken].map((v) => v.toLowerCase()))
  let candidate = base
  for (let n = 2; used.has(candidate.toLowerCase()); n++) candidate = `${base}${separator}${n}`
  return candidate
}
