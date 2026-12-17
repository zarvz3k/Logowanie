package pl.logowanie;

import io.papermc.paper.event.player.AsyncChatEvent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.*;
import org.bukkit.plugin.java.JavaPlugin;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;

public class Logowanie extends JavaPlugin implements Listener {
    private final Map<String, String> konta = new TreeMap<>(); // nick -> sol:hash
    private final Set<UUID> niezalogowani = new HashSet<>();
    private final Map<UUID, Integer> bledy = new HashMap<>();
    private Path plik;

    @Override
    public void onEnable() {
        plik = getDataFolder().toPath().resolve("hasla.txt");
        try {
            Files.createDirectories(plik.getParent());
            if (Files.exists(plik)) {
                for (String linia : Files.readAllLines(plik, StandardCharsets.UTF_8)) {
                    String[] p = linia.split(" - ", 2);
                    if (p.length == 2) konta.put(p[0], p[1]);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Nie mozna odczytac hasla.txt", e);
        }
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getOnlinePlayers().forEach(this::zablokuj);
    }

    private static String nick(Player p) {
        return p.getName().toLowerCase(Locale.ROOT);
    }

    private void zablokuj(Player p) {
        UUID id = p.getUniqueId();
        niezalogowani.add(id);
        if (konta.containsKey(nick(p))) {
            p.sendMessage("§eZaloguj sie: /login haslo");
        } else {
            p.sendMessage(kolor("&fZarejestruj się:  &e/register hasło"));
            p.sendMessage(kolor("&fHasło musi mieć: &e14-32 znaki, wielką literę, małą literę, cyfrę, znak specjalny (np: ! @ ?)"));
        }
    }

    // zamienia & na znak koloru, np. &e -> zolty
    private static String kolor(String tekst) {
        return tekst.replace('&', '§');
    }

    @EventHandler
    public void onPreLogin(AsyncPlayerPreLoginEvent e) {
        // nikt nie wyrzuci zalogowanego gracza, wchodzac na jego nick
        Player p = Bukkit.getPlayerExact(e.getName());
        if (p != null) e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, "Ten gracz jest juz na serwerze.");
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        zablokuj(p);
        // 60 sekund na zalogowanie
        p.getScheduler().runDelayed(this, t -> {
            if (niezalogowani.contains(p.getUniqueId())) p.kickPlayer("Czas na logowanie minal.");
        }, null, 20L * 60);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        niezalogowani.remove(e.getPlayer().getUniqueId());
        bledy.remove(e.getPlayer().getUniqueId());
    }

    // Komendy obslugujemy tutaj i anulujemy zdarzenie, zeby haslo nie trafilo do logow serwera
    @EventHandler(priority = EventPriority.LOWEST)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        String[] a = e.getMessage().trim().split("\\s+");
        String cmd = a[0].toLowerCase(Locale.ROOT).replace("logowanie:", "");
        boolean rejestracja = cmd.equals("/register");
        if (!rejestracja && !cmd.equals("/login")) {
            if (niezalogowani.contains(p.getUniqueId())) e.setCancelled(true);
            return;
        }
        e.setCancelled(true);
        if (!niezalogowani.contains(p.getUniqueId())) {
            p.sendMessage("§aJuz jestes zalogowany.");
            return;
        }
        if (a.length != 2) {
            p.sendMessage("§cUzycie: " + cmd + " haslo (bez spacji)");
            return;
        }
        String zapis = konta.get(nick(p));
        if (rejestracja) {
            if (zapis != null) { p.sendMessage("§cMasz juz konto. Wpisz /login haslo"); return; }
            String blad = sprawdzHaslo(a[1]);
            if (blad != null) { p.sendMessage("§c" + blad); return; }
            konta.put(nick(p), a[1]);
            zapisz();
        } else {
            if (zapis == null) { p.sendMessage("§cNajpierw wpisz /register haslo"); return; }
            if (!zapis.equals(a[1])) {
                if (bledy.merge(p.getUniqueId(), 1, Integer::sum) >= 3) p.kickPlayer("3 razy zle haslo.");
                else p.sendMessage("§cZle haslo!");
                return;
            }
        }
        niezalogowani.remove(p.getUniqueId());
        p.sendMessage(rejestracja ? "§aZarejestrowano i zalogowano!" : "§aZalogowano!");
    }

    // Wymagania: 14-32 znaki, duza litera, mala litera, cyfra, znak specjalny (np. ! @ ?)
    private static String sprawdzHaslo(String h) {
        if (h.length() < 14 || h.length() > 32) return "Haslo musi miec od 14 do 32 znakow.";
        boolean duza = false, mala = false, cyfra = false, specjalny = false;
        for (char c : h.toCharArray()) {
            if (Character.isUpperCase(c)) duza = true;
            else if (Character.isLowerCase(c)) mala = true;
            else if (Character.isDigit(c)) cyfra = true;
            else if (!Character.isLetterOrDigit(c)) specjalny = true;
        }
        if (!duza) return "Haslo musi miec wielka litere.";
        if (!mala) return "Haslo musi miec mala litere.";
        if (!cyfra) return "Haslo musi miec cyfre.";
        if (!specjalny) return "Haslo musi miec znak specjalny, np. ! @ ?";
        return null;
    }

    private static String hash(String haslo, byte[] sol) {
        try {
            var spec = new PBEKeySpec(haslo.toCharArray(), sol, 65536, 256);
            byte[] h = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return Base64.getEncoder().encodeToString(h);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private void zapisz() {
        List<String> linie = new ArrayList<>();
        konta.forEach((n, h) -> linie.add(n + " - " + h));
        try {
            Files.write(plik, linie, StandardCharsets.UTF_8);
        } catch (IOException e) {
            getLogger().severe("Nie mozna zapisac hasel: " + e.getMessage());
        }
    }

    // --- blokady do czasu zalogowania ---
    private void blokuj(Object kto, Cancellable e) {
        if (kto instanceof Player p && niezalogowani.contains(p.getUniqueId())) e.setCancelled(true);
    }

    @EventHandler public void onMove(PlayerMoveEvent e) {
        // obracac sie mozna, chodzic nie
        if (e.hasChangedPosition()) blokuj(e.getPlayer(), e);
    }
    @EventHandler public void onChat(AsyncChatEvent e) { blokuj(e.getPlayer(), e); }
    @EventHandler public void onBreak(BlockBreakEvent e) { blokuj(e.getPlayer(), e); }
    @EventHandler public void onPlace(BlockPlaceEvent e) { blokuj(e.getPlayer(), e); }
    @EventHandler public void onInteract(PlayerInteractEvent e) { blokuj(e.getPlayer(), e); }
    @EventHandler public void onEntity(PlayerInteractEntityEvent e) { blokuj(e.getPlayer(), e); }
    @EventHandler public void onDrop(PlayerDropItemEvent e) { blokuj(e.getPlayer(), e); }
    @EventHandler public void onSwap(PlayerSwapHandItemsEvent e) { blokuj(e.getPlayer(), e); }
    @EventHandler public void onPickup(EntityPickupItemEvent e) { blokuj(e.getEntity(), e); }
    @EventHandler public void onInventory(InventoryOpenEvent e) { blokuj(e.getPlayer(), e); }
    @EventHandler public void onClick(org.bukkit.event.inventory.InventoryClickEvent e) { blokuj(e.getWhoClicked(), e); }
    @EventHandler public void onDamage(EntityDamageEvent e) { blokuj(e.getEntity(), e); }
    @EventHandler public void onAttack(EntityDamageByEntityEvent e) { blokuj(e.getDamager(), e); }
}
