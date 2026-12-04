// Brique B : le serveur MCP, en Java.
//
// Il traduit les appels d'outils de l'agent en requetes vers le serveur de tickets (brique A).
// Il ne stocke rien lui-meme. Le protocole MCP est ecrit a la main, sans bibliotheque, pour qu'on
// puisse le lire : des messages JSON-RPC recus en POST sur /mcp (transport "Streamable HTTP").
//
// Lancement :  java ServeurMcp.java   (Java 11 ou plus, aucune dependance, pas de compilation)
// L'agent s'y branche a l'adresse  http://127.0.0.1:4801/mcp   (voir C-config-mcp/)
//
// Reglages (variables d'environnement) :
//   SUIVI_PORT_MCP     le port (4801 par defaut)
//   SUIVI_URL_TICKETS  l'adresse du serveur de tickets (http://127.0.0.1:4800 par defaut)
//
// Le source est ecrit en ASCII : Java 11 a 17 lisent le fichier dans l'encodage du systeme
// (cp1252 sous Windows). Les accents des messages sont donc ecrits \u00e9 (e accent aigu), etc.

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class ServeurMcp {

    static final List<String> VERSIONS = Arrays.asList("2025-11-25", "2025-06-18", "2025-03-26");  // versions du protocole MCP comprises
    static final List<String> STATUTS = Arrays.asList("a_faire", "en_cours", "termine");
    static String urlTickets;
    // 127.0.0.1 ne doit pas passer par le proxy de l'entreprise.
    static final HttpClient CLIENT = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5)).build();

    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(System.getenv().getOrDefault("SUIVI_PORT_MCP", "4801"));
        urlTickets = System.getenv().getOrDefault("SUIVI_URL_TICKETS", "http://127.0.0.1:4800").replaceAll("/+$", "");
        HttpServer serveur;
        try {
            serveur = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        } catch (BindException e) {
            System.err.println("Le port " + port + " est deja pris. Choisissez-en un autre avec la variable SUIVI_PORT_MCP.");
            System.exit(1);
            return;
        }
        serveur.createContext("/", ServeurMcp::transportHttp);
        serveur.start();
        System.out.println("Serveur MCP (brique B, Java) : http://127.0.0.1:" + port + "/mcp");
        System.out.println("Il transmet au serveur de tickets : " + urlTickets);
        System.out.println("Ctrl+C pour arreter.\n");
    }

    // Construit un objet JSON : obj("cle", valeur, "cle", valeur...)
    static Map<String, Object> obj(Object... clesValeurs) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int k = 0; k < clesValeurs.length; k += 2) m.put((String) clesValeurs[k], clesValeurs[k + 1]);
        return m;
    }

    static Map<String, Object> champ(String type, String description) {
        return obj("type", type, "description", description);
    }

    // --- Ce que l'agent recoit a la connexion (reponse a initialize) ---
    // Le client MCP place ce texte dans le contexte de l'agent : c'est lui qui dit a l'agent QUAND se servir des outils.
    // Supprimez-le, et l'agent verra les outils sans s'en servir de lui-meme.

    static final String INSTRUCTIONS =
        "Ce serveur tient le suivi des t\u00e2ches de l'utilisateur. Au d\u00e9but de chaque t\u00e2che qu'il te confie, " +
        "cr\u00e9e un ticket avec creer_ticket, sauf s'il te donne le num\u00e9ro d'un ticket existant. \u00c0 la fin, d\u00e9pose un rapport " +
        "avec rapporter_tache : ce qui a \u00e9t\u00e9 fait, les fichiers modifi\u00e9s, les tests lanc\u00e9s et leur r\u00e9sultat, ce qui reste \u00e0 faire. " +
        "Si le serveur de tickets ne r\u00e9pond pas, signale-le en une ligne et continue la t\u00e2che.";

    // --- Les outils, tels que l'agent les voit (reponse a tools/list) ---

    static final List<Object> OUTILS = Arrays.asList(
        obj("name", "lister_tickets",
            "description", "Liste les tickets du suivi de t\u00e2ches, avec leur statut et leur nombre de rapports.",
            "inputSchema", obj("type", "object",
                "properties", obj("statut", obj("type", "string", "enum", STATUTS, "description", "Ne garder que ce statut.")))),
        obj("name", "creer_ticket",
            "description", "\u00c0 appeler au d\u00e9but de chaque t\u00e2che que l'utilisateur te confie, sauf s'il te donne le num\u00e9ro d'un ticket existant. Cr\u00e9e un ticket \u00ab en cours \u00bb dans son suivi des t\u00e2ches et renvoie son identifiant (TACHE-n).",
            "inputSchema", obj("type", "object",
                "properties", obj(
                    "titre", champ("string", "La t\u00e2che, en une ligne."),
                    "description", champ("string", "La demande, en quelques phrases.")),
                "required", Arrays.asList("titre"))),
        obj("name", "rapporter_tache",
            "description", "\u00c0 appeler \u00e0 la fin de chaque t\u00e2che. D\u00e9pose le rapport sur le ticket (ce qui a \u00e9t\u00e9 fait, fichiers modifi\u00e9s, tests lanc\u00e9s et leur r\u00e9sultat, reste \u00e0 faire) et change son statut (termin\u00e9 par d\u00e9faut).",
            "inputSchema", obj("type", "object",
                "properties", obj(
                    "id", champ("string", "L'identifiant du ticket, par exemple TACHE-3."),
                    "resume", champ("string", "Ce qui a \u00e9t\u00e9 fait, en quelques phrases."),
                    "fichiers_modifies", obj("type", "array", "items", obj("type", "string"), "description", "Les fichiers cr\u00e9\u00e9s ou modifi\u00e9s."),
                    "tests", champ("string", "Les tests lanc\u00e9s et leur r\u00e9sultat."),
                    "reste_a_faire", champ("string", "Ce qui n'est pas fait, ou les points \u00e0 v\u00e9rifier."),
                    "statut", obj("type", "string", "enum", STATUTS, "description", "Le nouveau statut. Par d\u00e9faut : termine.")),
                "required", Arrays.asList("id", "resume"))));

    // --- Les appels au serveur de tickets (brique A) ---

    static class ErreurTickets extends Exception {
        ErreurTickets(String message) {
            super(message);
        }
    }

    static Object appelerTickets(String methode, String chemin, Object corps) throws ErreurTickets {
        HttpResponse<String> reponse;
        try {
            HttpRequest.Builder requete = HttpRequest.newBuilder(URI.create(urlTickets + chemin))
                    .timeout(Duration.ofSeconds(5)).header("Content-Type", "application/json");
            requete.method(methode, corps == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(Json.ecrire(corps), StandardCharsets.UTF_8));
            reponse = CLIENT.send(requete.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException | InterruptedException e) {
            throw new ErreurTickets("Le serveur de tickets ne r\u00e9pond pas sur " + urlTickets + " : lancez la brique A (A-serveur-tickets).");
        }
        Object donnees;
        try {
            donnees = Json.lire(reponse.body());
        } catch (RuntimeException e) {
            donnees = null;
        }
        if (reponse.statusCode() >= 400) {
            if (donnees instanceof Map && ((Map<?, ?>) donnees).get("erreur") != null) {
                throw new ErreurTickets(String.valueOf(((Map<?, ?>) donnees).get("erreur")));
            }
            throw new ErreurTickets("Le serveur de tickets a r\u00e9pondu " + reponse.statusCode() + ".");
        }
        return donnees;
    }

    // Execute un outil et renvoie le texte que l'agent lira.
    @SuppressWarnings("unchecked")
    static String executerOutil(String nom, Map<String, Object> args) throws ErreurTickets {
        if (nom.equals("lister_tickets")) {
            List<String> lignes = new ArrayList<>();
            for (Object o : (List<Object>) appelerTickets("GET", "/api/tickets", null)) {
                Map<String, Object> t = (Map<String, Object>) o;
                if (args.get("statut") != null && !args.get("statut").equals(t.get("statut"))) continue;
                lignes.add(t.get("id") + " [" + t.get("statut") + "] " + t.get("titre")
                        + " (" + ((List<Object>) t.get("rapports")).size() + " rapport(s))");
            }
            return lignes.isEmpty() ? "Aucun ticket." : String.join("\n", lignes);
        }
        if (nom.equals("creer_ticket")) {
            Map<String, Object> ticket = (Map<String, Object>) appelerTickets("POST", "/api/tickets",
                    obj("titre", args.get("titre"), "description", args.get("description"), "cree_par", "agent"));
            return "Ticket " + ticket.get("id") + " cr\u00e9\u00e9, statut en_cours. \u00c0 la fin de la t\u00e2che, d\u00e9posez un rapport avec rapporter_tache.";
        }
        // rapporter_tache
        String id = URLEncoder.encode(String.valueOf(args.get("id")), StandardCharsets.UTF_8);
        Map<String, Object> ticket = (Map<String, Object>) appelerTickets("POST", "/api/tickets/" + id + "/rapports", args);
        return "Rapport ajout\u00e9 \u00e0 " + ticket.get("id") + ", statut : " + ticket.get("statut") + ".";
    }

    // --- Le protocole MCP : un message JSON-RPC entre, une reponse sort ---

    // Renvoie la reponse JSON-RPC, ou null pour une notification (qui n'attend pas de reponse).
    @SuppressWarnings("unchecked")
    static Map<String, Object> traiter(Map<String, Object> message) {
        Object methode = message.get("method");
        Object ident = message.get("id");
        Map<String, Object> params = message.get("params") instanceof Map ? (Map<String, Object>) message.get("params") : obj();
        if (ident == null || methode == null) {  // notification (notifications/initialized...) ou reponse du client
            journal("<- " + (methode != null ? methode : "reponse du client") + " (notification, rien a repondre)");
            return null;
        }

        if (methode.equals("initialize")) {
            Map<String, Object> client = params.get("clientInfo") instanceof Map ? (Map<String, Object>) params.get("clientInfo") : obj();
            String version = VERSIONS.contains(params.get("protocolVersion")) ? (String) params.get("protocolVersion") : VERSIONS.get(0);
            journal("<- initialize : le client " + client.getOrDefault("name", "?") + " " + client.getOrDefault("version", "")
                    + " se presente (protocole " + version + ")");
            return succes(ident, obj(
                    "protocolVersion", version,
                    "capabilities", obj("tools", obj()),
                    "serverInfo", obj("name", "suivi-taches", "version", "1.0.0"),
                    "instructions", INSTRUCTIONS));
        }
        if (methode.equals("ping")) return succes(ident, obj());
        if (methode.equals("tools/list")) {
            journal("<- tools/list : l'agent demande la liste des outils (" + OUTILS.size() + " outils envoyes)");
            return succes(ident, obj("tools", OUTILS));
        }
        if (methode.equals("tools/call")) {
            String nom = String.valueOf(params.get("name"));
            Map<String, Object> args = params.get("arguments") instanceof Map ? (Map<String, Object>) params.get("arguments") : obj();
            journal("<- tools/call " + nom + " " + abreger(args));
            boolean connu = false;
            for (Object o : OUTILS) connu |= nom.equals(((Map<String, Object>) o).get("name"));
            if (!connu) return erreur(ident, -32602, "Outil inconnu : " + nom);
            String texte;
            boolean enErreur = false;
            try {
                texte = executerOutil(nom, args);
            } catch (ErreurTickets e) {
                texte = e.getMessage();
                enErreur = true;
            }
            journal("   -> " + (enErreur ? "ERREUR : " : "") + texte.split("\n")[0]);
            return succes(ident, obj("content", Arrays.asList(obj("type", "text", "text", texte)), "isError", enErreur));
        }

        if (methode.equals("server/discover")) journal("<- server/discover : le client sonde une revision plus recente du protocole ; ce serveur ne la connait pas, le client se rabat sur initialize");
        else journal("<- " + methode + " : methode non prise en charge");
        return erreur(ident, -32601, "M\u00e9thode non prise en charge : " + methode);
    }

    static Map<String, Object> succes(Object ident, Object resultat) {
        return obj("jsonrpc", "2.0", "id", ident, "result", resultat);
    }

    static Map<String, Object> erreur(Object ident, int code, String texte) {
        return obj("jsonrpc", "2.0", "id", ident, "error", obj("code", code, "message", texte));
    }

    static String abreger(Object args) {
        String texte = Json.ecrire(args);
        return texte.length() <= 150 ? texte : texte.substring(0, 147) + "...";
    }

    static void journal(String texte) {
        System.out.println(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")) + "  " + texte);
    }

    // --- Le transport HTTP : POST /mcp, reponse en application/json ---

    @SuppressWarnings("unchecked")
    static void transportHttp(HttpExchange echange) throws IOException {
        if (!echange.getRequestURI().getPath().equals("/mcp")) {
            repondre(echange, 404, obj("erreur", "Le serveur MCP \u00e9coute sur /mcp."));
            return;
        }
        if (!echange.getRequestMethod().equals("POST")) {
            // Pas de flux d'evenements serveur vers client : la specification autorise a repondre 405.
            echange.getResponseHeaders().set("Allow", "POST");
            echange.sendResponseHeaders(405, -1);
            echange.close();
            return;
        }
        String origine = echange.getRequestHeaders().getFirst("Origin");
        if (origine != null && !origine.startsWith("http://127.0.0.1") && !origine.startsWith("http://localhost")) {
            repondre(echange, 403, obj("erreur", "Origine refus\u00e9e."));  // une page web ne doit pas piloter le serveur
            return;
        }
        Object message;
        try {
            message = Json.lire(new String(echange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            repondre(echange, 400, erreur(null, -32700, "Ce n'est pas du JSON."));
            return;
        }
        if (!(message instanceof Map)) {
            repondre(echange, 400, erreur(null, -32600, "Un seul message JSON-RPC par requ\u00eate."));
            return;
        }
        Map<String, Object> reponse = traiter((Map<String, Object>) message);
        if (reponse == null) {
            echange.sendResponseHeaders(202, -1);  // notification bien recue, pas de corps
            echange.close();
            return;
        }
        repondre(echange, 200, reponse);
    }

    static void repondre(HttpExchange echange, int code, Object objet) throws IOException {
        byte[] corps = Json.ecrire(objet).getBytes(StandardCharsets.UTF_8);
        echange.getResponseHeaders().set("Content-Type", "application/json");
        echange.sendResponseHeaders(code, corps.length);
        echange.getResponseBody().write(corps);
        echange.close();
    }

    // --- Un lecteur et un ecrivain JSON minimaux (Java n'en fournit pas) ---

    static class Json {
        private final String s;
        private int i;

        private Json(String s) {
            this.s = s;
        }

        static Object lire(String texte) {
            Json j = new Json(texte);
            Object valeur = j.valeur();
            j.blancs();
            if (j.i != texte.length()) throw new IllegalArgumentException("JSON invalide");
            return valeur;
        }

        private void blancs() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        }

        private Object valeur() {
            blancs();
            if (i >= s.length()) throw new IllegalArgumentException("JSON incomplet");
            char c = s.charAt(i);
            if (c == '{') {
                Map<String, Object> objet = new LinkedHashMap<>();
                i++;
                blancs();
                if (s.charAt(i) == '}') { i++; return objet; }
                while (true) {
                    blancs();
                    String cle = chaine();
                    blancs();
                    attendre(':');
                    objet.put(cle, valeur());
                    blancs();
                    if (s.charAt(i) == ',') { i++; continue; }
                    attendre('}');
                    return objet;
                }
            }
            if (c == '[') {
                List<Object> liste = new ArrayList<>();
                i++;
                blancs();
                if (s.charAt(i) == ']') { i++; return liste; }
                while (true) {
                    liste.add(valeur());
                    blancs();
                    if (s.charAt(i) == ',') { i++; continue; }
                    attendre(']');
                    return liste;
                }
            }
            if (c == '"') return chaine();
            if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (s.startsWith("null", i)) { i += 4; return null; }
            int debut = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            String nombre = s.substring(debut, i);
            if (nombre.isEmpty()) throw new IllegalArgumentException("JSON invalide");
            if (nombre.matches("-?\\d+")) return Long.parseLong(nombre);
            return Double.parseDouble(nombre);
        }

        private void attendre(char c) {
            if (i >= s.length() || s.charAt(i) != c) throw new IllegalArgumentException("JSON invalide : '" + c + "' attendu");
            i++;
        }

        private String chaine() {
            attendre('"');
            StringBuilder b = new StringBuilder();
            while (true) {
                char c = s.charAt(i++);
                if (c == '"') return b.toString();
                if (c != '\\') { b.append(c); continue; }
                char e = s.charAt(i++);
                switch (e) {
                    case 'n': b.append('\n'); break;
                    case 't': b.append('\t'); break;
                    case 'r': b.append('\r'); break;
                    case 'b': b.append('\b'); break;
                    case 'f': b.append('\f'); break;
                    case 'u': b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; break;
                    default: b.append(e);
                }
            }
        }

        @SuppressWarnings("unchecked")
        static String ecrire(Object v) {
            if (v == null) return "null";
            if (v instanceof String) {
                StringBuilder b = new StringBuilder("\"");
                for (char c : ((String) v).toCharArray()) {
                    if (c == '"' || c == '\\') b.append('\\').append(c);
                    else if (c == '\n') b.append("\\n");
                    else if (c == '\r') b.append("\\r");
                    else if (c == '\t') b.append("\\t");
                    else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
                }
                return b.append('"').toString();
            }
            if (v instanceof Map) {
                List<String> paires = new ArrayList<>();
                for (Map.Entry<String, Object> e : ((Map<String, Object>) v).entrySet()) {
                    paires.add(ecrire(e.getKey()) + ":" + ecrire(e.getValue()));
                }
                return "{" + String.join(",", paires) + "}";
            }
            if (v instanceof List) {
                List<String> elements = new ArrayList<>();
                for (Object o : (List<Object>) v) elements.add(ecrire(o));
                return "[" + String.join(",", elements) + "]";
            }
            return String.valueOf(v);  // nombres et booleens
        }
    }
}
