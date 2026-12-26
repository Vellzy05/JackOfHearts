package id.vellzy;

import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

public class JackOfHearts extends JavaPlugin implements Listener {
    enum Suit {
        HEART("♥ HEART", NamedTextColor.RED), DIAMOND("♦ DIAMOND", NamedTextColor.GOLD),
        SPADE("♠ SPADE", NamedTextColor.BLUE), CLUB("♣ CLUB", NamedTextColor.GREEN);
        final String text;
        final NamedTextColor color;
        Suit(String text, NamedTextColor color) { this.text = text; this.color = color; }
    }

    private final Set<UUID> players = new LinkedHashSet<>();
    private final Map<UUID, Suit> suits = new HashMap<>();
    private final Map<UUID, Suit> answers = new HashMap<>();
    private final Map<UUID, TextDisplay> tags = new HashMap<>();
    private final Map<UUID, GameMode> modes = new HashMap<>();
    private final Random random = new Random();
    private UUID jack;
    private boolean running, answering;
    private int timeLeft, round;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::tick, 20L, 20L);
    }

    @Override
    public void onDisable() {
        if (running) end("Game dihentikan.");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player p) || args.length == 0) return false;
        String sub = args[0].toLowerCase();
        UUID id = p.getUniqueId();
        if (List.of("start", "stop", "setlobby", "addcell", "clearcells", "buildmap").contains(sub)
                && !p.hasPermission("joh.admin")) {
            msg(p, "Khusus admin.");
            return true;
        }
        switch (sub) {
            case "join" -> {
                if (running) msg(p, "Game sedang berjalan.");
                else if (players.add(id)) all(p.getName() + " ikut (" + players.size() + " pemain)");
            }
            case "leave" -> {
                if (running) eliminate(id, "keluar dari game");
                else players.remove(id);
                msg(p, "Kamu keluar.");
            }
            case "tebak" -> {
                if (!answering || !players.contains(id)) msg(p, "Belum waktunya menebak.");
                else if (args.length < 2) msg(p, "/joh tebak <heart|diamond|spade|club>");
                else try {
                    answers.put(id, Suit.valueOf(args[1].toUpperCase()));
                    msg(p, "Jawaban disimpan.");
                } catch (IllegalArgumentException e) {
                    msg(p, "Pilihan: heart, diamond, spade, club");
                }
            }
            case "setlobby" -> {
                getConfig().set("lobby", p.getLocation());
                saveConfig();
                msg(p, "Lobby disimpan.");
            }
            case "addcell" -> {
                List<Location> cells = cells();
                cells.add(p.getLocation());
                getConfig().set("cells", cells);
                saveConfig();
                msg(p, "Sel ke-" + cells.size() + " disimpan.");
            }
            case "clearcells" -> {
                getConfig().set("cells", null);
                saveConfig();
                msg(p, "Semua sel dihapus.");
            }
            case "buildmap" -> {
                if (running) msg(p, "Game sedang berjalan.");
                else if (args.length < 2 || !args[1].equalsIgnoreCase("confirm"))
                    msg(p, "Map dibangun di y=200 di atasmu. Ketik /joh buildmap confirm");
                else buildMap(p);
            }
            case "start" -> start(p);
            case "stop" -> { if (running) end("Game dihentikan admin."); }
            default -> { return false; }
        }
        return true;
    }

    private void buildMap(Player admin) {
        World w = admin.getWorld();
        int x0 = admin.getLocation().getBlockX(), z0 = admin.getLocation().getBlockZ(), y = 200;

        // Lobby 31x31 dengan gambar hati di lantai
        for (int x = -15; x <= 15; x++) {
            for (int z = -15; z <= 15; z++) {
                double hx = x / 9.0, hz = -z / 9.0;
                boolean heart = Math.pow(hx * hx + hz * hz - 1, 3) - hx * hx * hz * hz * hz <= 0;
                set(w, x0 + x, y, z0 + z, heart ? Material.RED_CONCRETE : Material.POLISHED_BLACKSTONE);
                boolean edge = Math.abs(x) == 15 || Math.abs(z) == 15;
                for (int h = 1; h <= 5; h++)
                    set(w, x0 + x, y + h, z0 + z, edge ? Material.TINTED_GLASS : Material.AIR);
                if (edge) set(w, x0 + x, y + 6, z0 + z, Material.SEA_LANTERN);
            }
        }

        // 20 sel tertutup, jarak 56 blok agar voice chat tidak tembus
        List<Location> cells = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            int cx = x0 + 80 + (i % 5) * 56, cz = z0 + (i / 5) * 56;
            for (int x = -3; x <= 3; x++)
                for (int z = -3; z <= 3; z++)
                    for (int h = 0; h <= 5; h++) {
                        boolean wall = Math.abs(x) == 3 || Math.abs(z) == 3 || h == 0 || h == 5;
                        set(w, cx + x, y + h, cz + z, wall ? Material.POLISHED_BLACKSTONE_BRICKS : Material.AIR);
                    }
            set(w, cx, y + 5, cz, Material.SEA_LANTERN);
            cells.add(new Location(w, cx + 0.5, y + 1, cz + 0.5));
        }

        Location lobby = new Location(w, x0 + 0.5, y + 1, z0 + 0.5);
        getConfig().set("lobby", lobby);
        getConfig().set("cells", cells);
        saveConfig();
        admin.teleport(lobby);
        msg(admin, "Map selesai: 1 lobby dan 20 sel.");
    }

    private void set(World w, int x, int y, int z, Material m) {
        w.getBlockAt(x, y, z).setType(m, false);
    }

    private void start(Player admin) {
        if (running) { msg(admin, "Sudah berjalan."); return; }
        int min = Math.max(3, getConfig().getInt("min-players"));
        if (players.size() < min) { msg(admin, "Minimal " + min + " pemain."); return; }
        if (getConfig().getLocation("lobby") == null || cells().size() < players.size()) {
            msg(admin, "Atur /joh setlobby dan sel sebanyak pemain (/joh addcell).");
            return;
        }
        running = true;
        round = 0;
        List<UUID> list = new ArrayList<>(players);
        jack = list.get(random.nextInt(list.size()));
        for (UUID id : list) modes.put(id, Bukkit.getPlayer(id).getGameMode());
        for (UUID id : list) {
            Player p = Bukkit.getPlayer(id);
            p.setGameMode(GameMode.ADVENTURE);
            msg(p, id.equals(jack) ? "Kamu adalah JACK OF HEARTS. Menangkan dengan menipu!"
                    : "Cari dan singkirkan Jack of Hearts.");
        }
        discussion();
    }

    private void discussion() {
        answering = false;
        round++;
        timeLeft = getConfig().getInt("detik-diskusi");
        answers.clear();
        removeTags();
        Location lobby = getConfig().getLocation("lobby");
        for (UUID id : players) {
            Bukkit.getPlayer(id).teleport(lobby);
            suits.put(id, Suit.values()[random.nextInt(4)]);
        }
        for (UUID id : players) addTag(Bukkit.getPlayer(id));
        all("Ronde " + round + ": diskusi! Tanyakan lambang di atas kepalamu.");
    }

    private void solitary() {
        answering = true;
        timeLeft = getConfig().getInt("detik-menebak");
        removeTags();
        List<Location> cells = cells();
        int i = 0;
        for (UUID id : players) Bukkit.getPlayer(id).teleport(cells.get(i++));
        all("Masuk sel! Ketik /joh tebak <heart|diamond|spade|club>");
    }

    private void tick() {
        if (!running) return;
        for (UUID id : players) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) p.sendActionBar(Component.text(
                    (answering ? "Menebak: " : "Diskusi: ") + timeLeft + " detik"));
        }
        if (--timeLeft > 0) return;
        if (!answering) { solitary(); return; }
        for (UUID id : new ArrayList<>(players)) {
            if (running && answers.get(id) != suits.get(id)) eliminate(id, "salah menebak");
        }
        if (running) discussion();
    }

    private void eliminate(UUID id, String reason) {
        if (!players.remove(id)) return;
        removeTag(id);
        Player p = Bukkit.getPlayer(id);
        if (p != null) {
            p.getWorld().spawnParticle(Particle.EXPLOSION, p.getLocation().add(0, 1.5, 0), 3);
            p.getWorld().playSound(p.getLocation(), Sound.ENTITY_GENERIC_EXPLODE, 1f, 1f);
            p.setGameMode(GameMode.SPECTATOR);
            all(p.getName() + " tersingkir: " + reason);
        }
        if (id.equals(jack)) end("Jack of Hearts mati. Pemain MENANG!");
        else if (players.size() <= 2) end("Jack of Hearts MENANG!");
    }

    private void end(String result) {
        running = false;
        answering = false;
        removeTags();
        Player j = Bukkit.getPlayer(jack);
        all(result + (j != null ? " Jack-nya: " + j.getName() : ""));
        Location lobby = getConfig().getLocation("lobby");
        modes.forEach((id, mode) -> {
            Player p = Bukkit.getPlayer(id);
            if (p != null) {
                p.setGameMode(mode);
                p.teleport(lobby);
            }
        });
        modes.clear();
        players.clear();
    }

    private void addTag(Player p) {
        Suit s = suits.get(p.getUniqueId());
        TextDisplay tag = p.getWorld().spawn(p.getLocation(), TextDisplay.class, d -> {
            d.text(Component.text(s.text, s.color));
            d.setBillboard(Display.Billboard.CENTER);
            d.setPersistent(false);
        });
        p.hideEntity(this, tag); // pemilik tidak bisa melihat lambangnya sendiri
        p.addPassenger(tag);
        tags.put(p.getUniqueId(), tag);
    }

    private void removeTag(UUID id) {
        TextDisplay tag = tags.remove(id);
        if (tag != null) tag.remove();
    }

    private void removeTags() {
        tags.values().forEach(Entity::remove);
        tags.clear();
    }

    @SuppressWarnings("unchecked")
    private List<Location> cells() {
        return new ArrayList<>((List<Location>) getConfig().getList("cells", new ArrayList<Location>()));
    }

    private void msg(Player p, String text) {
        p.sendMessage(Component.text("[JoH] " + text, NamedTextColor.LIGHT_PURPLE));
    }

    private void all(String text) {
        Bukkit.broadcast(Component.text("[JoH] " + text, NamedTextColor.LIGHT_PURPLE));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        if (running && players.contains(id)) {
            GameMode mode = modes.remove(id);
            eliminate(id, "keluar server");
            if (mode != null) e.getPlayer().setGameMode(mode);
        } else {
            players.remove(id);
        }
    }

    @EventHandler
    public void onDamage(EntityDamageEvent e) {
        if (running && players.contains(e.getEntity().getUniqueId())) e.setCancelled(true);
    }
}
