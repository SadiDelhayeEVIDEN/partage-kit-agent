#!/usr/bin/env bash
# Scan des secrets, à lancer dans VOTRE terminal AVANT d'ouvrir le projet dans un agent.
# Ce qui s'affiche ici reste sur votre poste : l'agent ne le voit pas.
# Usage : copiez ce script à la racine du dépôt à contrôler, placez-vous à cette racine,
#         puis lancez  bash scan-secrets.sh
# Le script s'ignore lui-même : son nom et son contenu contiennent les mots qu'il cherche.

MOTIF='password|passwd|secret|api[_-]?key|token|credential|private[_-]?key'

printf '\n== 1. Dans les fichiers suivis par Git ==\n'
git grep -nIiE "$MOTIF" -- . ':!*.lock' ':!package-lock.json' ':!*scan-secrets.sh' ':!*scan-secrets.ps1'

printf '\n== 2. Fichiers non suivis au nom suspect ==\n'
git ls-files --others --exclude-standard | grep -iE '\.env|secret|credential|\.pem$|\.key$|\.pfx$' \
  | grep -vE '(^|/)scan-secrets\.(sh|ps1)$'

printf '\n== 3. Fichiers d'"'"'environnement présents ==\n'
find . -name '.env*' -type f -not -path './node_modules/*' -not -path './.git/*'

printf '\nChaque fichier listé est à protéger par une règle deny, ou à sortir du dépôt.\n'
