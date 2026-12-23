<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { Editor, EditorContent } from '@tiptap/vue-3'
import { templateExtensions } from '@/templateEditor/extensions'
import { analyzeTemplateHtml, isSafeLiteral } from '@/templateEditor/htmlSubset'
import { buildVariableCatalog, isIdentifier, isVariablePath } from '@/templateEditor/variableCatalog'
import VariableInsert from '@/components/expression/VariableInsert.vue'
import { templateFields } from '@/components/expression/variables'
import type { Suggestion, SuggestionGroup } from '@/components/expression/suggestions'
import type { FieldDefinition } from '@/api/types'

/**
 * TODO §84 (LC4b) — éditeur visuel d'un template de document. N'offre que ce que Flying Saucer (CSS 2.1) rend et ce que
 * l'allowlist des expressions accepte ; un template hors sous-ensemble reste en mode source (rien n'est abîmé en silence).
 * `modelValue` est le HTML Thymeleaf : c'est lui le contrat, pas un format propre à l'éditeur.
 */
const props = defineProps<{
  modelValue: string
  /** Variables d'exemple (celles de l'aperçu) : alimentent le menu des variables. */
  sampleVariables?: Record<string, unknown>
  /** Champs du type de dossier choisi : lus sous `dossierFields.<nom>`. */
  fields?: FieldDefinition[]
}>()
const { t } = useI18n()
const emit = defineEmits<{ 'update:modelValue': [html: string] }>()

/** Ce que l'éditeur écrirait pour ce HTML : sert à vérifier qu'il le restitue sans rien perdre (revue adversariale LC4b). */
function renderThroughEditor(html: string): string {
  const probe = new Editor({ extensions: templateExtensions(), content: html })
  try {
    return probe.getHTML()
  } finally {
    probe.destroy()
  }
}
const analyze = (html: string) => analyzeTemplateHtml(html, renderThroughEditor)

const initial = analyze(props.modelValue)
const mode = ref<'visual' | 'source'>(initial.compatible ? 'visual' : 'source')
const sourceNotice = ref<string[]>(initial.compatible ? [] : initial.reasons)
const editor = shallowRef<Editor | null>(null)
let lastEmitted = props.modelValue

function createEditor(html: string) {
  editor.value?.destroy()
  const instance = new Editor({
    extensions: templateExtensions(),
    content: html,
    onUpdate: ({ editor: e }) => {
      lastEmitted = e.getHTML()
      emit('update:modelValue', lastEmitted)
    },
  })
  editor.value = instance
}

if (mode.value === 'visual') createEditor(props.modelValue)

onBeforeUnmount(() => editor.value?.destroy())

// Le parent charge un autre template : on repart de son contenu (et on re-décide du mode).
watch(
  () => props.modelValue,
  (html) => {
    if (html === lastEmitted) return
    lastEmitted = html
    const analysis = analyze(html)
    if (analysis.compatible) {
      sourceNotice.value = []
      mode.value = 'visual'
      createEditor(html)
    } else {
      sourceNotice.value = analysis.reasons
      mode.value = 'source'
      editor.value?.destroy()
      editor.value = null
    }
  },
)

function showVisual() {
  const analysis = analyze(props.modelValue)
  if (!analysis.compatible) {
    sourceNotice.value = analysis.reasons
    return
  }
  sourceNotice.value = []
  mode.value = 'visual'
  createEditor(props.modelValue)
}

function showSource() {
  mode.value = 'source'
  sourceNotice.value = []
  editor.value?.destroy()
  editor.value = null
}

const typed = computed(() => templateFields(props.fields ?? [], t('admin.tplEditor.optional')))
const catalog = computed(() => {
  const sample = buildVariableCatalog(props.sampleVariables ?? {})
  const lists = new Map(sample.lists.map((l) => [l.path, l]))
  for (const list of typed.value.lists) lists.set(list.path, { path: list.path, itemFields: list.itemFields.map((f) => f.value) })
  return {
    scalars: [...new Set([...typed.value.scalars.map((s) => s.value), ...sample.scalars])],
    lists: [...lists.values()],
  }
})

// ---- insertions ----
const formError = ref<string | null>(null)
const variablePath = ref('')
const conditionMode = ref<'if' | 'unless' | 'equals'>('if')
const conditionPath = ref('')
const conditionValue = ref('')
const repeatPath = ref('')
const repeatItem = ref('ligne')
const rowPath = ref('')

/** Dans un bloc répété, les champs de l'élément courant sous `item.champ`. */
const repeatSuggestions = computed<Suggestion[]>(() => {
  const found: Suggestion[] = []
  const e = editor.value
  if (!e) return found
  const { $from } = e.state.selection
  for (let depth = $from.depth; depth > 0; depth--) {
    const node = $from.node(depth)
    if (node.type.name === 'repeatBlock' || (node.type.name === 'tableRow' && node.attrs.each)) {
      const each = node.type.name === 'repeatBlock' ? { item: String(node.attrs.item), path: String(node.attrs.path) } : (node.attrs.each as { item: string; path: string })
      const typedList = typed.value.lists.find((l) => l.path === each.path)
      const items = typedList?.itemFields ?? (catalog.value.lists.find((l) => l.path === each.path)?.itemFields ?? []).map((f) => ({ value: f, label: f }))
      found.push(...items.map((f) => ({ value: `${each.item}.${f.value}`, label: `${each.item} › ${f.label}` })))
    }
  }
  return found
})

const variableSuggestions = computed(() => [...catalog.value.scalars, ...repeatSuggestions.value.map((s) => s.value)])

/** Menu lisible (libellés) : la liste de saisie semi-automatique ne montre que les chemins. */
const menu = computed<SuggestionGroup[]>(() => [
  { label: t('admin.tplEditor.groups.repeat'), items: repeatSuggestions.value },
  { label: t('admin.tplEditor.groups.fields'), items: typed.value.scalars },
  {
    label: t('admin.tplEditor.groups.sample'),
    items: catalog.value.scalars
      .filter((path) => !typed.value.scalars.some((s) => s.value === path))
      .map((path) => ({ value: path, label: path })),
  },
])

const listPaths = computed(() =>
  catalog.value.lists.map((l) => ({ path: l.path, label: typed.value.lists.find((f) => f.path === l.path)?.label })),
)

function insertPath(path: string) {
  formError.value = null
  if (path) editor.value?.chain().focus().insertContent({ type: 'variable', attrs: { path } }).run()
}

// En mode source, la variable est écrite telle qu'attendue par le moteur de rendu, au curseur.
const source = ref<HTMLTextAreaElement | null>(null)
const sourceMenu = computed<SuggestionGroup[]>(() =>
  menu.value.map((g) => ({ label: g.label, items: g.items.map((s) => ({ value: `<span th:text="\${${s.value}}">${s.value}</span>`, label: s.label })) })),
)

function setSource(html: string) {
  lastEmitted = html
  emit('update:modelValue', html)
}

function insertVariable() {
  formError.value = null
  const path = variablePath.value.trim()
  if (!isVariablePath(path)) {
    formError.value = t('admin.tplEditor.errors.variable')
    return
  }
  editor.value?.chain().focus().insertContent({ type: 'variable', attrs: { path } }).run()
  variablePath.value = ''
}

function wrapConditional() {
  formError.value = null
  const path = conditionPath.value.trim()
  if (!isVariablePath(path)) {
    formError.value = t('admin.tplEditor.errors.conditionVariable')
    return
  }
  if (conditionMode.value === 'equals' && !isSafeLiteral(conditionValue.value)) {
    formError.value = t('admin.tplEditor.errors.literal')
    return
  }
  const attrs = { mode: conditionMode.value, path, value: conditionMode.value === 'equals' ? conditionValue.value : '' }
  editor.value?.chain().focus().wrapIn('conditionalBlock', attrs).run()
}

function wrapRepeat() {
  formError.value = null
  const path = repeatPath.value.trim()
  const item = repeatItem.value.trim()
  if (!isVariablePath(path) || !isIdentifier(item)) {
    formError.value = t('admin.tplEditor.errors.list')
    return
  }
  editor.value?.chain().focus().wrapIn('repeatBlock', { item, path }).run()
}

function repeatRow() {
  formError.value = null
  const path = rowPath.value.trim()
  const item = repeatItem.value.trim()
  if (!isVariablePath(path) || !isIdentifier(item)) {
    formError.value = t('admin.tplEditor.errors.list')
    return
  }
  editor.value?.chain().focus().updateAttributes('tableRow', { each: { item, path } }).run()
}

function stopRepeatRow() {
  editor.value?.chain().focus().updateAttributes('tableRow', { each: null }).run()
}

const chain = () => editor.value?.chain().focus()
</script>

<template>
  <div class="tpl-editor" data-testid="template-editor">
    <div class="tpl-editor__modes" role="tablist">
      <button type="button" role="tab" :aria-selected="mode === 'visual'" data-testid="mode-visual" @click="showVisual">{{ t('admin.tplEditor.visual') }}</button>
      <button type="button" role="tab" :aria-selected="mode === 'source'" data-testid="mode-source" @click="showSource">{{ t('admin.tplEditor.source') }}</button>
    </div>
    <div v-if="sourceNotice.length" class="tpl-editor__notice" role="status" data-testid="source-notice">
      {{ t('admin.tplEditor.sourceOnly') }}
      <ul>
        <li v-for="reason in sourceNotice" :key="reason">{{ reason }}</li>
      </ul>
    </div>

    <template v-if="mode === 'visual' && editor">
      <div class="tpl-editor__toolbar" role="toolbar" :aria-label="t('admin.tplEditor.formatting')">
        <button type="button" :title="t('admin.tplEditor.toolbar.bold')" data-testid="tb-bold" @click="chain()?.toggleBold().run()"><strong>G</strong></button>
        <button type="button" :title="t('admin.tplEditor.toolbar.italic')" data-testid="tb-italic" @click="chain()?.toggleItalic().run()"><em>I</em></button>
        <button type="button" :title="t('admin.tplEditor.toolbar.underline')" data-testid="tb-underline" @click="chain()?.toggleUnderline().run()"><u>S</u></button>
        <button type="button" :title="t('admin.tplEditor.toolbar.paragraph')" @click="chain()?.setParagraph().run()">¶</button>
        <button type="button" :title="t('admin.tplEditor.toolbar.h1')" data-testid="tb-h1" @click="chain()?.toggleHeading({ level: 1 }).run()">H1</button>
        <button type="button" :title="t('admin.tplEditor.toolbar.h2')" @click="chain()?.toggleHeading({ level: 2 }).run()">H2</button>
        <button type="button" :title="t('admin.tplEditor.toolbar.h3')" @click="chain()?.toggleHeading({ level: 3 }).run()">H3</button>
        <button type="button" :title="t('admin.tplEditor.toolbar.bullets')" data-testid="tb-bullets" @click="chain()?.toggleBulletList().run()">{{ t('admin.tplEditor.toolbar.bulletsLabel') }}</button>
        <button type="button" :title="t('admin.tplEditor.toolbar.numbered')" @click="chain()?.toggleOrderedList().run()">{{ t('admin.tplEditor.toolbar.numberedLabel') }}</button>
        <button type="button" :title="t('admin.tplEditor.toolbar.left')" @click="chain()?.setTextAlign('left').run()">⇤</button>
        <button type="button" :title="t('admin.tplEditor.toolbar.center')" data-testid="tb-center" @click="chain()?.setTextAlign('center').run()">↔</button>
        <button type="button" :title="t('admin.tplEditor.toolbar.right')" @click="chain()?.setTextAlign('right').run()">⇥</button>
        <button type="button" :title="t('admin.tplEditor.toolbar.rule')" @click="chain()?.setHorizontalRule().run()">—</button>
        <button type="button" :title="t('admin.tplEditor.toolbar.pageBreak')" data-testid="tb-pagebreak" @click="chain()?.insertContent({ type: 'pageBreak' }).run()">{{ t('admin.tplEditor.toolbar.pageBreakLabel') }}</button>
        <button type="button" :title="t('admin.tplEditor.toolbar.table')" data-testid="tb-table" @click="chain()?.insertTable({ rows: 2, cols: 3, withHeaderRow: true }).run()">{{ t('admin.tplEditor.toolbar.tableLabel') }}</button>
        <button type="button" :title="t('admin.tplEditor.toolbar.addRow')" @click="chain()?.addRowAfter().run()">{{ t('admin.tplEditor.toolbar.addRowLabel') }}</button>
        <button type="button" :title="t('admin.tplEditor.toolbar.addColumn')" @click="chain()?.addColumnAfter().run()">{{ t('admin.tplEditor.toolbar.addColumnLabel') }}</button>
        <button type="button" :title="t('admin.tplEditor.toolbar.deleteTable')" @click="chain()?.deleteTable().run()">{{ t('admin.tplEditor.toolbar.deleteTableLabel') }}</button>
      </div>

      <datalist id="tpl-variables">
        <option v-for="v in variableSuggestions" :key="v" :value="v" />
      </datalist>
      <datalist id="tpl-lists">
        <option v-for="l in listPaths" :key="l.path" :value="l.path" :label="l.label" />
      </datalist>

      <div class="tpl-editor__inserts">
        <fieldset>
          <legend>{{ t('admin.tplEditor.variable') }}</legend>
          <input v-model="variablePath" list="tpl-variables" placeholder="client.nom" :aria-label="t('admin.tplEditor.variableAria')" data-testid="variable-path" />
          <button type="button" data-testid="insert-variable" @click="insertVariable">{{ t('admin.tplEditor.insert') }}</button>
          <VariableInsert model-value="" :groups="menu" :target="() => null" exact testid="variable-menu" @update:model-value="insertPath" />
        </fieldset>
        <fieldset>
          <legend>{{ t('admin.tplEditor.conditional') }}</legend>
          <select v-model="conditionMode" :aria-label="t('admin.tplEditor.conditionType')" data-testid="condition-mode">
            <option value="if">{{ t('admin.tplEditor.modes.if') }}</option>
            <option value="unless">{{ t('admin.tplEditor.modes.unless') }}</option>
            <option value="equals">{{ t('admin.tplEditor.modes.equals') }}</option>
          </select>
          <input v-model="conditionPath" list="tpl-variables" placeholder="client.pro" :aria-label="t('admin.tplEditor.conditionVariable')" data-testid="condition-path" />
          <input v-if="conditionMode === 'equals'" v-model="conditionValue" placeholder="PRO" :aria-label="t('admin.tplEditor.valueAria')" data-testid="condition-value" />
          <button type="button" data-testid="wrap-conditional" @click="wrapConditional">{{ t('admin.tplEditor.wrap') }}</button>
        </fieldset>
        <fieldset>
          <legend>{{ t('admin.tplEditor.repeat') }}</legend>
          <input v-model="repeatPath" list="tpl-lists" placeholder="lignes" :aria-label="t('admin.tplEditor.repeatList')" data-testid="repeat-path" />
          <input v-model="repeatItem" placeholder="ligne" :aria-label="t('admin.tplEditor.repeatItemAria')" data-testid="repeat-item" />
          <button type="button" data-testid="wrap-repeat" @click="wrapRepeat">{{ t('admin.tplEditor.repeatSelection') }}</button>
          <input v-model="rowPath" list="tpl-lists" :placeholder="t('admin.tplEditor.rowListPlaceholder')" :aria-label="t('admin.tplEditor.rowListAria')" data-testid="row-path" />
          <button type="button" data-testid="repeat-row" @click="repeatRow">{{ t('admin.tplEditor.repeatRow') }}</button>
          <button type="button" @click="stopRepeatRow">{{ t('admin.tplEditor.stopRepeatRow') }}</button>
        </fieldset>
      </div>
      <p v-if="typed.scalars.length || typed.lists.length" class="tpl-editor__hint" data-testid="fields-hint">{{ t('admin.tplEditor.fieldsHint') }}</p>
      <p v-if="formError" class="tpl-editor__error" role="alert" data-testid="editor-error">{{ formError }}</p>

      <EditorContent :editor="editor" class="tpl-editor__content" data-testid="editor-content" />
    </template>

    <template v-else-if="mode === 'source'">
      <VariableInsert :model-value="modelValue" :groups="sourceMenu" :target="() => source" exact testid="source-menu" @update:model-value="setSource" />
      <p v-if="typed.scalars.length || typed.lists.length" class="tpl-editor__hint">{{ t('admin.tplEditor.fieldsHint') }}</p>
      <textarea
        ref="source"
        class="tpl-editor__source"
        rows="14"
        spellcheck="false"
        :value="modelValue"
        data-testid="source-textarea"
        @input="setSource(($event.target as HTMLTextAreaElement).value)"
      />
    </template>
  </div>
</template>

<style scoped>
.tpl-editor {
  display: grid;
  gap: 0.5rem;
}
.tpl-editor__modes button[aria-selected='true'] {
  font-weight: 700;
  text-decoration: underline;
}
.tpl-editor__toolbar {
  display: flex;
  flex-wrap: wrap;
  gap: 0.25rem;
}
.tpl-editor__inserts {
  display: flex;
  flex-wrap: wrap;
  gap: 0.75rem;
}
.tpl-editor__inserts fieldset {
  display: flex;
  flex-wrap: wrap;
  gap: 0.25rem;
  align-items: center;
}
.tpl-editor__notice {
  background: #fff3bf;
  padding: 0.5rem 0.75rem;
  border-radius: 0.3rem;
}
.tpl-editor__hint {
  margin: 0;
  color: #555;
  font-size: 0.85em;
}
.tpl-editor__error {
  color: #c92a2a;
  margin: 0;
}
.tpl-editor__content :deep(.ProseMirror) {
  min-height: 12rem;
  border: 1px solid #ccc;
  padding: 0.5rem 0.75rem;
  background: #fff;
}
.tpl-editor__content :deep(.ProseMirror table) {
  border-collapse: collapse;
  width: 100%;
}
.tpl-editor__content :deep(.ProseMirror td),
.tpl-editor__content :deep(.ProseMirror th) {
  border: 1px solid #bbb;
  padding: 0.25rem 0.5rem;
}
.tpl-editor__content :deep(.ProseMirror span[th\:text]) {
  background: #e7f5ff;
  border-radius: 0.2rem;
  padding: 0 0.2rem;
}
.tpl-editor__content :deep(.ProseMirror div[th\:if]),
.tpl-editor__content :deep(.ProseMirror div[th\:unless]) {
  border-left: 3px solid #fab005;
  padding-left: 0.5rem;
}
.tpl-editor__content :deep(.ProseMirror div[th\:each]) {
  border-left: 3px solid #51cf66;
  padding-left: 0.5rem;
}
.tpl-editor__source {
  font-family: ui-monospace, monospace;
  width: 100%;
}
</style>
