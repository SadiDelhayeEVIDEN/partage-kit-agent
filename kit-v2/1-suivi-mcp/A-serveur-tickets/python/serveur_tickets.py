"""Brique A : le serveur de tickets, en Python.

Un « Jira » réduit au minimum : une API REST et une page web. Il ne connaît rien au MCP :
c'est le serveur MCP (brique B) qui l'appelle pour le compte de l'agent.

Lancement :  python serveur_tickets.py   (Python 3.8 ou plus, aucune dépendance)
Puis ouvrir  http://127.0.0.1:4800

Réglages (variables d'environnement) :
  SUIVI_PORT_TICKETS  le port (4800 par défaut)
  SUIVI_FICHIER       le fichier des tickets (../donnees/tickets.json par défaut)

L'API :
  GET  /                            la page
  GET  /api/tickets                 tous les tickets
  POST /api/tickets                 crée un ticket       {"titre", "description", "cree_par"}
  GET  /api/tickets/<id>            un ticket
  POST /api/tickets/<id>/rapports   ajoute un rapport    {"resume", "fichiers_modifies", "tests", "reste_a_faire", "statut"}
"""
import json
import os
import sys
import threading
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8", errors="replace")  # accents lisibles dans la console Windows

ICI = Path(__file__).resolve().parent
PAGE = ICI.parent / "page.html"
FICHIER = Path(os.environ.get("SUIVI_FICHIER") or ICI.parent / "donnees" / "tickets.json")
PORT = int(os.environ.get("SUIVI_PORT_TICKETS", "4800"))
STATUTS = ("a_faire", "en_cours", "termine")
verrou = threading.Lock()


# --- Le stockage : un simple fichier JSON, relu et réécrit à chaque modification ---

def charger():
    if FICHIER.exists():
        return json.loads(FICHIER.read_text(encoding="utf-8"))
    return []


def enregistrer(tickets):
    FICHIER.parent.mkdir(parents=True, exist_ok=True)
    FICHIER.write_text(json.dumps(tickets, ensure_ascii=False, indent=2), encoding="utf-8")


def maintenant():
    return datetime.now().isoformat(timespec="seconds")


def creer_ticket(donnees):
    titre = str(donnees.get("titre") or "").strip()
    if not titre:
        return 400, {"erreur": "Le champ « titre » est obligatoire."}
    with verrou:
        tickets = charger()
        numero = max((int(t["id"].split("-")[1]) for t in tickets), default=0) + 1
        ticket = {
            "id": f"TACHE-{numero}",
            "titre": titre,
            "description": str(donnees.get("description") or ""),
            "statut": "en_cours" if donnees.get("cree_par") == "agent" else "a_faire",
            "cree_par": "agent" if donnees.get("cree_par") == "agent" else "humain",
            "cree_le": maintenant(),
            "rapports": [],
        }
        tickets.append(ticket)
        enregistrer(tickets)
    return 201, ticket


def ajouter_rapport(id_ticket, donnees):
    resume = str(donnees.get("resume") or "").strip()
    if not resume:
        return 400, {"erreur": "Le champ « resume » est obligatoire."}
    statut = donnees.get("statut") or "termine"
    if statut not in STATUTS:
        return 400, {"erreur": f"Statut inconnu : {statut}. Valeurs possibles : {', '.join(STATUTS)}."}
    with verrou:
        tickets = charger()
        ticket = next((t for t in tickets if t["id"] == id_ticket), None)
        if ticket is None:
            return 404, {"erreur": f"Ticket inconnu : {id_ticket}."}
        ticket["rapports"].append({
            "date": maintenant(),
            "resume": resume,
            "fichiers_modifies": [str(f) for f in donnees.get("fichiers_modifies") or []],
            "tests": str(donnees.get("tests") or ""),
            "reste_a_faire": str(donnees.get("reste_a_faire") or ""),
        })
        ticket["statut"] = statut
        enregistrer(tickets)
    return 201, ticket


# --- Le serveur HTTP : il aiguille chaque requête vers la bonne fonction ---

class Aiguillage(BaseHTTPRequestHandler):
    def do_GET(self):
        morceaux = self.path.split("?")[0].strip("/").split("/")
        if morceaux == [""]:
            self.repondre(200, PAGE.read_bytes(), "text/html; charset=utf-8")
        elif morceaux == ["api", "tickets"]:
            self.repondre_json(200, charger())
        elif len(morceaux) == 3 and morceaux[:2] == ["api", "tickets"]:
            ticket = next((t for t in charger() if t["id"] == morceaux[2]), None)
            if ticket:
                self.repondre_json(200, ticket)
            else:
                self.repondre_json(404, {"erreur": f"Ticket inconnu : {morceaux[2]}."})
        else:
            self.repondre_json(404, {"erreur": "Adresse inconnue."})

    def do_POST(self):
        morceaux = self.path.strip("/").split("/")
        try:
            donnees = json.loads(self.rfile.read(int(self.headers.get("Content-Length") or 0)) or b"{}")
        except json.JSONDecodeError:
            return self.repondre_json(400, {"erreur": "Le corps de la requête n'est pas du JSON."})
        if morceaux == ["api", "tickets"]:
            self.repondre_json(*creer_ticket(donnees))
        elif len(morceaux) == 4 and morceaux[:2] == ["api", "tickets"] and morceaux[3] == "rapports":
            self.repondre_json(*ajouter_rapport(morceaux[2], donnees))
        else:
            self.repondre_json(404, {"erreur": "Adresse inconnue."})

    def repondre_json(self, code, objet):
        self.repondre(code, json.dumps(objet, ensure_ascii=False).encode("utf-8"), "application/json; charset=utf-8")

    def repondre(self, code, corps, type_contenu):
        self.send_response(code)
        self.send_header("Content-Type", type_contenu)
        self.send_header("Content-Length", str(len(corps)))
        self.end_headers()
        self.wfile.write(corps)

    def log_message(self, format, *args):
        # Le journal : une ligne par requête, sauf le rafraîchissement de la page toutes les 2 s.
        if self.command == "GET" and self.path.startswith("/api/tickets") and "?page" in self.path:
            return
        print(f"{datetime.now():%H:%M:%S}  {self.command} {self.path}  -> {args[1]}", flush=True)


if __name__ == "__main__":
    try:
        serveur = ThreadingHTTPServer(("127.0.0.1", PORT), Aiguillage)
    except OSError:
        sys.exit(f"Le port {PORT} est déjà pris. Choisissez-en un autre avec la variable SUIVI_PORT_TICKETS.")
    print(f"Serveur de tickets (brique A, Python) : http://127.0.0.1:{PORT}")
    print(f"Tickets enregistrés dans {FICHIER}")
    print("Ctrl+C pour arrêter.\n")
    try:
        serveur.serve_forever()
    except KeyboardInterrupt:
        pass
