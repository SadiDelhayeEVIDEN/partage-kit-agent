# 1-suivi-mcp : optionnel, dès l'exercice 1

Un « Jira » réduit au minimum, que votre agent alimente par MCP. Vous le lancez le matin et le laissez tourner toute la journée. Au début de chaque tâche, l'agent crée un ticket. À la fin, il y dépose son rapport : ce qu'il a fait, les fichiers modifiés, les tests lancés et ce qui reste à faire. Une page web montre le tout. Elle est vide au départ et se remplit d'un exercice à l'autre, de la TodoList à ShopLegacy.

Rien à installer : Python, Node ou Java suffit, au choix, sans aucune bibliothèque.

## Les trois briques

```
 votre agent ──MCP──▶ B. serveur MCP ──HTTP──▶ A. serveur de tickets ──▶ la page
 (Claude Code,         port 4801                port 4800                  http://127.0.0.1:4800
  OpenCode...)         traduit les outils       stocke les tickets
      ▲                en requêtes
      │
 C. config MCP du projet : l'adresse du serveur MCP, rien d'autre
```

| Brique | Dossier | Rôle | Qui la lance |
|---|---|---|---|
| **A. Serveur de tickets** | `A-serveur-tickets/` | L'API REST, la page web et le fichier des tickets. Il ne sait rien du MCP | Vous, dans un terminal |
| **B. Serveur MCP** | `B-serveur-mcp/` | Il présente trois outils à l'agent et transmet chaque appel au serveur de tickets. Il ne stocke rien | Vous, dans un second terminal |
| **C. Config MCP** | `C-config-mcp/` | Le seul fichier à poser dans votre projet : il dit à l'agent où trouver le serveur MCP | L'agent la lit au démarrage |

Les deux serveurs existent en Python, en Node et en Java. Ils parlent le même langage : vous pouvez prendre le serveur de tickets en Java et le serveur MCP en Python. Le fichier des tickets (`A-serveur-tickets/donnees/tickets.json`) est le même pour les trois langages.

**Lisez les deux serveurs avant de les lancer**, comme toute dépendance. Ils font de 150 à 400 lignes commentées selon le langage et n'écoutent que sur `127.0.0.1` : personne d'autre que vous ne peut les joindre.

## 1. Lancer les deux serveurs

Ouvrez deux terminaux à la racine de ce dossier, et dans chacun lancez une brique dans le langage de votre choix.

| | Terminal 1 : A, serveur de tickets | Terminal 2 : B, serveur MCP |
|---|---|---|
| Python 3.8 ou plus | `python A-serveur-tickets/python/serveur_tickets.py` | `python B-serveur-mcp/python/serveur_mcp.py` |
| Node 18 ou plus | `node A-serveur-tickets/node/serveur-tickets.mjs` | `node B-serveur-mcp/node/serveur-mcp.mjs` |
| Java 11 ou plus | `java A-serveur-tickets/java/ServeurTickets.java` | `java B-serveur-mcp/java/ServeurMcp.java` |

Sous Linux ou macOS, `python3` au lieu de `python`. Java compile le fichier au lancement : comptez quelques secondes.

Ouvrez http://127.0.0.1:4800 : la page est vide. Gardez les deux terminaux visibles. Le second est le plus parlant : il affiche chaque message MCP que l'agent envoie.

## 2. Brancher votre agent

Posez dans votre projet le fichier de votre outil. Il ne contient qu'une adresse, `http://127.0.0.1:4801/mcp`, la même quel que soit le langage des serveurs.

| Outil | Depuis `C-config-mcp/` | Où |
|---|---|---|
| Claude Code | `claude-code/.mcp.json` | `.mcp.json` à la racine du projet. Au lancement, Claude Code demande d'approuver ce serveur : acceptez |
| OpenCode 1 | `opencode/v1/opencode.jsonc` | Le bloc `mcp` dans le `opencode.jsonc` du projet, à côté de `permission` |
| OpenCode 2 | `opencode/v2/opencode.jsonc` | Le bloc `mcp` dans le `opencode.jsonc` du projet, à côté de `permissions` |
| Cline, ligne de commande | `cline/cline_mcp_settings.json` | Fichier global : `~/.cline/data/settings/cline_mcp_settings.json` (fusionnez si vous en avez déjà un). Ou : `cline mcp add suivi-taches http://127.0.0.1:4801/mcp --transport http --yes` |
| Cline, extension | `cline/cline_mcp_settings.json` | Panneau Cline, icône MCP Servers, « Configure MCP Servers » : ajoutez l'entrée sous `mcpServers` |
| Continue, extension | `continue/extension/.continue/mcpServers/suivi-taches.yaml` | Le même chemin dans le projet. Utilisez le mode Agent |
| Continue, ligne de commande | `continue/cli/config.yaml` | Le bloc `mcpServers` dans `~/.continue/config.yaml` |

Le serveur MCP s'appelle `suivi-taches` partout. Ses trois outils :

| Outil | Ce qu'il fait |
|---|---|
| `lister_tickets` | Liste les tickets, avec un filtre facultatif par statut |
| `creer_ticket` | Crée un ticket « en cours » et renvoie son numéro (`TACHE-3`) |
| `rapporter_tache` | Dépose un rapport sur un ticket et le passe en « terminé » (ou au statut indiqué) |

Relancez votre agent, puis vérifiez que le serveur est connecté : `/mcp` dans Claude Code, `opencode mcp list` avec OpenCode, l'onglet MCP Servers de Cline. Dans le terminal 2, vous voyez passer `initialize` puis `tools/list` : l'agent a reçu la liste des outils.

**Pour ne pas valider chaque appel avec Claude Code**, ajoutez `"mcp__suivi-taches__*"` à la liste `allow` de votre `.claude/settings.json` (celui de `1-hooks-et-permissions/`).

## 3. C'est tout : demandez une tâche à l'agent

Rien à ajouter à vos instructions. Le serveur MCP dit lui-même à l'agent quand se servir de ses outils : créer un ticket au début de chaque tâche, déposer un rapport à la fin. Il le dit à deux endroits, en tête de `serveur_mcp.py` (et de ses équivalents Node et Java) :

- le texte `INSTRUCTIONS`, envoyé à l'agent à la connexion (réponse à `initialize`). Claude Code et OpenCode le transmettent au modèle ;
- la description de chaque outil (`OUTILS`, réponse à `tools/list`), que tous les outils transmettent. C'est elle qui suffit pour Cline et Continue.

Retenez la leçon : **un serveur MCP peut donner des consignes à votre agent**, sans que rien n'apparaisse dans vos fichiers d'instructions. C'est une raison de plus pour lire un serveur avant de le brancher.

Si votre agent ne s'en sert pas de lui-même, ajoutez la consigne de `consigne-agent.md` à `CLAUDE.md` ou à `AGENTS.md`.

## Si ça ne marche pas

| Symptôme | Cause probable |
|---|---|
| « Le port 4800 est déjà pris » | Un serveur tourne déjà, ou un autre programme occupe le port. Changez-le : variable `SUIVI_PORT_TICKETS` pour A, `SUIVI_PORT_MCP` pour B, et `SUIVI_URL_TICKETS` pour dire à B où trouver A. Si vous changez le port de B, changez aussi l'adresse dans la config MCP |
| L'agent ne voit pas le serveur MCP | Le serveur B n'est pas lancé, ou l'agent n'a pas été relancé après la pose du fichier. Avec Claude Code : le serveur du projet n'a pas été approuvé (`/mcp`) |
| L'agent dit « Le serveur de tickets ne répond pas » | Le serveur A est arrêté : relancez-le. Les tickets sont conservés dans `donnees/tickets.json` |
| Rien dans le terminal 2 | L'agent passe peut-être par un proxy : vérifiez que `127.0.0.1` figure dans la variable `NO_PROXY` |

Pour repartir de zéro : arrêtez le serveur de tickets et supprimez `A-serveur-tickets/donnees/`.

## Ce qui a été essayé

- Les deux serveurs, dans les trois langages et dans toutes les combinaisons sauf Node avec Java : la session MCP, les cas d'erreur et le fichier partagé (banc d'essai, 3 décembre 2026). Python 3.12 et Node 22 sous Windows, Java 11 dans un conteneur Linux.
- **Claude Code 2.1.335, Windows** : connexion, ticket et rapport, sans rien dans `CLAUDE.md`.
- **En ligne de commande, dans un conteneur Linux, avec un modèle local** : OpenCode 1.19.6 et 2.3.2, Cline 3.0.75, Continue (`cn`) 1.5.47, sans rien dans `AGENTS.md`. Chacun a créé le ticket et déposé le rapport. Continue a oublié le rapport une fois sur trois.
- **Pas essayé** : Java sous Windows, les extensions VS Code (Cline, Continue), la commande `cline mcp add`, l'approbation interactive du `.mcp.json` dans Claude Code.
