// Brique A : le serveur de tickets, en Java.
//
// Un "Jira" reduit au minimum : une API REST et une page web. Il ne connait rien au MCP :
// c'est le serveur MCP (brique B) qui l'appelle pour le compte de l'agent.
//
// Lancement :  java ServeurTickets.java   (Java 11 ou plus, aucune dependance, pas de compilation)
// Puis ouvrir  http://127.0.0.1:4800
//
// Reglages (variables d'environnement) :
//   SUIVI_PORT_TICKETS  le port (4800 par defaut)
//   SUIVI_FICHIER       le fichier des tickets (../donnees/tickets.json par defaut)
//
// L'API :
//   GET  /                            la page
//   GET  /api/tickets                 tous les tickets
//   POST /api/tickets                 cree un ticket       {"titre", "description", "cree_par"}
//   GET  /api/tickets/<id>            un ticket
//   POST /api/tickets/<id>/rapports   ajoute un rapport    {"resume", "fichiers_modifies", "tests", "reste_a_faire", "statut"}
//
// Le source est ecrit en ASCII : Java 11 a 17 lisent le fichier dans l'encodage du systeme
// (cp1252 sous Windows). Les accents des messages sont donc ecrits \u00e9 (e accent aigu), etc.

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class ServeurTickets {

    static final List<String> STATUTS = Arrays.asList("a_faire", "en_cours", "termine");
    static Path page;
    static Path fichier;

    public static void main(String[] args) throws Exception {
        Path ici = dossierDuScript("ServeurTickets.java");
        page = ici.resolve("../page.html").normalize();
        String env = System.getenv("SUIVI_FICHIER");
        fichier = env != null && !env.isEmpty() ? Paths.get(env) : ici.resolve("../donnees/tickets.json").normalize();
        int port = Integer.parseInt(System.getenv().getOrDefault("SUIVI_PORT_TICKETS", "4800"));

        HttpServer serveur;
        try {
            serveur = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        } catch (BindException e) {
            System.err.println("Le port " + port + " est deja pris. Choisissez-en un autre avec la variable SUIVI_PORT_TICKETS.");
            System.exit(1);
            return;
        }
        serveur.createContext("/", ServeurTickets::aiguiller);
        serveur.start();  // un seul fil d'execution : les requetes passent une par une, pas besoin de verrou
        System.out.println("Serveur de tickets (brique A, Java) : http://127.0.0.1:" + port);
        System.out.println("Tickets enregistres dans " + fichier);
        System.out.println("Ctrl+C pour arreter.\n");
    }

    // Le dossier de ce fichier, pour trouver la page. Java ne le donne pas directement : on le lit dans
    // la ligne de commande ("<lanceur> <chemin>/ServeurTickets.java"), sinon on prend le dossier courant.
    static Path dossierDuScript(String nom) {
        String commande = System.getProperty("sun.java.command", "");
        int fin = commande.lastIndexOf(nom);
        if (fin >= 0) {
            String candidat = commande.substring(0, fin + nom.length());
            while (true) {
                try {
                    Path p = Paths.get(candidat).toAbsolutePath();
                    if (Files.exists(p)) return p.getParent();
                } catch (RuntimeException e) {
                    // pas un chemin valide : on retire le premier mot
                }
                int espace = candidat.indexOf(' ');
                if (espace < 0) break;
                candidat = candidat.substring(espace + 1);
            }
        }
        return Paths.get("").toAbsolutePath();
    }

    // --- Le stockage : un simple fichier JSON, relu et reecrit a chaque modification ---

    @SuppressWarnings("unchecked")
    static List<Object> charger() throws IOException {
        if (!Files.exists(fichier)) return new ArrayList<>();
        return (List<Object>) Json.lire(new String(Files.readAllBytes(fichier), StandardCharsets.UTF_8));
    }

    static void enregistrer(List<Object> tickets) throws IOException {
        Files.createDirectories(fichier.toAbsolutePath().getParent());
        Files.write(fichier, Json.ecrire(tickets, true).getBytes(StandardCharsets.UTF_8));
    }

    static String maintenant() {
        return LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"));
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> trouver(List<Object> tickets, String id) {
        for (Object t : tickets) {
            if (id.equals(((Map<String, Object>) t).get("id"))) return (Map<String, Object>) t;
        }
        return null;
    }

    static String texte(Object valeur) {
        return valeur == null ? "" : String.valueOf(valeur);
    }

    @SuppressWarnings("unchecked")
    static Object[] creerTicket(Map<String, Object> donnees) throws IOException {
        String titre = texte(donnees.get("titre")).trim();
        if (titre.isEmpty()) return new Object[] {400, erreur("Le champ \u00ab titre \u00bb est obligatoire.")};
        List<Object> tickets = charger();
        int numero = 0;
        for (Object t : tickets) {
            numero = Math.max(numero, Integer.parseInt(texte(((Map<String, Object>) t).get("id")).split("-")[1]));
        }
        boolean parAgent = "agent".equals(donnees.get("cree_par"));
        Map<String, Object> ticket = new LinkedHashMap<>();
        ticket.put("id", "TACHE-" + (numero + 1));
        ticket.put("titre", titre);
        ticket.put("description", texte(donnees.get("description")));
        ticket.put("statut", parAgent ? "en_cours" : "a_faire");
        ticket.put("cree_par", parAgent ? "agent" : "humain");
        ticket.put("cree_le", maintenant());
        ticket.put("rapports", new ArrayList<Object>());
        tickets.add(ticket);
        enregistrer(tickets);
        return new Object[] {201, ticket};
    }

    @SuppressWarnings("unchecked")
    static Object[] ajouterRapport(String id, Map<String, Object> donnees) throws IOException {
        String resume = texte(donnees.get("resume")).trim();
        if (resume.isEmpty()) return new Object[] {400, erreur("Le champ \u00ab resume \u00bb est obligatoire.")};
        String statut = donnees.get("statut") == null || "".equals(donnees.get("statut")) ? "termine" : texte(donnees.get("statut"));
        if (!STATUTS.contains(statut)) {
            return new Object[] {400, erreur("Statut inconnu : " + statut + ". Valeurs possibles : " + String.join(", ", STATUTS) + ".")};
        }
        List<Object> tickets = charger();
        Map<String, Object> ticket = trouver(tickets, id);
        if (ticket == null) return new Object[] {404, erreur("Ticket inconnu : " + id + ".")};
        List<Object> fichiers = new ArrayList<>();
        if (donnees.get("fichiers_modifies") instanceof List) {
            for (Object f : (List<Object>) donnees.get("fichiers_modifies")) fichiers.add(texte(f));
        }
        Map<String, Object> rapport = new LinkedHashMap<>();
        rapport.put("date", maintenant());
        rapport.put("resume", resume);
        rapport.put("fichiers_modifies", fichiers);
        rapport.put("tests", texte(donnees.get("tests")));
        rapport.put("reste_a_faire", texte(donnees.get("reste_a_faire")));
        ((List<Object>) ticket.get("rapports")).add(rapport);
        ticket.put("statut", statut);
        enregistrer(tickets);
        return new Object[] {201, ticket};
    }

    static Map<String, Object> erreur(String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("erreur", message);
        return m;
    }

    // --- Le serveur HTTP : il aiguille chaque requete vers la bonne fonction ---

    @SuppressWarnings("unchecked")
    static void aiguiller(HttpExchange echange) throws IOException {
        String chemin = echange.getRequestURI().getPath();
        String requete = echange.getRequestURI().getQuery();
        String methode = echange.getRequestMethod();
        String[] morceaux = chemin.replaceAll("^/+|/+$", "").split("/");
        boolean estTickets = morceaux.length >= 2 && morceaux[0].equals("api") && morceaux[1].equals("tickets");
        Object[] reponse = {404, erreur("Adresse inconnue.")};
        try {
            if (methode.equals("GET")) {
                if (chemin.equals("/")) {
                    envoyer(echange, 200, Files.readAllBytes(page), "text/html; charset=utf-8");
                    return;
                }
                if (estTickets && morceaux.length == 2) reponse = new Object[] {200, charger()};
                if (estTickets && morceaux.length == 3) {
                    Map<String, Object> ticket = trouver(charger(), morceaux[2]);
                    reponse = ticket != null ? new Object[] {200, ticket} : new Object[] {404, erreur("Ticket inconnu : " + morceaux[2] + ".")};
                }
            } else if (methode.equals("POST")) {
                Object donnees;
                try {
                    String corps = new String(echange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    donnees = corps.isEmpty() ? new LinkedHashMap<String, Object>() : Json.lire(corps);
                } catch (RuntimeException e) {  // JSON invalide ou tronque
                    donnees = null;
                }
                if (!(donnees instanceof Map)) {
                    reponse = new Object[] {400, erreur("Le corps de la requ\u00eate n'est pas du JSON.")};
                } else if (estTickets && morceaux.length == 2) {
                    reponse = creerTicket((Map<String, Object>) donnees);
                } else if (estTickets && morceaux.length == 4 && morceaux[3].equals("rapports")) {
                    reponse = ajouterRapport(morceaux[2], (Map<String, Object>) donnees);
                }
            }
        } catch (RuntimeException e) {
            reponse = new Object[] {500, erreur("Erreur interne : " + e)};
        }
        int code = (Integer) reponse[0];
        envoyer(echange, code, Json.ecrire(reponse[1], false).getBytes(StandardCharsets.UTF_8), "application/json; charset=utf-8");
        // Le journal : une ligne par requete, sauf le rafraichissement de la page toutes les 2 s.
        if (!"page".equals(requete)) {
            String heure = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"));
            System.out.println(heure + "  " + methode + " " + echange.getRequestURI() + "  -> " + code);
        }
    }

    static void envoyer(HttpExchange echange, int code, byte[] corps, String type) throws IOException {
        echange.getResponseHeaders().set("Content-Type", type);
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

        static String ecrire(Object valeur, boolean indenter) {
            StringBuilder b = new StringBuilder();
            ecrire(b, valeur, indenter ? "\n" : null);
            return b.toString();
        }

        @SuppressWarnings("unchecked")
        private static void ecrire(StringBuilder b, Object v, String retrait) {
            String suivant = retrait == null ? null : retrait + "  ";
            if (v == null) {
                b.append("null");
            } else if (v instanceof String) {
                b.append('"');
                for (char c : ((String) v).toCharArray()) {
                    if (c == '"' || c == '\\') b.append('\\').append(c);
                    else if (c == '\n') b.append("\\n");
                    else if (c == '\r') b.append("\\r");
                    else if (c == '\t') b.append("\\t");
                    else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
                }
                b.append('"');
            } else if (v instanceof Map) {
                Map<String, Object> m = (Map<String, Object>) v;
                if (m.isEmpty()) { b.append("{}"); return; }
                b.append('{');
                boolean premier = true;
                for (Map.Entry<String, Object> e : m.entrySet()) {
                    if (!premier) b.append(',');
                    premier = false;
                    if (suivant != null) b.append(suivant);
                    ecrire(b, e.getKey(), null);
                    b.append(suivant != null ? ": " : ":");
                    ecrire(b, e.getValue(), suivant);
                }
                if (retrait != null) b.append(retrait);
                b.append('}');
            } else if (v instanceof List) {
                List<Object> l = (List<Object>) v;
                if (l.isEmpty()) { b.append("[]"); return; }
                b.append('[');
                for (int k = 0; k < l.size(); k++) {
                    if (k > 0) b.append(',');
                    if (suivant != null) b.append(suivant);
                    ecrire(b, l.get(k), suivant);
                }
                if (retrait != null) b.append(retrait);
                b.append(']');
            } else {
                b.append(v);  // nombres et booleens
            }
        }
    }
}
