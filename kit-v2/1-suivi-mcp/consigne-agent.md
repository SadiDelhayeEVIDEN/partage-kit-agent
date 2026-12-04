# En secours : la consigne à donner à l'agent

En principe, inutile : le serveur MCP dit lui-même à l'agent quand se servir de ses outils (voir le LISEZ-MOI). Si votre agent ne crée pas de ticket de lui-même, ou oublie le rapport, mettez la consigne dans les instructions du projet : `CLAUDE.md` pour Claude Code, `AGENTS.md` pour les autres outils (ou les règles de `.continue/rules/` pour Continue).

Copiez ce bloc à la fin du fichier :

```markdown
## Suivi des tâches

Le serveur MCP `suivi-taches` tient le suivi de mes demandes.

- Au début de chaque tâche que je te confie, crée un ticket avec `creer_ticket`, sauf si je te donne le numéro d'un ticket existant.
- À la fin, dépose un rapport avec `rapporter_tache` : ce qui a été fait, les fichiers modifiés, les tests lancés et leur résultat, ce qui reste à faire.
- Si le serveur ne répond pas, signale-le en une ligne et continue la tâche.
```
