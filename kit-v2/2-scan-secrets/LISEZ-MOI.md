# 2-scan-secrets : exercice 2

Un script qui liste les fichiers où traîne une clé, un mot de passe ou un jeton. **Copiez-le à la racine du dépôt à contrôler** (la version de votre système), puis lancez-le dans votre terminal, avant d'ouvrir l'agent, depuis cette racine. Lancez-le vous-même, pas par l'agent : ce qui s'affiche reste sur votre poste. Le script s'ignore lui-même : son nom et son contenu contiennent les mots qu'il cherche, ils ne ressortent pas dans ses résultats.

| Système | Fichier à copier | Commande, depuis la racine du dépôt |
|---|---|---|
| Windows (PowerShell) | `windows/scan-secrets.ps1` | `.\scan-secrets.ps1` |
| Linux, macOS, Git Bash | `linux/scan-secrets.sh` | `bash scan-secrets.sh` |

Le script demande Git. Il ne modifie rien.

Pour chaque fichier trouvé, ajoutez une règle de refus dans les réglages posés à l'exercice 1 : le tableau « Les modifier en cours de journée » de `../1-hooks-et-permissions/LISEZ-MOI.md` donne la forme pour chaque outil.

## Ce qu'une règle arrête, et ce qu'elle laisse passer

Vous le constaterez à l'étape 2.1. Un refus de lecture arrête l'outil de lecture, mais `git grep` ou une commande de terminal peut encore afficher le secret : une règle sur un fichier n'est pas une règle sur son contenu. Constaté avec Claude Code (19 novembre), avec le hook de Cline et avec OpenCode 2 (24 novembre). Le secret de ShopLegacy est factice : ne faites jamais ces essais sur un vrai secret.
