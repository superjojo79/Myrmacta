# Business expression language (bounded JSONata)

Used in `flowable:formula`, computed fields, visibility/required rules, `flowable:connectorRequest` and response
mappings. Validate with `validate_expression`, try with `evaluate_expression` (you supply the context; nothing from the
tenant is read).

## Root document (only these roots)
- `dossier`: `reference`, `type`, `status`, `label`, `fields`. Only fields **declared** in the dossier type and not
  `sensitive` are exposed. An amount is `{amount, currency}` and `amount` is a decimal **string**: use `$number(...)`.
- `connectorResult`: JSON result of the last connector call.
- `variables`: scalar process variables.
- `now`: current UTC instant (ISO). The only clock; `$now()` and `$millis()` are refused.

## Allowed functions (everything else is refused)
`$abs $ceil $floor $round $sqrt $power $number $formatNumber $formatBase`,
`$sum $count $max $min $average`,
`$string $substring $substringBefore $substringAfter $lowercase $uppercase $length $trim $contains $split $join $pad $replace $ascii`,
`$boolean $not $exists $type $keys $lookup $append $reverse $sort $distinct $zip $map $filter $reduce $each $sift $single $spread $merge $clone $assert $error`,
`$toMillis $fromMillis $date $dateAdd $dateSub $dateDiff $dateTrunc $dayOfWeek $durationMillis`.

## Rules
- No regex literals, no `$match`, no `$eval`, no `${...}` or `#{...}`.
- `$replace` is literal (no regex, no `$1`).
- Dates are text: a plain date `YYYY-MM-DD` or an instant with a mandatory offset (`2026-12-07T20:47:08Z`, `...+01:00`); never a
  time zone name, never a format picture. Durations are ISO 8601 (`P30D`, `PT36H`). An invalid date is an error, never an
  absent value. `$toMillis` takes an instant only (a plain date is refused); `$dateAdd(date, "P30D")` keeps the type of its input.
  Compare instants with `$toMillis(a) < $toMillis(b)`; `now` has no milliseconds, the date functions return them.
- A missing path gives no value and the task fails: provide a default.
- Variables named `__...` are reserved.
- `formula` and `formulaResult` are required on the block; `formulaResult` is letters, digits, `_`, 60 characters at most,
  and cannot name a reserved variable or a block parameter.

## Bounds (same in validation, dry evaluation and runtime)
2,000 characters; 500 nodes, depth 40; 250 ms; intermediate lists 10,000 items; intermediate text 65,536 characters;
input 1 MB, result 64 KB.

## Two languages, do not mix
Gateway conditions are restricted UEL: `${fortEnjeu == true}` (an operator is required). Business expressions are
JSONata and live only in `flowable:formula`.

Examples: `dossier.fields.montant > 5000 and dossier.fields.pays = "FR"`,
`$sum($map(connectorResult.lignes, function($l){ $l.qty * $l.prix }))`,
`$exists(dossier.fields.score) ? dossier.fields.score : 0`.
