// Brique B : le serveur MCP, en Node.
//
// Il traduit les appels d'outils de l'agent en requêtes vers le serveur de tickets (brique A).
// Il ne stocke rien lui-même. Le protocole MCP est écrit à la main, sans bibliothèque, pour qu'on
// puisse le lire : des messages JSON-RPC reçus en POST sur /mcp (transport « Streamable HTTP »).
//
// Lancement :  node serveur-mcp.mjs   (Node 18 ou plus, aucune dépendance)
// L'agent s'y branche à l'adresse  http://127.0.0.1:4801/mcp   (voir C-config-mcp/)
//
// Réglages (variables d'environnement) :
//   SUIVI_PORT_MCP     le port (4801 par défaut)
//   SUIVI_URL_TICKETS  l'adresse du serveur de tickets (http://127.0.0.1:4800 par défaut)
import { createServer } from "node:http";

const PORT = Number(process.env.SUIVI_PORT_MCP || 4801);
const URL_TICKETS = (process.env.SUIVI_URL_TICKETS || "http://127.0.0.1:4800").replace(/\/+$/, "");
const VERSIONS = ["2025-11-25", "2025-06-18", "2025-03-26"];  // versions du protocole MCP comprises
const STATUTS = ["a_faire", "en_cours", "termine"];

// --- Ce que l'agent reçoit à la connexion (réponse à initialize) ---
// Le client MCP place ce texte dans le contexte de l'agent : c'est lui qui dit à l'agent QUAND se servir des outils.
// Supprimez-le, et l'agent verra les outils sans s'en servir de lui-même.

const INSTRUCTIONS =
  "Ce serveur tient le suivi des tâches de l'utilisateur. Au début de chaque tâche qu'il te confie, " +
  "crée un ticket avec creer_ticket, sauf s'il te donne le numéro d'un ticket existant. À la fin, dépose un rapport " +
  "avec rapporter_tache : ce qui a été fait, les fichiers modifiés, les tests lancés et leur résultat, ce qui reste à faire. " +
  "Si le serveur de tickets ne répond pas, signale-le en une ligne et continue la tâche.";

// --- Les outils, tels que l'agent les voit (réponse à tools/list) ---

const OUTILS = [
  {
    name: "lister_tickets",
    description: "Liste les tickets du suivi de tâches, avec leur statut et leur nombre de rapports.",
    inputSchema: {
      type: "object",
      properties: { statut: { type: "string", enum: STATUTS, description: "Ne garder que ce statut." } },
    },
  },
  {
    name: "creer_ticket",
    description: "À appeler au début de chaque tâche que l'utilisateur te confie, sauf s'il te donne le numéro d'un ticket existant. Crée un ticket « en cours » dans son suivi des tâches et renvoie son identifiant (TACHE-n).",
    inputSchema: {
      type: "object",
      properties: {
        titre: { type: "string", description: "La tâche, en une ligne." },
        description: { type: "string", description: "La demande, en quelques phrases." },
      },
      required: ["titre"],
    },
  },
  {
    name: "rapporter_tache",
    description: "À appeler à la fin de chaque tâche. Dépose le rapport sur le ticket (ce qui a été fait, fichiers modifiés, tests lancés et leur résultat, reste à faire) et change son statut (terminé par défaut).",
    inputSchema: {
      type: "object",
      properties: {
        id: { type: "string", description: "L'identifiant du ticket, par exemple TACHE-3." },
        resume: { type: "string", description: "Ce qui a été fait, en quelques phrases." },
        fichiers_modifies: { type: "array", items: { type: "string" }, description: "Les fichiers créés ou modifiés." },
        tests: { type: "string", description: "Les tests lancés et leur résultat." },
        reste_a_faire: { type: "string", description: "Ce qui n'est pas fait, ou les points à vérifier." },
        statut: { type: "string", enum: STATUTS, description: "Le nouveau statut. Par défaut : termine." },
      },
      required: ["id", "resume"],
    },
  },
];

// --- Les appels au serveur de tickets (brique A) ---
// Le fetch de Node ignore les variables de proxy : 127.0.0.1 ne passe pas par le proxy de l'entreprise.

class ErreurTickets extends Error {}

async function appelerTickets(methode, chemin, corps) {
  let reponse;
  try {
    reponse = await fetch(URL_TICKETS + chemin, {
      method: methode,
      headers: { "Content-Type": "application/json" },
      body: corps === undefined ? undefined : JSON.stringify(corps),
      signal: AbortSignal.timeout(5000),
    });
  } catch {
    throw new ErreurTickets(`Le serveur de tickets ne répond pas sur ${URL_TICKETS} : lancez la brique A (A-serveur-tickets).`);
  }
  const donnees = await reponse.json().catch(() => ({}));
  if (!reponse.ok) throw new ErreurTickets(donnees.erreur || `Le serveur de tickets a répondu ${reponse.status}.`);
  return donnees;
}

// Exécute un outil et renvoie le texte que l'agent lira.
async function executerOutil(nom, args) {
  if (nom === "lister_tickets") {
    let tickets = await appelerTickets("GET", "/api/tickets");
    if (args.statut) tickets = tickets.filter(t => t.statut === args.statut);
    if (!tickets.length) return "Aucun ticket.";
    return tickets.map(t => `${t.id} [${t.statut}] ${t.titre} (${t.rapports.length} rapport(s))`).join("\n");
  }
  if (nom === "creer_ticket") {
    const ticket = await appelerTickets("POST", "/api/tickets", { titre: args.titre, description: args.description, cree_par: "agent" });
    return `Ticket ${ticket.id} créé, statut en_cours. À la fin de la tâche, déposez un rapport avec rapporter_tache.`;
  }
  if (nom === "rapporter_tache") {
    const ticket = await appelerTickets("POST", `/api/tickets/${encodeURIComponent(String(args.id))}/rapports`, args);
    return `Rapport ajouté à ${ticket.id}, statut : ${ticket.statut}.`;
  }
}

// --- Le protocole MCP : un message JSON-RPC entre, une réponse sort ---

// Renvoie la réponse JSON-RPC, ou null pour une notification (qui n'attend pas de réponse).
async function traiter(message) {
  const { method: methode, id: ident } = message;
  const params = message.params || {};
  if (ident === undefined || ident === null || !methode) {  // notification (notifications/initialized...) ou réponse du client
    journal(`<- ${methode || "réponse du client"} (notification, rien à répondre)`);
    return null;
  }

  if (methode === "initialize") {
    const client = params.clientInfo || {};
    const version = VERSIONS.includes(params.protocolVersion) ? params.protocolVersion : VERSIONS[0];
    journal(`<- initialize : le client ${client.name || "?"} ${client.version || ""} se présente (protocole ${version})`);
    return succes(ident, {
      protocolVersion: version,
      capabilities: { tools: {} },
      serverInfo: { name: "suivi-taches", version: "1.0.0" },
      instructions: INSTRUCTIONS,
    });
  }
  if (methode === "ping") return succes(ident, {});
  if (methode === "tools/list") {
    journal(`<- tools/list : l'agent demande la liste des outils (${OUTILS.length} outils envoyés)`);
    return succes(ident, { tools: OUTILS });
  }
  if (methode === "tools/call") {
    const nom = params.name;
    const args = params.arguments || {};
    journal(`<- tools/call ${nom} ${abreger(args)}`);
    if (!OUTILS.some(o => o.name === nom)) return erreur(ident, -32602, `Outil inconnu : ${nom}`);
    let texte, enErreur = false;
    try {
      texte = await executerOutil(nom, args);
    } catch (e) {
      if (!(e instanceof ErreurTickets)) throw e;
      texte = e.message;
      enErreur = true;
    }
    journal(`   -> ${enErreur ? "ERREUR : " : ""}${texte.split("\n")[0]}`);
    return succes(ident, { content: [{ type: "text", text: texte }], isError: enErreur });
  }

  if (methode === "server/discover") journal("<- server/discover : le client sonde une révision plus récente du protocole ; ce serveur ne la connaît pas, le client se rabat sur initialize");
  else journal(`<- ${methode} : méthode non prise en charge`);
  return erreur(ident, -32601, `Méthode non prise en charge : ${methode}`);
}

function succes(ident, resultat) {
  return { jsonrpc: "2.0", id: ident, result: resultat };
}

function erreur(ident, code, texte) {
  return { jsonrpc: "2.0", id: ident, error: { code, message: texte } };
}

function abreger(args) {
  const texte = JSON.stringify(args);
  return texte.length <= 150 ? texte : texte.slice(0, 147) + "...";
}

function journal(texte) {
  console.log(`${new Date().toLocaleTimeString("fr-FR")}  ${texte}`);
}

// --- Le transport HTTP : POST /mcp, réponse en application/json ---

function repondre(res, code, objet) {
  const corps = objet === undefined ? "" : JSON.stringify(objet);
  res.writeHead(code, { "Content-Type": "application/json", "Content-Length": Buffer.byteLength(corps) });
  res.end(corps);
}

const serveur = createServer(async (req, res) => {
  if (req.url.split("?")[0] !== "/mcp") return repondre(res, 404, { erreur: "Le serveur MCP écoute sur /mcp." });
  if (req.method !== "POST") {
    // Pas de flux d'événements serveur vers client : la spécification autorise à répondre 405.
    res.writeHead(405, { Allow: "POST", "Content-Length": 0 });
    return res.end();
  }
  const origine = req.headers.origin;
  if (origine && !/^http:\/\/(127\.0\.0\.1|localhost)/.test(origine)) {
    return repondre(res, 403, { erreur: "Origine refusée." });  // une page web ne doit pas piloter le serveur
  }
  let message;
  try {
    const paquets = [];
    for await (const paquet of req) paquets.push(paquet);
    const corps = Buffer.concat(paquets).toString("utf8");  // un accent peut tomber entre deux morceaux
    message = JSON.parse(corps);
  } catch {
    return repondre(res, 400, erreur(null, -32700, "Ce n'est pas du JSON."));
  }
  if (typeof message !== "object" || message === null || Array.isArray(message)) {
    return repondre(res, 400, erreur(null, -32600, "Un seul message JSON-RPC par requête."));
  }
  const reponse = await traiter(message);
  if (reponse === null) {
    res.writeHead(202, { "Content-Length": 0 });  // notification bien reçue, pas de corps
    return res.end();
  }
  repondre(res, 200, reponse);
});

serveur.on("error", () => {
  console.error(`Le port ${PORT} est déjà pris. Choisissez-en un autre avec la variable SUIVI_PORT_MCP.`);
  process.exit(1);
});

serveur.listen(PORT, "127.0.0.1", () => {
  console.log(`Serveur MCP (brique B, Node) : http://127.0.0.1:${PORT}/mcp`);
  console.log(`Il transmet au serveur de tickets : ${URL_TICKETS}`);
  console.log("Ctrl+C pour arrêter.\n");
});
