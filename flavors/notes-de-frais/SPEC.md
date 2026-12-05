# Notes de frais : spécification métier

Spec écrite pour cette flavor, sans lien avec un exemple du dépôt. Elle sert aussi de cas de comparaison (agent avec ou sans skills, sans accès au code).

## Acteurs
- **Employé** : soumet une note de frais (nom, e-mail, langue des e-mails FR ou EN, e-mail de son manager, montant en euros, motif, justificatif facultatif).
- **Manager** : approuve ou refuse les notes de son équipe.
- **Direction financière** : approuve ou refuse les notes de plus de 500 EUR, après le manager.
- **Comptabilité** : application externe qui reçoit les notes approuvées (`POST /expenses`) pour remboursement.

## Règles
1. **Barème.** Montant jusqu'à 50 EUR : approuvée automatiquement. De 50 (exclu) à 500 EUR : décision du manager. Au-delà de 500 EUR : décision du manager, puis de la direction financière. Le barème doit pouvoir changer sans modifier le process.
2. **Décision.** Le manager (puis la direction) répond « approuver » ou « refuser ». Un refus, à n'importe quel niveau, clôt la note comme refusée.
3. **Délais du manager.** Au 5e jour ouvrable sans décision, un e-mail de rappel part au manager. Au 10e jour ouvrable sans décision, la note est refusée automatiquement.
4. **Comptabilité.** Une note approuvée est transmise à la comptabilité. Si la comptabilité répond une erreur, la note passe au statut « refusée par la comptabilité » pour reprise manuelle. Une panne réseau est un incident rejouable par un administrateur.
5. **E-mails.** L'employé reçoit un e-mail quand sa note est approuvée et quand elle est refusée, dans la langue qu'il a choisie (FR ou EN). Le manager reçoit le rappel du 5e jour, dans la même langue.
6. **Statuts visibles.** En approbation, refusée, transmise à la comptabilité, refusée par la comptabilité.

## Hors périmètre
Paiement, plafonds par catégorie, TVA, pièces justificatives obligatoires.
