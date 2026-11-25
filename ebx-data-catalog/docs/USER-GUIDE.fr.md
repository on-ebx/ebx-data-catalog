# ON EBX Data Catalog — guide de l’utilisateur (résumé)

Mis à jour le 7 octobre 2026. Ce résumé reprend l’essentiel du guide complet, en anglais
([user-guide.html](user-guide.html)), qui détaille chaque écran. Ce que vous voyez dépend de la version installée, du
modèle et de vos droits.

## 1. À quoi sert le catalogue

Il répond à trois questions sans ticket : **où sont les données** dont j’ai besoin, **puis-je m’y fier** et qu’est-ce qui
en dépend, **comment y accéder**. Il vit dans ON EBX : tout ce qu’il montre est une donnée EBX, avec les droits,
l’historique et les workflows d’EBX. Il inventorie les sources (via le module ebx-connectors), mesure les colonnes, trace
le lineage colonne par colonne, détecte les données personnelles, alerte les bons interlocuteurs et ouvre les accès.

## 2. Où le trouver

Choisissez la perspective du catalogue (**Data Catalog** ou **Data marketplace**). Sections principales :

| Section | Contenu | Pour |
|---|---|---|
| **Marketplace** | Accueil, marketplace, produits de données (explorateur), glossaire métier, mes favoris | tous ceux qui cherchent des données |
| **Catalog** | Actifs, colonnes, liens de lineage, sources, domaines | comprendre le patrimoine |
| **Governance** | Demandes d’accès, suggestions d’étiquettes, alertes, étiquettes, profils | stewards, propriétaires, administrateurs |
| **Pipelines** | Jobs, exécutions | ce qui déplace les données |

**L’accueil** montre les comptes (actifs, produits, termes, sources), l’état des analyses des sources, les actifs de
confiance et récents, vos favoris et un lien vers votre boîte de réception. Les chiffres ne portent que sur ce que votre
session peut lire ; un « 500+ » est un minimum, pas un total.

## 3. Trouver des données

**Marketplace › Data marketplace** montre d’abord les produits de données, puis les actifs par domaine. La recherche
comprend vos mots : elle cherche dans les noms, descriptions, propriétaires, étiquettes, colonnes **et le glossaire**
(un synonyme d’un terme trouve les colonnes liées à ce terme). Les puces *Type* et *Domaine* filtrent, le tri se fait par
confiance, popularité, nom ou activité récente. Sur un grand catalogue, la page dessine une première fenêtre (300 cartes
par défaut), le dit avec les comptes, et **Afficher plus** ajoute la suite ; la recherche porte sur tout le catalogue.

Le **score de confiance** (vert à partir de 75, orange à partir de 50) est calculé : documentation, fraîcheur, qualité,
gouvernance.

Les **explorateurs** (Catalog › Assets, Catalog › Sources, Marketplace › Data products) présentent tout l’inventaire,
avec des facettes qui comptent ce que garde chaque valeur, un tri, cartes ou liste. L’**étoile** d’une carte l’épingle dans
**Mes favoris** (200 au plus, personnels ; un favori ne donne aucun accès).

## 4. Comprendre un actif

Le formulaire d’un actif s’organise en onglets : bandeau et compteurs, **Colonnes** (type, terme du glossaire, étiquettes,
taux de valeurs nulles et son historique, dates de profilage, d’analyse et de rafraîchissement), **Lineage** (amont, aval,
impact), **Lineage de bout en bout** (vues parcours, radiale et par attribut), demandes d’accès, alertes. **Aperçu des
données** (droit ADMINISTER) lit un échantillon borné, valeurs sensibles masquées.

**Valeurs de la source.** Le minimum, le maximum et la moyenne d’une colonne ne sont conservés que pour les colonnes numériques et les dates, et seuls le droit steward et au-dessus les voient (avec les valeurs échantillonnées d’une colonne, si l’effacement des échantillons est désactivé) : une colonne texte ne montre jamais sa plus petite ni sa plus grande valeur, ce serait une vraie donnée.

## 5. Demander un accès

Sur la carte d’un actif ou d’un produit : **Request access**, puis le motif, la raison et la durée (pour un produit, le
canal voulu). Le propriétaire des données décide dans sa boîte de réception ; sans accès EBX, l’équipe de gouvernance
décide pour lui, ou il reçoit un **lien d’approbation signé** (page en français ou en anglais, à usage unique, qui
expire). À l’approbation, le catalogue ouvre l’accès sur la source, puis le referme à l’échéance.

## 6. Classer les données

Les étiquettes (données personnelles, paiement…) sont proposées par des règles, par des motifs sur des échantillons ou par
le **modèle de langage**, puis acceptées ou refusées dans la revue de l’actif. Les passes du modèle tournent **en arrière-plan** :
la page affiche « appel 2 sur 5 (34 s) » et un bouton **Annuler** ; gardez la page ouverte pour recevoir les propositions.
En mode **masqué** (le réglage par défaut), aucune vraie lettre ni aucun vrai chiffre d’une valeur n’est envoyé au modèle, seulement sa
forme : sa longueur, a pour une minuscule, A pour une majuscule, 9 pour un chiffre, et les séparateurs (espace, `@`, `.`, `-`, `+`, `_`,
`/`…) tels quels ; `06 12 34 56 78` part sous la forme `99 99 99 99 99`, et `user42@example.fr` sous la forme `aaaa99@aaaaaaa.aa`.
Les significations métier et les termes du glossaire proposés se décident dans leur propre section ; un terme créé ainsi
reste **DRAFT** jusqu’à son approbation.

## 7. Produits de données

**Nouveau produit de données** (explorateur des produits) ouvre un assistant en cinq étapes : identité, actifs membres,
responsables et service, canaux, revue et création (rien n’est enregistré avant la dernière étape). Un produit est offert
par des **ports de sortie** : EBX lui-même, ou une copie publiée (par exemple un schéma Snowflake) avec **Simuler** et
**Publier**. Chaque port a un **contrat de données ODCS** construit à la demande. La section « Comment l’utiliser » du
produit porte les questions auxquelles il répond et ses limites ; un premier jet peut être demandé au modèle de langage,
en arrière-plan.

## 8. Qui peut faire quoi

| Droit | Rôle par défaut | Ouvre |
|---|---|---|
| **CONSUME** | CatalogConsumer | accueil, marketplace et demandes d’accès, explorateurs, glossaire, favoris, vues de lineage, contrats, outils MCP |
| **STEWARD** | CatalogSteward | en plus : revues d’étiquettes et de glossaire, demande de modification du glossaire, modèle de langage sur un actif revu, politiques |
| **OWN** | CatalogOwner | en plus : assistant de création de produit, brouillon d’usage, publication des ports |
| **ADMINISTER** | CatalogAdmin | en plus : gouvernance en masse, aperçu des données, réglages, ingestion OpenLineage |

Un administrateur EBX les donne aux rôles dans la table **Access rights** du dataset `DataCatalog`. Un message « Accès
refusé » nomme le droit manquant et le rôle qui l’a par défaut.

Ce qui passe par le module Connectors s’exécute sous votre propre compte : interroger le modèle de langage demande en plus
le rôle Connectors `ConnectorsOperator` (droit RUN), créer ou modifier les flux d’une source le rôle `ConnectorsDesigner`
(droit MANAGE, qui inclut RUN). Si la connexion de modèle de langage choisie limite ses réponses sous 4 096 jetons (sa
propriété `maxTokens` dans Connectors), la page le dit avant tout appel : « portez le maxTokens de la connexion X à au
moins 4096 ». Sans connexion choisie dans les réglages d’étiquetage, le catalogue prend la connexion par défaut de
Connectors.

## 9. Assistants IA (MCP)

Le serveur MCP `/ebx-data-catalog/rest/mcp` répond aux assistants IA : `catalog_search`, `describe_product`,
`describe_asset`, `explain_term`, `get_lineage`, `check_freshness`, `get_contract`. Lecture seule, métadonnées uniquement,
limitées à ce que vos droits EBX permettent de lire.

Le champ *Concept de l’ontologie* d’un terme du glossaire porte l’IRI du concept qu’il désigne dans une ontologie de
référence ; celui d’un actif, la classe dont la table contient les instances. Texte libre : le catalogue fonctionne sans
l’ontologie. Quand elle est installée (espace `AccelOntologies`, dataset `ReferenceOntologies` par défaut), `explain_term`
et `describe_asset` rendent le concept, ses ancêtres, ses concepts plus étroits, ses synonymes et ses relations, et
`catalog_search` suit un concept nommé par la question et tout ce qui est en dessous : « véhicule » trouve les termes et
les tables rattachés à Voiture ou Camion.

## 10. Langue et clavier

Les écrans suivent la langue de votre session EBX (français ou anglais). Dans la **vue parcours** du lineage : Tab atteint le
graphe, les flèches passent d’un actif à l’autre, **Entrée** ouvre, **Espace** sélectionne, **F** affiche les champs,
**Début** revient à l’actif. Dans la **vue radiale** : les flèches passent d’une carte à l’autre, **Entrée** ou **Espace**
ouvre le détail, **Échap** le ferme, **[** et **]** font tourner les anneaux. Chaque carte et chaque lien nomment leur
origine en toutes lettres et chaque origine a son propre motif de trait.
