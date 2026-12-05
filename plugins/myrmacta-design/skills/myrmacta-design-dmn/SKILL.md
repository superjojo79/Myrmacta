---
name: myrmacta-design-dmn
description: Concevoir une table de décision DMN pour Myrmacta (routage, éligibilité, tarification) et la tester avec test_decision. À utiliser quand une règle combine plusieurs critères ou change plus souvent que le process.
---

Cible : Myrmacta 0.1.x, serveur MCP `myrmacta` 0.1.x (tools, resources et prompts).

# Concevoir une table de décision DMN

## Quand utiliser une table

Plusieurs critères combinés, plusieurs sorties, règle relisible en tableau par un non-développeur, ou règle qui évolue indépendamment du
process. Pour 2 ou 3 branches sur une seule condition, une passerelle suffit.

## Méthode

1. Lister **entrées** (variables du process ou champs) et **sorties** attendues ; dresser le tableau des cas métier, y compris le cas par défaut.
2. Les colonnes de sortie deviennent des **variables de process** du même nom : elles ne doivent pas porter un nom réservé
   (`dossierId`, `generatedDocumentId`…), pas plus que l'id de la décision.
3. Écrire en **DMN 1.3** (`xmlns="https://www.omg.org/spec/DMN/20191111/MODEL/"`), sans commentaire XML avant `<definitions>`.
4. Prévoir une règle de repli pour que le cas non couvert ne reste pas muet (ou le traiter dans le BPMN).
5. Tester : `test_decision` avec **au moins un cas par sortie** et **un cas qui ne correspond à rien** (jusqu'à 100 cas par appel).
6. Déposer : `deploy_decision_table` (brouillon à publier) ; pour une nouvelle version, `redeploy_decision_table`.

## Branchement

Dans le BPMN : `serviceTask flowable:type="dmn"` avec le champ `decisionTableReferenceKey` = clé du `<decision>`. Pas de `businessRuleTask`.

## Pièges

- Un groupe cité dans une sortie (par exemple un service destinataire) doit exister côté organisation : sinon avertissement à l'import.
- Une table encore en **brouillon** bloque l'import du BPMN qui la référence : publier la DMN (écran « Brouillons à publier »), puis relancer l'import.
- Une table déployée avant le BPMN qui la référence ; sinon `deploy_workflow` signale la référence inactive.
