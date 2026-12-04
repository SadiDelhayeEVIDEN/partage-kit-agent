"""Brique B : le serveur MCP, en Python.

Il traduit les appels d'outils de l'agent en requêtes vers le serveur de tickets (brique A).
Il ne stocke rien lui-même. Le protocole MCP est écrit à la main, sans bibliothèque, pour qu'on
puisse le lire : des messages JSON-RPC reçus en POST sur /mcp (transport « Streamable HTTP »).

Lancement :  python serveur_mcp.py   (Python 3.8 ou plus, aucune dépendance)
L'agent s'y branche à l'adresse  http://127.0.0.1:4801/mcp   (voir C-config-mcp/)

Réglages (variables d'environnement) :
  SUIVI_PORT_MCP     le port (4801 par défaut)
  SUIVI_URL_TICKETS  l'adresse du serveur de tickets (http://127.0.0.1:4800 par défaut)
"""
import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

sys.stdout.reconfigure(encoding="utf-8", errors="replace")  # accents lisibles dans la console Windows

PORT = int(os.environ.get("SUIVI_PORT_MCP", "4801"))
URL_TICKETS = os.environ.get("SUIVI_URL_TICKETS", "http://127.0.0.1:4800").rstrip("/")
VERSIONS = ["2025-11-25", "2025-06-18", "2025-03-26"]  # versions du protocole MCP comprises
STATUTS = ["a_faire", "en_cours", "termine"]

# --- Ce que l'agent reçoit à la connexion (réponse à initialize) ---
# Le client MCP place ce texte dans le contexte de l'agent : c'est lui qui dit à l'agent QUAND se servir des outils.
# Supprimez-le, et l'agent verra les outils sans s'en servir de lui-même.

INSTRUCTIONS = (
    "Ce serveur tient le suivi des tâches de l'utilisateur. Au début de chaque tâche qu'il te confie, "
    "crée un ticket avec creer_ticket, sauf s'il te donne le numéro d'un ticket existant. À la fin, dépose un rapport "
    "avec rapporter_tache : ce qui a été fait, les fichiers modifiés, les tests lancés et leur résultat, ce qui reste à faire. "
    "Si le serveur de tickets ne répond pas, signale-le en une ligne et continue la tâche."
)

# --- Les outils, tels que l'agent les voit (réponse à tools/list) ---

OUTILS = [
    {
        "name": "lister_tickets",
        "description": "Liste les tickets du suivi de tâches, avec leur statut et leur nombre de rapports.",
        "inputSchema": {
            "type": "object",
            "properties": {"statut": {"type": "string", "enum": STATUTS, "description": "Ne garder que ce statut."}},
        },
    },
    {
        "name": "creer_ticket",
        "description": "À appeler au début de chaque tâche que l'utilisateur te confie, sauf s'il te donne le numéro d'un ticket existant. Crée un ticket « en cours » dans son suivi des tâches et renvoie son identifiant (TACHE-n).",
        "inputSchema": {
            "type": "object",
            "properties": {
                "titre": {"type": "string", "description": "La tâche, en une ligne."},
                "description": {"type": "string", "description": "La demande, en quelques phrases."},
            },
            "required": ["titre"],
        },
    },
    {
        "name": "rapporter_tache",
        "description": "À appeler à la fin de chaque tâche. Dépose le rapport sur le ticket (ce qui a été fait, fichiers modifiés, tests lancés et leur résultat, reste à faire) et change son statut (terminé par défaut).",
        "inputSchema": {
            "type": "object",
            "properties": {
                "id": {"type": "string", "description": "L'identifiant du ticket, par exemple TACHE-3."},
                "resume": {"type": "string", "description": "Ce qui a été fait, en quelques phrases."},
                "fichiers_modifies": {"type": "array", "items": {"type": "string"}, "description": "Les fichiers créés ou modifiés."},
                "tests": {"type": "string", "description": "Les tests lancés et leur résultat."},
                "reste_a_faire": {"type": "string", "description": "Ce qui n'est pas fait, ou les points à vérifier."},
                "statut": {"type": "string", "enum": STATUTS, "description": "Le nouveau statut. Par défaut : termine."},
            },
            "required": ["id", "resume"],
        },
    },
]


# --- Les appels au serveur de tickets (brique A) ---

class ErreurTickets(Exception):
    pass


sans_proxy = urllib.request.build_opener(urllib.request.ProxyHandler({}))  # 127.0.0.1 ne passe pas par le proxy de l'entreprise


def appeler_tickets(methode, chemin, corps=None):
    requete = urllib.request.Request(
        URL_TICKETS + chemin, method=methode,
        data=json.dumps(corps).encode("utf-8") if corps is not None else None,
        headers={"Content-Type": "application/json"},
    )
    try:
        with sans_proxy.open(requete, timeout=5) as reponse:
            return json.loads(reponse.read())
    except urllib.error.HTTPError as e:
        try:
            raise ErreurTickets(json.loads(e.read())["erreur"])
        except (ValueError, KeyError):
            raise ErreurTickets(f"Le serveur de tickets a répondu {e.code}.")
    except (urllib.error.URLError, OSError):
        raise ErreurTickets(f"Le serveur de tickets ne répond pas sur {URL_TICKETS} : lancez la brique A (A-serveur-tickets).")


def executer_outil(nom, args):
    """Exécute un outil et renvoie le texte que l'agent lira."""
    if nom == "lister_tickets":
        tickets = appeler_tickets("GET", "/api/tickets")
        if args.get("statut"):
            tickets = [t for t in tickets if t["statut"] == args["statut"]]
        if not tickets:
            return "Aucun ticket."
        return "\n".join(f"{t['id']} [{t['statut']}] {t['titre']} ({len(t['rapports'])} rapport(s))" for t in tickets)
    if nom == "creer_ticket":
        ticket = appeler_tickets("POST", "/api/tickets", {
            "titre": args.get("titre"), "description": args.get("description"), "cree_par": "agent"})
        return f"Ticket {ticket['id']} créé, statut en_cours. À la fin de la tâche, déposez un rapport avec rapporter_tache."
    if nom == "rapporter_tache":
        ticket = appeler_tickets("POST", f"/api/tickets/{urllib.parse.quote(str(args.get('id')))}/rapports", args)
        return f"Rapport ajouté à {ticket['id']}, statut : {ticket['statut']}."
    raise KeyError(nom)


# --- Le protocole MCP : un message JSON-RPC entre, une réponse sort ---

def traiter(message):
    """Renvoie la réponse JSON-RPC, ou None pour une notification (qui n'attend pas de réponse)."""
    methode, params, ident = message.get("method"), message.get("params") or {}, message.get("id")
    if ident is None or methode is None:  # notification (notifications/initialized...) ou réponse du client
        journal(f"<- {methode or 'réponse du client'} (notification, rien à répondre)")
        return None

    if methode == "initialize":
        client = params.get("clientInfo", {})
        version = params.get("protocolVersion") if params.get("protocolVersion") in VERSIONS else VERSIONS[0]
        journal(f"<- initialize : le client {client.get('name', '?')} {client.get('version', '')} se présente (protocole {version})")
        return succes(ident, {
            "protocolVersion": version,
            "capabilities": {"tools": {}},
            "serverInfo": {"name": "suivi-taches", "version": "1.0.0"},
            "instructions": INSTRUCTIONS,
        })
    if methode == "ping":
        return succes(ident, {})
    if methode == "tools/list":
        journal(f"<- tools/list : l'agent demande la liste des outils ({len(OUTILS)} outils envoyés)")
        return succes(ident, {"tools": OUTILS})
    if methode == "tools/call":
        nom, args = params.get("name"), params.get("arguments") or {}
        journal(f"<- tools/call {nom} {abreger(args)}")
        if nom not in [o["name"] for o in OUTILS]:
            return erreur(ident, -32602, f"Outil inconnu : {nom}")
        try:
            texte, en_erreur = executer_outil(nom, args), False
        except ErreurTickets as e:
            texte, en_erreur = str(e), True
        journal(f"   -> {'ERREUR : ' if en_erreur else ''}{texte.splitlines()[0]}")
        return succes(ident, {"content": [{"type": "text", "text": texte}], "isError": en_erreur})

    if methode == "server/discover":
        journal("<- server/discover : le client sonde une révision plus récente du protocole ; ce serveur ne la connaît pas, le client se rabat sur initialize")
    else:
        journal(f"<- {methode} : méthode non prise en charge")
    return erreur(ident, -32601, f"Méthode non prise en charge : {methode}")


def succes(ident, resultat):
    return {"jsonrpc": "2.0", "id": ident, "result": resultat}


def erreur(ident, code, texte):
    return {"jsonrpc": "2.0", "id": ident, "error": {"code": code, "message": texte}}


def abreger(args):
    texte = json.dumps(args, ensure_ascii=False)
    return texte if len(texte) <= 150 else texte[:147] + "..."


def journal(texte):
    print(f"{datetime.now():%H:%M:%S}  {texte}", flush=True)


# --- Le transport HTTP : POST /mcp, réponse en application/json ---

class TransportHttp(BaseHTTPRequestHandler):
    def do_POST(self):
        if self.path.split("?")[0] != "/mcp":
            return self.repondre(404, {"erreur": "Le serveur MCP écoute sur /mcp."})
        origine = self.headers.get("Origin")
        if origine and not origine.startswith(("http://127.0.0.1", "http://localhost")):
            return self.repondre(403, {"erreur": "Origine refusée."})  # une page web ne doit pas piloter le serveur
        try:
            message = json.loads(self.rfile.read(int(self.headers.get("Content-Length") or 0)))
        except json.JSONDecodeError:
            return self.repondre(400, erreur(None, -32700, "Ce n'est pas du JSON."))
        if not isinstance(message, dict):
            return self.repondre(400, erreur(None, -32600, "Un seul message JSON-RPC par requête."))
        reponse = traiter(message)
        if reponse is None:
            self.send_response(202)  # notification bien reçue, pas de corps
            self.send_header("Content-Length", "0")
            self.end_headers()
        else:
            self.repondre(200, reponse)

    def do_GET(self):
        # Pas de flux d'événements serveur vers client : la spécification autorise à répondre 405.
        self.send_response(405)
        self.send_header("Allow", "POST")
        self.send_header("Content-Length", "0")
        self.end_headers()

    do_DELETE = do_GET

    def repondre(self, code, objet):
        corps = json.dumps(objet, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(corps)))
        self.end_headers()
        self.wfile.write(corps)

    def log_message(self, format, *args):
        pass  # le journal MCP ci-dessus est plus parlant que celui de http.server


if __name__ == "__main__":
    try:
        serveur = ThreadingHTTPServer(("127.0.0.1", PORT), TransportHttp)
    except OSError:
        sys.exit(f"Le port {PORT} est déjà pris. Choisissez-en un autre avec la variable SUIVI_PORT_MCP.")
    print(f"Serveur MCP (brique B, Python) : http://127.0.0.1:{PORT}/mcp")
    print(f"Il transmet au serveur de tickets : {URL_TICKETS}")
    print("Ctrl+C pour arrêter.\n")
    try:
        serveur.serve_forever()
    except KeyboardInterrupt:
        pass
