# Génération de documents PDF

> Stack Thymeleaf → HTML → Flying Saucer → OpenPDF.  
> Les templates sont gérés dans [08-templates-documents.md](08-templates-documents.md).

---

## Stack de rendu

### Stack retenue

```
Thymeleaf  →  HTML  →  jsoup (XHTML)  →  Flying Saucer  →  OpenPDF
```

| Librairie | Rôle | Licence |
|---|---|---|
| Thymeleaf | Fusion template + données | Apache 2.0 |
| jsoup 1.23.1 | HTML5 → XHTML strict | MIT |
| Flying Saucer (`flying-saucer-pdf` 10.4.x) | Rendu XHTML → PDF layout | LGPL |
| OpenPDF | Écriture PDF (transitively via `flying-saucer-pdf`) | LGPL / MPL |

### Dépendances Maven

```xml
<dependency>
    <groupId>org.xhtmlrenderer</groupId>
    <artifactId>flying-saucer-pdf</artifactId>
    <version>10.4.x</version>
</dependency>
<dependency>
    <groupId>org.jsoup</groupId>
    <artifactId>jsoup</artifactId>
    <version>1.23.1</version>
</dependency>
```

### Alternatives écartées

- **iText 7 / pdfhtml** — copyleft fort (AGPL) : incompatible avec la licence du Logiciel et avec sa licence commerciale, il est absent du livrable (décisions n° 103 et 118, [audit](../analyses/audit-licences-2026-10-24.md)). La pile retenue reste Flying Saucer + OpenPDF.
- **Playwright headless** — écart si CSS3 devient bloquant (Flexbox, Grid) ; gardé en option de repli

### Playwright — option de repli

Conserver l'interface `PdfRenderer` pour switcher sans impact :

```java
public interface PdfRenderer {
    byte[] render(String html);
}
```

Activation via `application.yml` :

```yaml
pdf:
  engine: flying-saucer   # ou : playwright
```

---

## CSS print — contraintes Flying Saucer

Flying Saucer implémente **CSS 2.1** avec quelques extensions CSS 3 sélectives.

### Supporté

| Propriété / Feature | Support |
|---|---|
| `@page`, `size`, `margin` | ✅ |
| `page-break-before/after/inside` | ✅ |
| `display: table / table-cell` | ✅ |
| `position: fixed` (répété chaque page) | ✅ |
| `counter(page)` / `counter(pages)` | ✅ |
| `border-radius`, `opacity` | ✅ |
| Polices TTF/OTF embarquées | ✅ |

### Non supporté

| Feature | Alternative |
|---|---|
| Flexbox / Grid | `display: table` |
| CSS custom properties (`--var`) | Valeurs statiques |
| WOFF / WOFF2 | TTF/OTF uniquement |
| `@font-face` via CDN | Classpath local uniquement |

### Pattern en-tête / pied de page

```css
#entete     { position: fixed; top: -20mm; left: 0; right: 0; height: 22mm; }
#pied       { position: fixed; bottom: -14mm; left: 0; right: 0; height: 10mm; }
#pied:after { content: "Page " counter(page) " / " counter(pages); }
```

---

## Performances

### Ordres de grandeur (JVM chaud, `ITextRenderer` en pool)

| Document | Pages | Temps estimé |
|---|---|---|
| Courrier simple | 1–2 | 50–100 ms |
| Facture avec tableau | 1–3 | 100–200 ms |
| Rapport tabulaire dense | 5–15 | 200–500 ms |
| Document avec images | 2–5 | 150–400 ms |
| Rapport long | 20–50 | 500 ms – 2 s |

### Optimisations clés

- `ITextRenderer` **non thread-safe** → pool `ThreadLocal`
- Images embarquées en **base64 inline** (évite les I/O par génération)
- Tableaux longs : fragmenter en sections plutôt qu'un seul tableau monolithique
- Pour du batch : `ExecutorService` parallèle dimensionné selon les CPU disponibles

---

## Preview des documents

### Stratégie retenue : hybride HTML + PDF inline

| Mode | Mécanisme | Usage |
|---|---|---|
| Preview HTML temps réel | Endpoint `/preview` → HTML + CSS print-preview | Pendant la saisie |
| Aperçu PDF | Endpoint `/pdf` → `Content-Disposition: inline` dans `<iframe>` | Validation finale |

### CSS print-preview (simulation A4 en browser)

```css
@media screen {
    body    { background: #e0e0e0; padding: 20px; }
    .page   { background: white; width: 210mm; min-height: 297mm;
              margin: 0 auto 20px; padding: 20mm 15mm;
              box-shadow: 0 2px 8px rgba(0,0,0,0.2); }
}
```

### Rafraîchissement avec debounce (frontend)

```javascript
let debounceTimer;
inputs.forEach(el => el.addEventListener('input', () => {
    clearTimeout(debounceTimer);
    debounceTimer = setTimeout(() => refreshPreview(), 400);
}));
```

---

## Stockage des documents générés

**Recommandation : stockage objet S3-compatible** (MinIO possible en local ;
pas de couplage MinIO dans le code — port `DocumentStoragePort` S3 + filesystem)

- Auto-hébergeable, licence Apache 2.0
- API S3 standard → migration AWS S3 transparente si nécessaire
- Intégration Spring via `software.amazon.awssdk:s3`

Alternative : stockage filesystem local pour les environnements simples.

**Pièce ajoutée au dossier.** La tâche BPMN `attachGeneratedDocumentTask` et l'outil MCP `generate_document`
ajoutent un élément `PRODUCED_DOC` dont le libellé est « Document généré — {nom de l'activité ou clé du template} »,
ou « Generated document — … » : il est écrit à l'ajout dans la langue par défaut du tenant
(`app.i18n.default-locale`), pas dans la langue demandée pour le document (`documentLocale`, paramètre `locale`).
Un libellé déjà enregistré ne change pas (D-I18N-DOSSIER-TEXT, issue #131).

---

## Échec à l'exécution et aperçu (§191)

`DocumentGenerationTask` traduit un modèle absent ou un rendu en échec en `DocumentStepFailedException` : 422 à la
complétion, tâche inchangée (incident si l'étape est asynchrone). Le message porte la clé du modèle et, quand elle vient
de l'évaluateur Myrmacta, l'expression en cause (`TemplateFailureReason`). L'aperçu reçoit des valeurs d'exemple pour
les champs du type.

---

## Port domaine

```java
// domain/document/port/out
public interface PdfRenderer {
    byte[] render(String html);
}

public interface DocumentStoragePort {
    String store(byte[] content);
    byte[] retrieve(String documentId);
}

// domain/document/port/in — utilisé par DocumentGenerationTask (décision n° 18)
public interface GenerateDocumentUseCase {
    byte[] generate(DocumentTemplate template, Map<String, Object> variables);
}
```
