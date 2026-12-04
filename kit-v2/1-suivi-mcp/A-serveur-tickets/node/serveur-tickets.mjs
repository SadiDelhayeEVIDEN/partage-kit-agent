// Brique A : le serveur de tickets, en Node.
//
// Un « Jira » réduit au minimum : une API REST et une page web. Il ne connaît rien au MCP :
// c'est le serveur MCP (brique B) qui l'appelle pour le compte de l'agent.
//
// Lancement :  node serveur-tickets.mjs   (Node 18 ou plus, aucune dépendance)
// Puis ouvrir  http://127.0.0.1:4800
//
// Réglages (variables d'environnement) :
//   SUIVI_PORT_TICKETS  le port (4800 par défaut)
//   SUIVI_FICHIER       le fichier des tickets (../donnees/tickets.json par défaut)
//
// L'API :
//   GET  /                            la page
//   GET  /api/tickets                 tous les tickets
//   POST /api/tickets                 crée un ticket       {"titre", "description", "cree_par"}
//   GET  /api/tickets/<id>            un ticket
//   POST /api/tickets/<id>/rapports   ajoute un rapport    {"resume", "fichiers_modifies", "tests", "reste_a_faire", "statut"}
import { createServer } from "node:http";
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const ICI = dirname(fileURLToPath(import.meta.url));
const PAGE = join(ICI, "..", "page.html");
const FICHIER = process.env.SUIVI_FICHIER || join(ICI, "..", "donnees", "tickets.json");
const PORT = Number(process.env.SUIVI_PORT_TICKETS || 4800);
const STATUTS = ["a_faire", "en_cours", "termine"];

// --- Le stockage : un simple fichier JSON, relu et réécrit à chaque modification ---
// (Node traite une requête à la fois : pas besoin de verrou.)

function charger() {
  return existsSync(FICHIER) ? JSON.parse(readFileSync(FICHIER, "utf8")) : [];
}

function enregistrer(tickets) {
  mkdirSync(dirname(FICHIER), { recursive: true });
  writeFileSync(FICHIER, JSON.stringify(tickets, null, 2), "utf8");
}

function maintenant() {
  const d = new Date(Date.now() - new Date().getTimezoneOffset() * 60000);  // heure locale
  return d.toISOString().slice(0, 19);
}

function creerTicket(donnees) {
  const titre = String(donnees.titre ?? "").trim();
  if (!titre) return [400, { erreur: "Le champ « titre » est obligatoire." }];
  const tickets = charger();
  const numero = Math.max(0, ...tickets.map(t => Number(t.id.split("-")[1]))) + 1;
  const parAgent = donnees.cree_par === "agent";
  const ticket = {
    id: `TACHE-${numero}`,
    titre,
    description: String(donnees.description ?? ""),
    statut: parAgent ? "en_cours" : "a_faire",
    cree_par: parAgent ? "agent" : "humain",
    cree_le: maintenant(),
    rapports: [],
  };
  tickets.push(ticket);
  enregistrer(tickets);
  return [201, ticket];
}

function ajouterRapport(id, donnees) {
  const resume = String(donnees.resume ?? "").trim();
  if (!resume) return [400, { erreur: "Le champ « resume » est obligatoire." }];
  const statut = donnees.statut || "termine";
  if (!STATUTS.includes(statut)) return [400, { erreur: `Statut inconnu : ${statut}. Valeurs possibles : ${STATUTS.join(", ")}.` }];
  const tickets = charger();
  const ticket = tickets.find(t => t.id === id);
  if (!ticket) return [404, { erreur: `Ticket inconnu : ${id}.` }];
  ticket.rapports.push({
    date: maintenant(),
    resume,
    fichiers_modifies: (donnees.fichiers_modifies || []).map(String),
    tests: String(donnees.tests ?? ""),
    reste_a_faire: String(donnees.reste_a_faire ?? ""),
  });
  ticket.statut = statut;
  enregistrer(tickets);
  return [201, ticket];
}

// --- Le serveur HTTP : il aiguille chaque requête vers la bonne fonction ---

async function aiguiller(req) {
  const [chemin, requete] = req.url.split("?");
  const morceaux = chemin.replace(/^\/+|\/+$/g, "").split("/");
  const estTickets = morceaux[0] === "api" && morceaux[1] === "tickets";

  if (req.method === "GET") {
    if (chemin === "/") return [200, readFileSync(PAGE), "text/html; charset=utf-8"];
    if (estTickets && morceaux.length === 2) return [200, charger(), null, requete === "page"];
    if (estTickets && morceaux.length === 3) {
      const ticket = charger().find(t => t.id === morceaux[2]);
      return ticket ? [200, ticket] : [404, { erreur: `Ticket inconnu : ${morceaux[2]}.` }];
    }
  }
  if (req.method === "POST") {
    let donnees;
    try {
      const paquets = [];
      for await (const paquet of req) paquets.push(paquet);
      const corps = Buffer.concat(paquets).toString("utf8");  // un accent peut tomber entre deux morceaux
      donnees = JSON.parse(corps || "{}");
    } catch {
      return [400, { erreur: "Le corps de la requête n'est pas du JSON." }];
    }
    if (estTickets && morceaux.length === 2) return creerTicket(donnees);
    if (estTickets && morceaux.length === 4 && morceaux[3] === "rapports") return ajouterRapport(morceaux[2], donnees);
  }
  return [404, { erreur: "Adresse inconnue." }];
}

const serveur = createServer(async (req, res) => {
  const [code, corps, type, silencieux] = await aiguiller(req);
  const octets = type ? corps : Buffer.from(JSON.stringify(corps), "utf8");
  res.writeHead(code, { "Content-Type": type || "application/json; charset=utf-8", "Content-Length": octets.length });
  res.end(octets);
  // Le journal : une ligne par requête, sauf le rafraîchissement de la page toutes les 2 s.
  if (!silencieux) console.log(`${new Date().toLocaleTimeString("fr-FR")}  ${req.method} ${req.url}  -> ${code}`);
});

serveur.on("error", () => {
  console.error(`Le port ${PORT} est déjà pris. Choisissez-en un autre avec la variable SUIVI_PORT_TICKETS.`);
  process.exit(1);
});

serveur.listen(PORT, "127.0.0.1", () => {
  console.log(`Serveur de tickets (brique A, Node) : http://127.0.0.1:${PORT}`);
  console.log(`Tickets enregistrés dans ${FICHIER}`);
  console.log("Ctrl+C pour arrêter.\n");
});
