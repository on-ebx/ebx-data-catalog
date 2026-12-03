# ON EBX Data Catalog — guide de l’utilisateur (résumé)

Mis à jour le 7 octobre 2026, complété le 1er décembre 2026 (sections 11 à 17 : recherche, qualité des données, surveillance,
contrôle des pipelines, automatisation, envois, certification, usage), puis le 2 décembre 2026 pour la 1.6.0 (source remplie depuis
un fichier OpenLineage, bascule **Cartes** / **Table** du glossaire, nom de la perspective). Ce résumé reprend l’essentiel du guide complet, en anglais
([user-guide.html](user-guide.html)), qui détaille chaque écran. Ce que vous voyez dépend de la version installée, du
modèle et de vos droits.

## 1. À quoi sert le catalogue

Il répond à trois questions sans ticket : **où sont les données** dont j’ai besoin, **puis-je m’y fier** et qu’est-ce qui
en dépend, **comment y accéder**. Il vit dans ON EBX : tout ce qu’il montre est une donnée EBX, avec les droits,
l’historique et les workflows d’EBX. Il inventorie les sources (via le module ebx-connectors), mesure les colonnes, trace
le lineage colonne par colonne, détecte les données personnelles, alerte les bons interlocuteurs et ouvre les accès.

## 2. Où le trouver

Choisissez la perspective du catalogue, **Data Catalogue** (**Data Catalog** en anglais ; une perspective installée avant la 1.6.0
garde son nom, **Data marketplace**). Sections principales :

| Section | Contenu | Pour |
|---|---|---|
| **Marketplace** | Accueil, marketplace, produits de données (explorateur), glossaire métier, mes favoris | tous ceux qui cherchent des données |
| **Catalog** | Actifs, colonnes, liens de lineage, sources, domaines | comprendre le patrimoine |
| **Governance** | Demandes d’accès, suggestions d’étiquettes, alertes, étiquettes, profils | stewards, propriétaires, administrateurs |
| **Pipelines** | Jobs, exécutions | ce qui déplace les données |
| **Qualité des données** | Règles qualité, tickets, tableaux de bord qualité, modèles de règles, relevés de volume et de fraîcheur, usage du catalogue, règles d’automatisation, envois vers les plateformes | stewards (sections 12 à 17) |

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

Le **glossaire métier** (Marketplace › Termes du glossaire) présente les termes en dictionnaire A–Z ; **Cartes** / **Table** en haut
de la page montre les mêmes termes en tableau (terme, définition, responsable, domaine, synonymes), et la page garde ce choix
pour votre utilisateur EBX.

**Ajouter une source** (administrateurs) : **Catalog › New source**, ou **+ Nouvelle source** dans l’explorateur des sources.
Quatre étapes : la **connexion** (une carte par connexion du module Connectors, celles que le catalogue sait scanner
d’abord ; une connexion absente se crée dans Connectors, dans un autre onglet, puis **Rafraîchir la liste** garde la saisie ;
ou **Sans connexion** ; ou **Remplie depuis un fichier OpenLineage** : le fichier, lu dans le navigateur, y attend la création
de la source puis est importé par la page suivante, avec vos droits ; l’espace de noms choisi à l’étape 3 dit quelles tables du
fichier vont à la source, les autres vont à des sources `OL_…` à elles ; le fichier donne tables, colonnes et types, lineage,
jobs, description et propriétaire d’une table quand le catalogue n’en a pas, mais ni les tables qu’aucun job ne touche, ni
valeurs, profil, tags ou aperçu, ni les descriptions de colonnes),
la **description** (nom, identifiant et plateforme proposés d’après la connexion ; l’identifiant ne change plus ensuite), le
**périmètre** (schémas, espaces de travail Power BI ou dataspaces selon la plateforme, espace de noms du lineage, ordres
d’ouverture et de fermeture des accès) et le **récapitulatif**. La page suivante liste les flux créés et propose **Lancer le
premier scan**. **Vue tableau** ouvre la table EBX sans quitter la perspective.

## 4. Comprendre un actif

Le formulaire d’un actif s’organise en onglets : bandeau et compteurs, **Colonnes** (type, terme du glossaire, étiquettes,
taux de valeurs nulles et son historique, dates de profilage, d’analyse et de rafraîchissement), **Lineage** (amont, aval,
impact), **Lineage de bout en bout** (vues parcours, radiale et par attribut), demandes d’accès, alertes.

**Aperçu des données.** L’onglet montre les 20 premières lignes d’une table, quand vous les demandez. Avant toute lecture, il
liste ce qui serait affiché : les colonnes **affichées**, les colonnes **masquées** avec la raison de chaque groupe, et les
colonnes qu’EBX vous cache (comptées, pas nommées). **Afficher les premières lignes** lit les lignes ; les colonnes masquées
sont repliées (**Montrer les colonnes masquées**). **Tableau** ou **Une fiche à la fois** au choix ; **Cacher les valeurs
(partage d’écran)** ne change que l’affichage. Une table de ce référentiel EBX est lue avec **vos propres droits EBX** (tout
lecteur du catalogue) ; une table d’un autre système est lue à la source par sa connexion, ce qui reste réservé aux
administrateurs du catalogue qui sont administrateurs EBX. Une colonne n’est affichée que si elle est classée **Public ou
Interne** et ne porte aucune étiquette sensible ou de donnée personnelle, posée ou en attente de revue ; le reste est masqué
sur le serveur, la valeur n’arrive jamais dans le navigateur. 20 lignes au plus, toujours les premières ; rien n’est stocké ;
chaque aperçu laisse une ligne dans le journal du serveur (qui, quelle table, combien de lignes), jamais une valeur.

**Politiques de gouvernance.** L’onglet liste les règles écrites (conservation, confidentialité, restriction d’usage) dont
l’actif, la colonne ou l’étiquette relève du fait de ses étiquettes, et si chacune est en vigueur aujourd’hui. Les politiques
sont tenues dans la table **Politiques** (menu Gouvernance) et liées aux étiquettes par l’action **Gouvernance en masse**.
C’est un registre pour les personnes : rien n’y est appliqué dans les sources. Quand rien n’est listé, l’onglet dit pourquoi.

**Modèle d’une source.** L’onglet **Modèle** d’une source dessine ses tables telles que le dernier scan les a trouvées : une
carte par table avec ses colonnes, leurs types, la clé primaire (**PK**) et les colonnes qui pointent vers une autre table
(**FK**), les tables d’un schéma dans un même cadre, un trait de la colonne vers la table visée. Un trait en tirets est une
relation **déclarée** par la source et gardée par le scan : clés étrangères d’une base de données (quel que soit le nom des
colonnes, y compris vers un autre schéma), clés étrangères d’un référentiel EBX, champs de référence Salesforce. Un trait en
pointillés est **déduit** des noms de colonnes (une colonne porte le nom de la clé d’une seule autre table) : une aide à la
lecture, que la case **Relations déduites** masque, pour les sources qui ne déclarent rien ou dont le scan ne lit pas encore les
déclarations (base sans contraintes, entrepôt Snowflake, Databricks ou BigQuery, fichiers, topics). Une relation déclarée est
aussi écrite sur la colonne : **Pointe vers** sur sa fiche, `FK → table.colonne` dans l’onglet **Colonnes** de l’actif. Faites glisser le fond pour vous déplacer et le titre d’une table pour la
placer ; **Ajuster**, **Ranger**, zoom et **Plein écran** en haut à droite ; la recherche et la liste des schémas à gauche
(une grande source se dessine schéma par schéma, 80 tables au plus à la fois) ; le détail d’une table ou d’une colonne à
droite, avec **Ouvrir l’actif**. Le diagramme est en lecture seule et ne montre que ce que vous pouvez lire dans le catalogue.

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
| **CONSUME** | CatalogConsumer | accueil, marketplace et demandes d’accès, explorateurs, glossaire, favoris, vues de lineage, contrats, outils MCP ; recherche avec conditions, recherches enregistrées et tableau de bord ; onglet Qualité des données ; enregistrements en échec d’une règle, dans la limite de vos droits sur la table ; demande au contrôle des pipelines ; aperçu des données d’une table de ce référentiel EBX, dans la limite de vos droits EBX ; onglet Modèle d’une source |
| **STEWARD** | CatalogSteward | en plus : revues d’étiquettes et de glossaire, demande de modification du glossaire, modèle de langage sur un actif revu, politiques ; services Qualité des données et Outils du catalogue, page Usage du catalogue ; règles, modèles, tickets, règles d’automatisation, envois ; réponse aux alertes de volume et de fraîcheur |
| **OWN** | CatalogOwner | en plus : assistant de création de produit, brouillon d’usage, publication des ports |
| **ADMINISTER** | CatalogAdmin | en plus : gouvernance en masse, aperçu des données lues à la source, réglages, ingestion OpenLineage ; dimensions de qualité ; règles à condition (XPath) |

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

## 11. Rechercher avec des conditions, garder ses recherches

**Où.** **Marketplace › Recherche** (ou **Catalogue › Table des actifs**, puis **Actions › Rechercher dans le catalogue**), droit CONSUME. La page cherche
parmi les actifs que vous pouvez lire, et seulement eux : « Toutes les conditions doivent être remplies. La recherche ne
porte que sur les actifs que vous pouvez lire. »

**Écrire une requête.** Exemple proposé par la page : `customer kind:table sensitivity:confidential -tag:PII`.

- Les conditions sont séparées par des espaces et doivent **toutes** être remplies ; il n’y a pas de OR.
- Un mot trouve les actifs qui le contiennent ; une expression se met entre guillemets (`"legal entity"`). Majuscules et
  accents ne comptent pas : `qualite` trouve « Qualité ». Les actifs trouvés seulement par le nom d’une de leurs colonnes ou
  par un terme du glossaire viennent après les autres dans la liste.
- Une condition s’écrit `champ:valeur`, sans espace autour des deux-points. Un signe moins devant l’exclut (`-tag:PII`).
- `>`, `>=`, `<`, `<=` comparent des nombres et des dates (`trust>=70`, `updated>2026-11-01`).
- Ni la casse ni les accents ne comptent. Les codes sont ceux qui sont stockés, en anglais : `kind:view`, pas `kind:vue`.

| Champ | Trouve les actifs… | Exemple |
|---|---|---|
| `kind` (ou `type`) | de cette nature | `kind:table` |
| `domain`, `source` (ou `platform`), `owner`, `steward` | dont le domaine, la source, le responsable ou le steward contient la valeur | `domain:Finance` |
| `sensitivity` (ou `classification`), `tag`, `status` | de cette classification, portant cette étiquette, de ce statut | `sensitivity:confidential` |
| `name`, `description` | dont le nom ou la description contient la valeur | `name:customer` |
| `column`, `term`, `cde` | ayant une colonne de ce nom, liée à ce terme du glossaire, ou liée à un terme marqué donnée critique | `term:Company`, `cde:yes` |
| `upstream`, `downstream`, `lineage` | qui alimentent l’actif nommé, qu’il alimente, ou les deux (six liens au plus) | `upstream:Companies` |
| `certified`, `approval` | certifiés ou non ; en attente d’approbation (section 17) | `certified:yes`, `approval:pending` |
| `dq` (ou `quality`), `gate` | de ce statut de qualité, ou dont le score de qualité se compare à un nombre ; de ce mode ou verdict de contrôle des pipelines | `dq:bad`, `dq<85`, `gate:block` |
| `trust`, `rows`, `updated`, `seen` | selon le score de confiance, le nombre de lignes, la date de rafraîchissement ou de dernier scan (`aaaa-mm-jj`) | `rows>1000000` |
| `attr.<clé>` | selon un attribut personnalisé | `attr.region=EU` |

**Ce que la page répond.** « N actif(s) correspondent, sur M que vous pouvez lire. » ; M est le nombre d’actifs examinés pour
cette requête. Les 500 premiers résultats sont affichés. Un avertissement s’ajoute quand la requête n’a pas été lue comme
vous l’attendiez :

| Avertissement | Quand |
|---|---|
| Champ « x » inconnu : cherché comme des mots | le champ n’existe pas |
| … ne compare que des nombres et des dates ; lu comme … | une comparaison sur un champ sans ordre |
| OR ne fait pas partie du langage de recherche : toutes les conditions doivent être remplies ; le mot a été ignoré | la requête contient `OR` |
| Une partie du catalogue ne vous est pas visible : le résultat ne porte que sur ce que vous pouvez lire | une table ou un champ nécessaire vous est masqué |

Une valeur illisible (`trust:abc`) ne lève aucun avertissement : la recherche ne trouve rien.

**Recherches enregistrées.** Dans le panneau **Recherches enregistrées** : lancez la requête, saisissez un nom dans **Nommez
cette recherche**, cochez **Partager avec tout le monde** si besoin, puis **Enregistrer**. Un clic sur une recherche la
relance ; le lien **retirer** supprime les vôtres. Une recherche garde la requête, pas le résultat : elle répond toujours avec
vos droits du moment.

**Mon tableau de bord du catalogue** (**Marketplace › Mon tableau de bord**). Il est personnel et recalculé avec vos
droits à chaque ouverture. Sous **Ajouter un widget** : un **Titre**, un type, une recherche enregistrée, une largeur, puis
**Ajouter**.

| Type | Montre |
|---|---|
| **Un nombre**, **Une liste**, **Une répartition** | le nombre d’actifs d’une recherche enregistrée, ses dix premiers actifs, ou leur répartition (nature, domaine, source, classification, statut de qualité, certification) |
| **Règles de qualité des données par statut** | le nombre de règles de qualité que vous pouvez lire, par statut |
| **Ce qui m’attend** | pour un steward : suggestions à revoir, actifs en attente d’approbation, envois à approuver, tickets de qualité ouverts |

## 12. Règles de qualité des données

Une **règle de qualité** dit ce que les valeurs d’une colonne doivent respecter ; le catalogue mesure la part des
enregistrements qui la respectent. La section de menu **Qualité des données** contient les tables **Règles qualité**,
**Modèles de règles qualité**, **Dimensions de qualité** (sept livrées : Complétude, Validité, Unicité, Conformité,
Cohérence, Exactitude, Actualité), **Tableaux de bord qualité** et **Tickets qualité**. Écrire des règles demande le droit
STEWARD.

**Types de règle.** Une valeur vide passe tous les types sauf le premier.

| Type de règle | Paramètres | Un enregistrement passe quand |
|---|---|---|
| **Obligatoire (non nul)** | aucun | la valeur n’est pas vide |
| **Candidat clé unique** | aucun | aucun autre enregistrement n’a la même valeur |
| **Plage numérique** | Minimum, Maximum, ou les deux | la valeur est un nombre dans la plage |
| **Format / expression régulière** | Expression | la valeur entière respecte l’expression |
| **Liste blanche d’énumération** | Expression : les valeurs, séparées par une barre verticale | la valeur est l’une d’elles |
| **Longueur maximale de chaîne**, **Longueur minimale de chaîne** | Maximum, Minimum | la longueur respecte la limite |
| **Valeur présente dans une colonne de référence** | une seconde colonne | la valeur existe dans cette colonne |
| **Comparaison avec une autre colonne** | une seconde colonne de la même table ; Expression : `<`, `<=`, `>`, `>=`, `!=` ou rien (égalité) | la comparaison est vraie |
| **Date pas plus ancienne que** | Minimum : l’âge maximum en jours | la date n’est pas plus ancienne |
| **Condition XPath EBX** | Expression : la condition que tout enregistrement valide respecte | la condition est vraie. Réservée aux administrateurs |
| **Mesurée par un outil externe** | aucun | le catalogue ne la vérifie pas : son score est saisi ou rapporté |

**Score et statut.** Le score est la part des enregistrements vérifiés qui passent. Chaque règle a une **Cible (%)** (95 par
défaut) et un seuil **Acceptable à partir de (%)** (80 par défaut).

| Statut | Quand |
|---|---|
| **Bon (cible atteinte)** | le score atteint la cible |
| **Acceptable (sous la cible)** | le score est sous la cible et atteint le seuil acceptable |
| **Mauvais (sous le seuil acceptable)** | le score est sous le seuil acceptable |
| **Pas encore exécutée** | la règle n’a pas de score |
| **N’a pas pu s’exécuter** | la dernière exécution a échoué : la règle garde son dernier score et dit pourquoi |

Le score d’une colonne, d’un actif, d’un terme, d’un produit, d’un domaine ou d’un tableau de bord qualité est la moyenne des
scores de ses règles, pondérée par leur criticité (Faible 1, Moyenne 2, Haute 3, Critique 5). Son statut est le pire de ses
règles ; une règle Mauvaise de criticité Faible ou Moyenne n’y compte que comme Acceptable.

**Mesure exacte, partielle ou estimée.** Le champ **Dernière mesure** dit ce que la dernière exécution a fait.

- **Exacte, chaque enregistrement dans EBX** : la colonne appartient à une table EBX de cette instance ; la table est lue une
  fois pour toutes les règles exécutées ensemble.
- **Partielle : les premiers enregistrements dans EBX seulement** : la table dépasse le plafond d’enregistrements
  (2 000 000, sauf réglage de votre administrateur) et le profil ne permet pas de répondre.
- **Estimée à partir du profil et des échantillons** : toute autre colonne. Seuls quatre types s’estiment (obligatoire,
  unique, plage numérique, longueur) ; les autres restent sans score. Sans profil : « Pas encore de profil de cette colonne :
  profilez l’actif, ou mesurez la règle avec un outil externe. »

**Exécuter.** Sélectionnez des actifs, des colonnes, des règles, des modèles ou des tableaux de bord qualité, puis **Actions ›
Qualité des données › Exécuter les règles de qualité** (250 enregistrements sélectionnés au plus, 500 règles par clic). Quand
l’exécution planifiée est en place, chaque règle suit son champ **Exécution** : **Quotidienne**, **Hebdomadaire**,
**Mensuelle**, **Après chaque scan** ou **À la demande** (jamais planifiée).

**Quand une exécution est refusée.** Une règle sur une table EBX est mesurée **avec les droits de celui qui l’exécute**. Une
exécution qui n’a pas tout vu est refusée : rien n’est enregistré, la règle garde son dernier score.

| Réponse | Que faire |
|---|---|
| Non mesurée : vos permissions ne vous permettent pas de lire le champ … de cette table. | Demander à un administrateur, ou attendre l’exécution planifiée |
| Non mesurée : vos permissions masquent le champ … sur certains enregistrements de cette table. | Idem |
| Non mesurée : vos permissions masquent certains enregistrements de cette table, le score serait celui de ce que vous voyez. Un administrateur ou l’exécution planifiée la mesure. | Idem |
| Une règle à condition (XPath) ne s’exécute que pour un administrateur du catalogue, car sa condition peut lire n’importe quel champ. | Un administrateur du catalogue l’exécute |

Créer ou modifier une règle à condition répond à tout autre utilisateur : « Seul un administrateur du catalogue (droit
ADMINISTER) crée ou modifie une règle à condition (XPath) : sa condition peut lire tout champ de la table. »

**Modèles de règles.** Un modèle est une règle écrite une fois, avec des **Termes du glossaire** et des classifications
(étiquettes). Quand il est **Approuvé** et que **Appliquer automatiquement** est coché, le catalogue pose une règle sur chaque
colonne liée à l’un de ses termes ou portant l’une de ses étiquettes, dès l’enregistrement du modèle et à chaque changement
de terme ou d’étiquette d’une colonne. Une colonne qui perd le terme garde sa règle, désactivée (« Désactivée par le
catalogue : la colonne ne porte plus le terme du glossaire ni l’étiquette du modèle de la règle. ») ; elle est réactivée si
le terme revient. Modifiez le modèle, pas ses règles : chaque enregistrement du modèle recopie ses paramètres.

**Écrire la règle en clair.** Écrivez la règle comme nom du modèle (« au plus 35 caractères », « est obligatoire », « sans
doublon », « entre 0 et 100 », « parmi FR, DE, IT », « est une adresse e-mail », « mis à jour depuis moins de 30 jours »),
puis **Actions › Qualité des données › Construire la règle depuis sa description**. Le catalogue en déduit le type et les
paramètres, par des formes fixes, sans modèle de langage. Une phrase non comprise ne change rien.

**Règles du modèle de données EBX.** **Actions › Qualité des données › Importer les règles du modèle de données EBX**, sur des
actifs ou des colonnes d’une table EBX de cette instance : champs obligatoires, longueurs, motifs, bornes numériques et listes
de valeurs deviennent des règles **Imposée par le modèle de données EBX**. Rien n’est créé pour la clé primaire.

## 13. Lire la qualité : onglet, enregistrements en échec, tickets

**L’onglet Qualité des données** figure sur la fiche d’un actif, d’une colonne, d’un domaine, d’un terme du glossaire, d’un
produit de données et d’un tableau de bord qualité. Il est lu avec vos droits, et son contenu est calculé à l’ouverture de
l’onglet, pas à celle de la fiche (« Chargement de la qualité des données de cette fiche… » un instant, **Réessayer** si la demande a échoué). Il montre le score et une phrase (« Atteint ses
cibles de qualité », « Utilisable, sous certaines cibles », « Sous le seuil acceptable sur une règle importante », « Pas
encore de règle de qualité »), **Score dans le temps** (90 jours), **Dernier score par dimension**, pour un actif **Volume et
fraîcheur** et **Contrôle des pipelines**, les **Tickets ouverts**, puis les **Règles**, de la pire à la meilleure (50 au
plus). L’onglet **Score** d’une règle montre son dernier score, **Score au fil des exécutions** et les **Enregistrements en
échec de la dernière exécution**.

**Enregistrements en échec.** Pour une règle mesurée exactement, le catalogue garde les clés des 50 premiers enregistrements
en échec. Ce que vous voyez suit vos droits sur les données :

- un enregistrement que vous ne pouvez pas ouvrir n’est pas nommé, il est compté ;
- la valeur n’est montrée que si vous pouvez lire le champ **et** si la colonne est classée Public ou Interne ; sinon elle
  s’affiche `[MASKED]` ;
- sans droit de lecture sur la table : « Enregistrements en échec : vos droits ne vous permettent pas de lire la table où ils
  se trouvent. »

**Télécharger les N enregistrements en échec (CSV)** (onglet Score, ou **Actions › Qualité des données › Télécharger les
enregistrements en échec**) mesure la règle à nouveau, avec vos droits, sans rien enregistrer ; le fichier suit les mêmes
règles de masquage et laisse de côté les enregistrements que vous ne pouvez pas ouvrir.

**Tickets** (**Qualité des données › Tickets qualité**). Un ticket s’ouvre à la main (**Actions › Qualité des données › Ouvrir
un ticket**, sur des règles), par une règle d’automatisation, ou par le catalogue quand votre administrateur a activé
**Ouvrir un ticket quand une règle devient mauvaise**. Sa priorité vient de la criticité de la règle (Critique : P1) ; il est
affecté au responsable du modèle de la règle, sinon au steward puis au responsable de l’actif, sinon à ceux du domaine.

| Statut | Signifie |
|---|---|
| **Ouvert**, **En cours** | à corriger, en cours de correction |
| **Score rétabli, à vérifier** | une exécution a de nouveau atteint la cible : vérifiez les données, puis passez à Résolu |
| **Résolu**, **Non corrigé (accepté)** | fermé par un steward |

Rien ne ferme un ticket tout seul. Si la règle redevient mauvaise pendant qu’il attend la vérification, il repasse à
**Ouvert**.

**Alertes de qualité.** Quand **Lever des alertes de qualité des données** est activé, une règle qui devient mauvaise lève
l’alerte **Qualité sous le seuil** (une par règle et par jour), et un score qui se rétablit ou bouge lève **Score qualité
modifié**. Sont prévenus les abonnés de la règle, de son modèle et de l’actif, et la personne à qui le ticket est affecté.

## 14. Surveillance du volume et de la fraîcheur

La surveillance suit, pour chaque actif, **le nombre de lignes** et **la date de dernière mise à jour**. Elle est éteinte tant
que votre administrateur n’a pas activé **Surveiller volume et fraîcheur** et planifié l’exécution quotidienne. Un steward
peut observer des actifs tout de suite : **Actions › Qualité des données › Vérifier volume et fraîcheur**.

- **Apprentissage.** Il faut quelques relevés (cinq par défaut) avant qu’une plage attendue existe ; d’ici là l’actif
  affiche **Apprentissage** et rien n’est alerté.
- **Plage attendue.** Elle est centrée sur la médiane des relevés et aussi large que leurs variations habituelles, jamais
  moins de 5 % de la médiane de chaque côté. Un nombre de lignes hors de la plage lève l’alerte **Anomalie de volume**, une
  fois par jour.
- **Fraîcheur.** L’intervalle habituel entre deux mises à jour est appris de la même façon. Un actif qui n’est pas mis à
  jour depuis plus de deux fois cet intervalle lève l’alerte **Anomalie de fraîcheur**, une fois par pause.
- **Déjà en retard.** Une pause qui existait quand la surveillance a commencé n’est pas alertée : « Déjà en retard quand la
  surveillance l’a regardé pour la première fois : signalé ici, sans alerte. »

**Répondre à une alerte.** Dans la table des alertes, sélectionnez les alertes de volume ou de fraîcheur, puis **Actions ›
Qualité des données** :

| Réponse | Effet |
|---|---|
| **Attendu (élargir la plage)** | Volume : le relevé du jour devient le **nouveau niveau confirmé**, les relevés précédents ne comptent plus, la bande de l’actif s’élargit de moitié, et la plage est réapprise à partir de ce jour (aucune alerte de volume tant qu’il n’y a pas assez de relevés : quatre jours de plus avec le réglage par défaut). Fraîcheur : la pause est acceptée jusqu’à la prochaine mise à jour |
| **Vrai problème** | Rien ne change sur l’actif. Volume : une nouvelle alerte chaque jour où le nombre de lignes reste hors de la plage. Fraîcheur : pas de seconde alerte pour la même pause |

Répondez **Attendu** à un changement durable dès que vous le savez : sans réponse, la même anomalie est alertée chaque jour.

## 15. Contrôle des pipelines

Un pipeline peut demander au catalogue, avant de s’exécuter, si une table est en état d’être utilisée. Sur la fiche de
l’actif, section **Porte de pipeline**, un steward règle le champ **Porte de pipeline** : **Désactivée (passe toujours)**,
**Avertir (passe, avec les raisons)** ou **Bloquer (arrêter le pipeline)**, et au besoin **Porte : score qualité minimum
(%)**.

**Les raisons** : une règle de l’actif Mauvaise et de criticité Haute ou Critique ; un score de qualité sous le minimum ; une
anomalie de volume ou de fraîcheur ; un ticket P1 ouvert ou en cours. Sans raison la réponse est **Passe**. Avec une raison :
**Bloqué** en mode Bloquer, **Passe avec avertissements** en mode Avertir, **Passe** en mode Désactivée.

Le bloc **Contrôle des pipelines** de l’onglet Qualité des données montre ce qu’un pipeline entendrait maintenant, et l’appel
à copier, après la ligne « Un pipeline demande avant de s’exécuter ; avec strict=true un blocage répond HTTP 409, et l’étape
échoue : »

    curl -fsS -u $EBX_USER "$EBX/ebx-data-catalog/rest/v1/gate?asset=<asset id>&job=<your-job>&strict=true"

- Le compte appelant doit avoir le droit CONSUME et pouvoir lire l’actif.
- `asset` est l’identifiant de l’actif, ou son nom qualifié s’il est porté par une seule source. Sinon la route répond 409 :
  « Plusieurs sources ont un actif nommé … : désignez-le par son identifiant (`<source>:<nom qualifié>`) ».
- Une règle ou un ticket que le compte ne peut pas lire compte dans le verdict sans être nommé (`reasonsNotVisible`).
- Une demande est enregistrée dans **Vérifications de porte de pipeline** quand le verdict change, ou au plus toutes les
  15 minutes par actif. Un blocage lève l’alerte **Pipeline bloqué par le catalogue**, une fois par jour et par actif.
- **Actions › Outils du catalogue › Vérifier le contrôle des pipelines** lit le verdict d’actifs sélectionnés sans rien
  enregistrer.

## 16. Règles d’automatisation et envois vers les plateformes

**Règles d’automatisation** (**Qualité des données › Règles d’automatisation**, droit STEWARD) : **quand** un événement se
produit, **si** des conditions sont remplies, le catalogue agit. Le **Journal d’automatisation** garde ce que chaque
déclenchement a fait.

| Quand | Si | Actions |
|---|---|---|
| Une colonne est classifiée · Une colonne reçoit un terme du glossaire · Une règle qualité passe sous le seuil · Une règle qualité se rétablit · Une anomalie de volume ou de fraîcheur est levée · Une porte de pipeline bloque | Si la classification est · Si le terme du glossaire est · Si le domaine est · Si la règle est au moins | Mettre la porte de pipeline à · Ouvrir un ticket qualité · Préparer un envoi vers la plateforme · Prévenir · Prévenir le responsable et le steward de l’actif |

Exemple : **Quand** « Une règle qualité passe sous le seuil », **Si la règle est au moins** « Haute », **Mettre la porte de
pipeline à** « Bloquer (arrêter le pipeline) » et **Prévenir le responsable et le steward de l’actif**. Une règle n’agit que
si **Active** est coché, et ne se déclenche jamais à cause de l’action d’une autre règle.

**Envois vers les plateformes.** Un envoi porte vers la plateforme d’une table, sous forme de SQL, ce que le catalogue sait
d’elle : commentaires (descriptions, termes, classification), étiquettes, accès par colonne pour un rôle. **Le catalogue
n’exécute jamais ce SQL** : il le prépare, une seconde personne l’approuve, un administrateur de base de données l’exécute.
PostgreSQL, Snowflake et Databricks sont couverts ; seules les tables reçoivent des instructions, et seules les colonnes de
texte sont masquées (les autres sont listées « NOT MASKED »).

- **Préparer** : sélectionnez des actifs ou des sources, puis **Actions › Outils du catalogue › Préparer un envoi vers la
  plateforme**. L’envoi apparaît dans **Qualité des données › Envois vers les plateformes** au statut **À approuver**.
- **Décider** : sélectionnez les envois, puis **Actions › Outils du catalogue › Approuver** ou **Rejeter**. Celui qui a
  préparé l’envoi ne le décide pas (« vous l’avez préparé (ou avez modifié son SQL en dernier) : un autre steward
  l’approuve »), ni celui qui a écrit ou modifié en dernier la règle d’automatisation qui l’a préparé.
- Le statut ne change que par ces deux actions ; modifier le SQL, le titre, la source, l’actif, le rôle ou le contenu d’un
  envoi approuvé le renvoie à l’approbation.
- Sans rôle, un envoi n’écrit rien sur les accès.

## 17. Certification, intégration, profil des valeurs, lignage suggéré, usage

Ces actions sont dans **Actions › Outils du catalogue**, sur les actifs sélectionnés (250 au plus), avec le droit STEWARD.

- **Certifier** marque l’actif comme certifié par vous pour 12 mois ; **Retirer la certification** l’annule. La
  certification expire d’elle-même à sa date de fin. Un actif certifié porte la pastille **Certifié** dans les résultats de
  recherche.
- **Approuver l’intégration**, **Rejeter l’intégration** : quand **Les nouveaux actifs attendent un steward** est coché dans
  les paramètres de gouvernance, tout nouvel actif est **En attente d’un steward**. Un actif rejeté est déprécié.
- **Profiler valeurs et motifs** lit une table EBX de cette instance, avec vos droits, et ajoute au profil du jour de chaque
  colonne ses motifs et ses valeurs les plus fréquentes. Les valeurs les plus fréquentes ne sont gardées que pour les colonnes
  classées Public ou Interne, et seuls les stewards les voient.
- **Suggérer le lignage manquant** propose des liens entre colonnes qui portent le même terme du glossaire, ou le même nom
  et un type compatible. Un lien suggéré est inactif : il n’est pas dessiné. Dans **Catalogue › Liens de lineage**,
  sélectionnez-les puis **Actions › Outils du catalogue › Confirmer** ou **Rejeter**.

**Usage du catalogue** (**Qualité des données › Usage du catalogue**, droit STEWARD) compare les 30 derniers jours aux
30 précédents et montre 12 semaines d’activité : pages consultées, demandes d’accès, tickets de qualité, alertes,
suggestions d’étiquettes décidées, actifs les plus consultés. L’enregistrement des pages consultées est un choix de votre
administrateur, désactivé par défaut ; la page le dit alors : « Les pages consultées ne sont pas enregistrées sur ce serveur
(ebx.catalog.usage.recordViews désactivé) : vues et lecteurs sont à zéro. » Un actif que vous ne pouvez pas lire est compté,
pas nommé.

## 18. Évolutions de structure prévues

Concevoir des tables et des colonnes qu’une source n’a pas encore, les faire approuver par un autre steward, et remettre à l’équipe
qui possède la plateforme de quoi les construire. **Le catalogue n’exécute jamais le DDL** : l’équipe de la plateforme le fait,
avec ses propres outils et migrations.

- **Ouvrir une évolution** : **Catalogue › Évolutions de structure prévues**, **+** ; ou **Prévoir des tables ou des colonnes sur
  cette source…** dans l’onglet **Modèle** d’une source (stewards). Un titre, la source, pourquoi. La plateforme de la source donne
  le dialecte : Snowflake, PostgreSQL, Databricks ou H2.
- **Ajouter ses lignes** (onglet **Tables et colonnes**) : une ligne **Nouvelle table** (schéma, table, description, sensibilité,
  responsable), puis une ligne **Nouvelle colonne** par colonne avec le même schéma et la même table : type et longueur ou
  précision, ou un type natif écrit tel quel ; nullable, clé primaire ; **Pointe vers** la table visée ; nom métier, description,
  terme du glossaire, sensibilité. Une nouvelle colonne sur une table que la source a déjà devient un `ALTER TABLE`.
- **Vérifier** : l’onglet **DDL et fichiers** dit ce qui bloque encore l’approbation, les noms que le scan rapportera, et montre le
  DDL. Un nom simple est écrit comme la plateforme écrit un nom non cité (majuscules sur Snowflake et H2, minuscules sur PostgreSQL
  et Databricks) ; un autre nom est gardé tel quel, entre guillemets.
- **Approuver** : dans la liste, **Actions › Outils du catalogue › Approuver** (ou **Rejeter**), par un autre steward que l’auteur,
  et seulement sans problème. Modifier une évolution ou une de ses lignes la remet en brouillon et vous en fait l’auteur ; les
  lignes d’une évolution approuvée sont verrouillées.
- **Livrer** : **DDL, dbt et contrat** donne le DDL (`.sql`), un schéma dbt (`.dbt.yml`) et un contrat ODCS v3 (`.odcs.yaml`) ;
  remettez-les à l’équipe de la plateforme, puis **Marquer comme livrée**. Dans l’onglet **Modèle**, les tables prévues sont
  dessinées en tirets, les colonnes prévues en italique avec un **+**.

## 19. Déplacer la configuration du catalogue vers un autre environnement

Ce qu’une équipe construit à la main dans le catalogue d’un environnement (développement, recette) peut être déplacé vers un autre
(production), élément par élément, par les écrans **Exporter pour un autre environnement** et **Importer depuis un autre
environnement** d’ebx-connectors. Le catalogue répond avec les droits de l’appelant et demande le droit **ADMINISTER** du catalogue.

- **Ce qui se déplace** : personnes, politiques, attributs personnalisés, domaines, étiquettes, termes du glossaire, dimensions,
  modèles et règles de qualité, tableaux de bord qualité, sources du catalogue, produits de données avec leurs ports de sortie (et
  les champs publiés de chaque port), règles d’automatisation, workflows de processus ajoutés par un administrateur, et les trois
  lignes de réglages (étiquetage, gouvernance, score de confiance).
- **Ce qui ne se déplace jamais** : ce que trouvent ou mesurent les scans et les exécutions (actifs, colonnes, lignage, jobs,
  profils, échantillons, scores, alertes, tickets…), les suggestions, les demandes d’accès, l’historique d’usage et d’audit, les
  favoris, recherches et tableaux de bord de chacun, les évolutions de structure prévues (déplacez plutôt leurs fichiers DDL, dbt
  et contrat) et la table des droits d’accès.
- **Clés** : un élément est nommé par une clé métier identique partout (un code, l’identifiant d’une source, `produit|code du
  port` pour un port, `colonne|nom de la règle` pour une règle) ; un élément qui en désigne un autre le fait par cette clé, jamais
  par un numéro.
- **Une source** dépend de sa connexion et de ses flux Connectors : importez d’abord la section ebx-connectors. Les actifs et
  colonnes désignés restent tels quels ; si la cible ne les a pas encore scannés, la vérification le signale. L’option
  **dataspaces** déplace les clés des actifs EBX vers le dataspace de la cible.
- **Non déplacés, à régler sur la cible** : les numéros de mappings Connectors d’un port, l’adresse de la page d’approbation et
  le secret de signature des liens.
- **Vérifier avant d’importer** : la vérification n’écrit rien et dit, élément par élément, créé, mis à jour, inchangé, conservé
  (*garder l’existant*, actif par défaut) ou refusé avec la raison. Un élément dont les données ont été modifiées dans le fichier
  après l’export est importé tel que modifié, avec un avertissement dans la vérification. L’import écrit tout en une fois : si une
  écriture échoue, rien n’est écrit.
