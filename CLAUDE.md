# Consignes pour Claude

Ce fichier est lu au démarrage de chaque session. Il porte ce qu'une session nouvelle ne
peut pas deviner et que la précédente a payé pour apprendre.

## La langue

Le projet est **en français** — code, commentaires, messages de commit, libellés, README.
Les commentaires disent *pourquoi*, pas *quoi* : le code dit déjà quoi.

## Branche et pull request

Le propriétaire du dépôt donne ici une permission permanente, qui vaut instruction explicite
au sens de la règle « ne jamais pousser ailleurs sans permission » :

- **Pousser directement sur `main`** ce qui touche `README.md`, `docs/`, `NOTICE`, `core/`,
  `tools/` et les workflows. Ces changements sont vérifiables avant de partir (voir plus bas),
  et une pull request pour une correction de documentation n'apporte rien.
- **Passer par une branche et une pull request** pour tout ce qui touche `app/`.

La raison est concrète, pas cérémonielle : **`:app` ne se compile pas dans le conteneur de
session** — ni Gradle, ni le SDK Android, ni karoo-ext accessible. Un changement dans `app/`
part donc sans avoir jamais été compilé, et le CI est le seul juge. Une PR donne deux choses
qu'une poussée directe ne donne pas : `main` reste vert si le CI tombe, et la session peut
**s'abonner aux événements de la PR** (`subscribe_pr_activity`), ce qui fait remonter les
résultats de CI dans la conversation au lieu d'obliger à les sonder. Il n'existe pas
d'équivalent pour une branche sans PR.

Après fusion, supprimer la branche.

## La copie locale suit GitHub

**Toujours remettre la copie de travail au niveau de GitHub avant d'y toucher**, et de nouveau
après chaque passage du CI : le workflow `captures` commite sur la branche en cours, et une
poussée depuis une copie restée en arrière diverge de ce que GitHub porte — c'est ainsi qu'un
commit a été perdu une fois, écrasé par un `reset` sur la branche distante qu'il n'avait
jamais atteinte.

```bash
git fetch --prune origin
git reset --hard origin/<branche>
```

Après une fusion, la copie passe sur `main` de la même façon, et la branche locale fusionnée
se supprime avec la distante.

## Ce qui se vérifie ici, et ce qui ne s'y vérifie pas

`:core` et `:tools` se compilent et se testent dans le conteneur, sans Gradle, avec le
compilateur Kotlin du cache :

```bash
KC=$(find /root/.gradle/caches -name 'kotlin-compiler-embeddable-2.0.0.jar' | head -1)
SL=$(find /root/.gradle/caches -name 'kotlin-stdlib-2.0.0.jar' | head -1)
AN=$(find /root/.gradle/caches -name 'annotations-13.0.jar' | head -1)
TR=$(find /root/.gradle/wrapper -name 'trove4j-*.jar' | head -1)
java -cp "$KC:$SL:$AN:$TR" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -cp "$SL:$AN" -jvm-target 17 -d /tmp/out $(find core/src/main/kotlin -name '*.kt')
```

Les tests se lancent ensuite avec `org.junit.runner.JUnitCore` et les jars `junit-4.13.2` et
`hamcrest-core-1.3` du même cache. **Faites-le avant de pousser quoi que ce soit dans `core/`.**

`:app` ne se compile pas ici. Ce qui le concerne est donc à relire d'autant plus soigneusement
avant d'être poussé : imports manquants, `when` non exhaustifs et signatures changées ne se
verront qu'au CI.

## Les images du README

Elles sortent du **simulateur**, jamais d'un dessin fait à part. Le workflow `captures` les
régénère à chaque poussée sur `main` touchant l'affichage, et les commite dans
`docs/captures/`. Ne jamais réintroduire une seconde écriture de l'affichage : les anciennes
planches en JavaScript ont dérivé du code et montraient un champ qui n'existait plus.

Les champs arrivent **transparents** — c'est le Karoo qui pose le fond. Les captures sont
aplaties sur `#202224` au moment d'écrire le fichier, jamais avant : les contrôles doivent
continuer de travailler sur l'image telle que le champ la produit.

## Ce qui ne doit jamais entrer dans Git

- **Le jeton GitHub** (`read:packages`, pour karoo-ext sur GitHub Packages). Il vit dans
  `local.properties` ou `~/.gradle/gradle.properties`, **jamais** dans le `gradle.properties`
  du projet, qui est versionné. Un jeton exposé se **révoque**, il ne se supprime pas.
- **Les données cartographiques** — `.pbf`, `.osm`, `.gkmap`. Elles se comptent en centaines
  de méga-octets et se fabriquent par le workflow `fond-de-carte`.
- **La clé de signature.** Elle a été versionnée, avec son mot de passe, tant que le dépôt
  était privé. Il ne l'est plus : la clé des Releases vit dans le secret
  `GUIDAGE_KEYSTORE_B64`, et `*.keystore` est ignoré. Ne jamais l'y réintroduire — le Karoo se
  met à jour tout seul depuis les Releases, si bien qu'une clé publiée donnerait à n'importe
  qui le moyen de pousser un APK que l'appareil accepterait comme le nôtre.

## Attribution

Le fond de carte dérive d'OpenStreetMap, sous ODbL. L'attribution est portée au `NOTICE`, aux
notes de chaque Release, au pied de l'écran de réglages et au README. Ne pas la retirer :
elle est exigée par la licence, et chaque APK redistribue les données.

## Publier

Une version se publie en changeant le fichier `VERSION`, sans la machine du propriétaire :

1. Attendre la demande explicite du propriétaire (« tag », « publie »).
2. Attendre la fin des workflows `build` et `captures` sur `main`, puis remettre la copie
   locale au niveau de `main`.
3. Écrire le nouveau numéro dans `VERSION` (`1.17`, sans « v »). Ce doit être un commit à part,
   nommé « Publie la version 1.17 » : ce sujet est écarté des notes montrées au coureur.
4. Pousser sur `main`. Le workflow `publier` pose le tag, puis lance `build` sur ce tag.
5. Vérifier que la Release existe, avec son APK et son `manifest.json`.

Si le workflow s'arrête en route, relancer son job : il reprend où il en était. En secours, le
propriétaire pose le tag depuis sa machine (voir `docs/developpement.md`) ; `VERSION` est alors
à mettre au même numéro. Le conteneur, lui, ne peut ni pousser un tag, ni lancer un workflow
(403).

Si la carte doit changer, lancer `fond-de-carte` **d'abord** et attendre sa fin : le job `apk`
télécharge la carte au début de son exécution.

Le piège qui suit ne vaut que pour un tag posé à la main : le commit de `VERSION` l'évite,
pourvu que les captures soient finies.

**Ne jamais poser un tag sur un commit « Régénère les captures ».** Ces commits portent
`[skip ci]`, et GitHub applique cette mention aux poussées de tags comme aux autres : la
construction ne partirait pas, aucune Release ne serait créée, et rien ne le signalerait.
Or ce sont précisément eux qui se retrouvent en sommet de `main` juste après une fusion
touchant l'affichage — c'est-à-dire au moment où l'on veut publier.

Tagger le commit de fusion d'avant n'est pas non plus la réponse : les `screenshotUrls` du
manifeste sont figées sur le commit tagué, si bien que la fiche de l'extension montrerait les
captures d'avant le changement. Il faut un commit qui ne porte pas `[skip ci]` **et** qui
contienne les captures à jour — au besoin en poussant d'abord une modification de
documentation, ce qui décale le sommet sans rien changer au code.

**La simple mention suffit.** GitHub cherche cette marque littéralement, n'importe où dans le
message, sans se soucier du contexte : un message qui *parle* de la marque la déclenche. Le
commit qui a consigné le piège ci-dessus a été sauté pour cette raison, et le tag `v1.1.1`
posé dessus avec lui — ni construction, ni Release, et rien pour le dire. En parler dans un
message de commit demande donc une périphrase.

## L'appareil

Karoo 3 uniquement — c'est le seul essayé. Le champ plein écran dispose de **478 × 642 px**,
relevé sur l'appareil, et non des 480 × 800 de l'écran.
