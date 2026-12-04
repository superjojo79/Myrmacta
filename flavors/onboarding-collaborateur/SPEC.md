# Arrivée d'un collaborateur — spécification métier

Spécification d'origine de la flavor, écrite **sans référence à Myrmacta** : elle décrit le métier, pas la configuration.
La traçabilité règle → artefact est dans `TRACABILITE.md` (écrite à la production de la flavor).

## Contexte

Une entreprise veut automatiser l'arrivée d'un nouveau collaborateur. Trois applications internes exposent une API REST :

- **SIRH** (ressources humaines) : crée la fiche du collaborateur et rend un **matricule**. Authentification par une clé d'API en en-tête.
- **IAM** (comptes et accès) : crée le compte à partir du matricule, accorde l'appartenance à un groupe d'accès, supprime un compte.
  Authentification OAuth2 *client credentials*.
- **ITSM** (service desk) : crée une demande de **poste de travail** et rend un numéro de ticket. Authentification par une clé d'API en en-tête.

Les trois sont fictives dans cette flavor : leurs chemins sont à confirmer à l'installation.

## Acteurs

- **RH** : encodent l'arrivée.
- **Manager** du futur collaborateur : valide l'arrivée.
- **IT** : valide les accès sensibles et traite les incidents techniques.

## Données d'une arrivée

Identité (nom, prénom, e-mail personnel), date d'entrée, fonction, profil (standard, développeur, direction), manager (nom et e-mail),
service. Données **personnelles** : e-mail personnel. Rendus par les applications et jamais saisis : matricule (SIRH), identifiant de compte
(IAM), numéro de ticket du poste de travail (ITSM).

## Déroulé

1. Les RH encodent l'arrivée.
2. Le manager **valide, demande une correction ou refuse**. Correction : retour aux RH, qui corrigent puis renvoient au manager. Refus :
   l'arrivée est close « refusée ».
3. Après validation, le SIRH crée la fiche ; son matricule est conservé.
4. L'IAM crée le compte avec ce matricule.
5. Profil **développeur** ou **direction** : l'IT **valide les accès** et choisit le groupe d'accès à accorder (développeurs, direction) ou
   s'en tient aux accès standard. Profil standard : pas de validation IT.
6. L'ITSM reçoit la demande de poste de travail.
7. L'arrivée est close « terminée ».

## Exceptions

- Si une application répond en erreur, une personne de l'IT choisit **réessayer** ou **abandonner**.
- **Abandon** : ce qui a déjà été créé est défait (suppression du compte IAM, puis de la fiche SIRH) et l'arrivée est close « abandonnée ».

## Règles

- Un profil sensible exige une validation IT avant l'octroi de groupes.
- Le matricule alimente la création du compte et les éventuelles suppressions.
- L'e-mail personnel n'apparaît dans aucune notification ni aucun journal lisible par un non-administrateur.
- Interface en français, anglais disponible.

## Canaux

Saisie par les RH dans l'application ; aucun canal entrant automatique. Aucun document généré.

## Critères d'acceptation (recette)

1. Une arrivée au profil standard va de la saisie à « terminée » sans validation IT, avec matricule, compte et ticket renseignés.
2. Une arrivée au profil développeur s'arrête sur la validation IT, puis se termine après choix du groupe.
3. Un refus du manager clôt l'arrivée sans appeler aucune application.
4. Une erreur de l'IAM propose réessayer ou abandonner ; l'abandon supprime la fiche SIRH déjà créée.
