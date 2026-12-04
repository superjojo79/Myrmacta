// TODO §108 — tests de mutation du frontend (StrykerJS + Vitest), hors `npm run test:all`.
// `npm run test:mutation` : tout le périmètre, seuil `break` appliqué (run hebdomadaire et PR de mutation.yml).
// Run local ciblé sans seuil : `STRYKER_NO_BREAK=1 npx stryker run --ignoreStatic --mutate <fichiers>`.
// `--ignoreStatic` : sur un run ciblé, un mutant statique (constante exécutée au chargement du module)
// recharge tout le module, dépasse le délai et compterait comme tué ; ignoré, ou « survivant » s'il est aussi couvert
// test par test (faux survivant visible plutôt que faux tué). Le run complet les garde : 78 sur 1 686 le 2026-10-28.
// Rapport : reports/mutation/index.html.

/**
 * Périmètre : la logique sans rendu (stores, composables, client d'API, portail). Les composants `.vue` et la logique
 * BPMN de `src/components` coûtent trop cher à muter (plus de 9 h mesurées). scripts/mutation-targets-frontend.sh lit
 * cette ligne : la garder sur une seule ligne.
 */
const scope = ['src/stores', 'src/composables', 'src/api', 'portal']

/** @type {import('@stryker-mutator/api/core').PartialStrykerOptions} */
export default {
  testRunner: 'vitest',
  plugins: ['@stryker-mutator/vitest-runner'],
  vitest: { configFile: 'vite.config.ts' },
  coverageAnalysis: 'perTest',
  mutate: [
    ...scope.map((dir) => `${dir}/**/*.ts`),
    '!**/*.spec.ts',
    '!**/*.test.ts',
    '!**/*.d.ts',
    '!portal/main.ts',
  ],
  ignorePatterns: ['dist', 'coverage', 'playwright-report', 'test-results'],
  // Cliquet : fixé à 85 % sur décision de l'utilisateur (2026-12-04, TODO §108). Score mesuré le même jour après
  // renforcement des tests : 91,77 % (1 945 mutants, 16 min sur 4 cœurs) ; il était de 55,16 % le 2026-10-28.
  // À remonter quand le score progresse.
  thresholds: { high: 90, low: 85, break: process.env.STRYKER_NO_BREAK === '1' ? null : 85 },
  reporters: ['clear-text', 'progress', 'html', 'json'],
  htmlReporter: { fileName: 'reports/mutation/index.html' },
  jsonReporter: { fileName: 'reports/mutation/mutation.json' },
}
