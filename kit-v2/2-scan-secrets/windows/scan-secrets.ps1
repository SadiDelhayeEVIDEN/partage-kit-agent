# Scan des secrets, à lancer dans VOTRE terminal AVANT d'ouvrir le projet dans un agent.
# Ce qui s'affiche ici reste sur votre poste : l'agent ne le voit pas.
# Usage : copiez ce script à la racine du dépôt à contrôler, placez-vous à cette racine,
#         puis lancez  .\scan-secrets.ps1
# Le script s'ignore lui-même : son nom et son contenu contiennent les mots qu'il cherche.

$motif = 'password|passwd|secret|api[_-]?key|token|credential|private[_-]?key'

Write-Host "`n== 1. Dans les fichiers suivis par Git ==" -ForegroundColor Yellow
git grep -nIiE $motif -- . ':!*.lock' ':!package-lock.json' ':!*scan-secrets.sh' ':!*scan-secrets.ps1'

Write-Host "`n== 2. Fichiers non suivis au nom suspect ==" -ForegroundColor Yellow
git ls-files --others --exclude-standard |
  Select-String -Pattern '\.env|secret|credential|\.pem$|\.key$|\.pfx$' |
  ForEach-Object { $_.Line } |
  Where-Object { $_ -notmatch '(^|/)scan-secrets\.(sh|ps1)$' }

Write-Host "`n== 3. Fichiers d'environnement présents ==" -ForegroundColor Yellow
Get-ChildItem -Recurse -Force -File -Filter '.env*' -ErrorAction SilentlyContinue |
  Where-Object { $_.FullName -notmatch '\\node_modules\\|\\\.git\\' } |
  ForEach-Object { $_.FullName }

Write-Host "`nChaque fichier listé est à protéger par une règle deny, ou à sortir du dépôt." -ForegroundColor Yellow
