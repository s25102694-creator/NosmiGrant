package ru.nosmiworld.nosmigrant;

import net.md_5.bungee.api.ChatColor;
import net.milkbowl.vault.permission.Permission;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.command.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class NosmiGrant extends JavaPlugin implements TabCompleter {

    private static final Pattern HEX = Pattern.compile("&#([A-Fa-f0-9]{6})");
    private static final long MONTH_MS = 31L * 24L * 60L * 60L * 1000L;

    private File dataFile;
    private YamlConfiguration dataConfig;
    private Permission perms;

    // Точные веса всех твоих групп из RealPermissions
    private static final Map<String, Integer> RANK_WEIGHTS = Map.ofEntries(
            Map.entry("player", 10),
            Map.entry("strag", 20),
            Map.entry("dyavol", 30),
            Map.entry("alhimik", 40),
            Map.entry("hranitel", 50),
            Map.entry("magistr", 60),
            Map.entry("feim", 70),
            Map.entry("nosmik", 80),
            Map.entry("toper", 90),
            Map.entry("sponsor", 100),
            Map.entry("media", 110),
            Map.entry("custom", 120),
            Map.entry("downer", 125),
            Map.entry("dedmoroz", 125),
            Map.entry("helper", 130),
            Map.entry("moderator", 140),
            Map.entry("admin", 150),
            Map.entry("kurator", 160),
            Map.entry("kuratormedia", 170),
            Map.entry("owner", 200)
    );

    // Ранги для /grant с PNG-плашками из NosmiRP
    private enum GrantRank {
        STRAG("Strag", "&f\uE001", 20),
        DYAVOL("Dyavol", "&f\uE002", 30),
        ALHIMIK("Alhimik", "&f\uE003", 40),
        HRANITEL("Hranitel", "&f\uE004", 50);

        final String rpName;
        final String pngIcon;
        final int weight;

        GrantRank(String rpName, String pngIcon, int weight) {
            this.rpName = rpName;
            this.pngIcon = pngIcon;
            this.weight = weight;
        }

        static GrantRank match(String input) {
            String s = input.toLowerCase(Locale.ROOT);
            if (s.equals("strag") || s.equals("страж")) return STRAG;
            if (s.equals("dyavol") || s.equals("дьявол")) return DYAVOL;
            if (s.equals("alhimik") || s.equals("алхимик")) return ALHIMIK;
            if (s.equals("hranitel") || s.equals("хранитель")) return HRANITEL;
            return null;
        }
    }

    @Override
    public void onEnable() {
        RegisteredServiceProvider<Permission> rsp = Bukkit.getServicesManager().getRegistration(Permission.class);
        if (rsp != null) perms = rsp.getProvider();

        loadData();
        if (getCommand("grant") != null) {
            getCommand("grant").setTabCompleter(this);
        }

        new BukkitRunnable() {
            @Override
            public void run() {
                checkExpiredGrants();
            }
        }.runTaskTimer(this, 200L, 6000L);
    }

    @Override
    public void onDisable() {
        saveData();
    }

    private int getLimitFor(Player sender, GrantRank rank) {
        if (sender.hasPermission("nosmigrant.downer")) {
            return switch (rank) {
                case STRAG -> 3;
                case DYAVOL -> 1;
                case ALHIMIK -> 1;
                case HRANITEL -> 1;
            };
        }
        if (sender.hasPermission("nosmigrant.custom")) {
            return switch (rank) {
                case STRAG -> 2;
                case DYAVOL -> 1;
                case ALHIMIK -> 1;
                case HRANITEL -> 0;
            };
        }
        return 0;
    }

    private boolean canUseGrant(Player p) {
        return p.hasPermission("nosmigrant.custom") || p.hasPermission("nosmigrant.downer") || p.hasPermission("nosmigrant.admin");
    }
    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Только для игроков!");
            return true;
        }

        if (!canUseGrant(p)) {
            p.sendMessage(color("&cВыдача донатов доступна только от привилегии &f\uE00A &cи выше!"));
            return true;
        }

        // Показать доступные лимиты, если ввели просто /grant
        if (args.length < 2) {
            p.sendMessage(color("&#FFB700╔════════════════════════════════════╗"));
            p.sendMessage(color("&#FFD700║  &fИспользование: &#55FF55/grant <ник> <донат>"));
            p.sendMessage(color("&#FFD700║  &fВаши доступные выдачи (на 31 день):"));
            for (GrantRank r : GrantRank.values()) {
                int max = getLimitFor(p, r);
                if (max > 0) {
                    int used = getActiveCooldowns(p.getUniqueId(), r).size();
                    int left = Math.max(0, max - used);
                    p.sendMessage(color("&#FFD700║   &8▪ " + r.pngIcon + " &7— осталось: &#55FF55" + left + "&7/" + max));
                }
            }
            p.sendMessage(color("&#FFB700╚════════════════════════════════════╝"));
            return true;
        }

        // Админский сброс кулдаунов: /grant reset <ник>
        if (args[0].equalsIgnoreCase("reset") && p.hasPermission("nosmigrant.admin")) {
            Player t = Bukkit.getPlayerExact(args[1]);
            if (t == null) {
                p.sendMessage(color("&cИгрок не в сети!"));
                return true;
            }
            dataConfig.set("cooldowns." + t.getUniqueId(), null);
            saveData();
            p.sendMessage(color("&#55FF55✔ Кулдауны выдачи донатов для &f" + t.getName() + " &aсброшены!"));
            return true;
        }

        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            p.sendMessage(color("&cИгрок &f" + args[0] + " &cдолжен быть в сети!"));
            return true;
        }

        if (target.getUniqueId().equals(p.getUniqueId()) && !p.hasPermission("nosmigrant.admin")) {
            p.sendMessage(color("&cНельзя выдать донат самому себе!"));
            return true;
        }

        GrantRank rank = GrantRank.match(args[1]);
        if (rank == null) {
            p.sendMessage(color("&cНеверный донат! Доступны: &eStrag&c, &cDyavol&c, &bAlhimik&c, &#306cd3Hranitel"));
            return true;
        }

        int maxLimit = getLimitFor(p, rank);
        if (maxLimit <= 0 && !p.hasPermission("nosmigrant.admin")) {
            p.sendMessage(color("&cВаша привилегия не позволяет выдавать донат " + rank.pngIcon + "&c!"));
            return true;
        }

        // Проверка: у получателя уже такой же или более высокий донат (лимит НЕ списывается!)
        int targetWeight = getPlayerRankWeight(target);
        if (targetWeight >= rank.weight && !p.hasPermission("nosmigrant.admin")) {
            p.sendMessage(color("&cВыдать невозможно: у игрока &f" + target.getName() + " &cдонат такой же или выше!"));
            return true;
        }

        // Проверка кулдауна (31 день на каждый слот)
        List<Long> timestamps = getActiveCooldowns(p.getUniqueId(), rank);
        if (timestamps.size() >= maxLimit && !p.hasPermission("nosmigrant.admin")) {
            long earliest = Collections.min(timestamps);
            long waitMs = MONTH_MS - (System.currentTimeMillis() - earliest);
            p.sendMessage(color("&cВы исчерпали лимит выдачи " + rank.pngIcon + " &7(" + maxLimit + "/" + maxLimit + ")&c!"));
            p.sendMessage(color("&7Следующая выдача будет доступна через: &#FFD700" + formatDuration(waitMs)));
            return true;
        }

        // Записываем кулдаун (31 день) и срок действия доната у получателя
        long now = System.currentTimeMillis();
        timestamps.add(now);
        dataConfig.set("cooldowns." + p.getUniqueId() + "." + rank.name(), timestamps);
        dataConfig.set("active." + target.getUniqueId() + ".name", target.getName());
        dataConfig.set("active." + target.getUniqueId() + ".rank", rank.rpName);
        dataConfig.set("active." + target.getUniqueId() + ".expires", now + MONTH_MS);
        saveData();

        // Выдаем ранг в RealPermissions
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "rp setrank " + target.getName() + " " + rank.rpName);

        // Красивое объявление на весь сервер с PNG-плашкой доната
        Bukkit.broadcastMessage("");
        Bukkit.broadcastMessage(color("&#FFB700╔══════════════════════════════════════════╗"));
        Bukkit.broadcastMessage(color("&#FFD700║  &#FFF3B0Игрок &#FFD700&l" + p.getName() + " &#FFF3B0подарил донат " + rank.pngIcon));
        Bukkit.broadcastMessage(color("&#FFD700║  &#FFF3B0игроку &#55FF55&l" + target.getName() + " &#FFF3B0на &#FF6A00&l31 день&f!"));
        Bukkit.broadcastMessage(color("&#FFB700╚══════════════════════════════════════════╝"));
        Bukkit.broadcastMessage("");

        for (Player online : Bukkit.getOnlinePlayers()) {
            online.playSound(online.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.3f);
        }

        return true;
    }

    private int getPlayerRankWeight(Player target) {
        if (target.isOp()) return 999;
        int maxWeight = 10; // Player по умолчанию

        if (perms != null) {
            String primary = perms.getPrimaryGroup(target);
            if (primary != null) {
                maxWeight = Math.max(maxWeight, RANK_WEIGHTS.getOrDefault(primary.toLowerCase(Locale.ROOT), 10));
            }
            for (String grp : perms.getPlayerGroups(target)) {
                maxWeight = Math.max(maxWeight, RANK_WEIGHTS.getOrDefault(grp.toLowerCase(Locale.ROOT), 10));
            }
        }
        return maxWeight;
    }

    private List<Long> getActiveCooldowns(UUID uuid, GrantRank rank) {
        String path = "cooldowns." + uuid + "." + rank.name();
        List<Long> raw = dataConfig.getLongList(path);
        long now = System.currentTimeMillis();
        List<Long> valid = new ArrayList<>();
        for (Long ts : raw) {
            if (now - ts < MONTH_MS) {
                valid.add(ts);
            }
        }
        if (valid.size() != raw.size()) {
            dataConfig.set(path, valid);
            saveData();
        }
        return valid;
    }

    private void checkExpiredGrants() {
        ConfigurationSection sec = dataConfig.getConfigurationSection("active");
        if (sec == null) return;
        long now = System.currentTimeMillis();
        boolean changed = false;

        for (String uuidStr : new ArrayList<>(sec.getKeys(false))) {
            long expires = sec.getLong(uuidStr + ".expires", 0L);
            if (expires > 0 && now >= expires) {
                String playerName = sec.getString(uuidStr + ".name", "");
                if (!playerName.isEmpty()) {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "rp setrank " + playerName + " Player");
                    Player online = Bukkit.getPlayer(UUID.fromString(uuidStr));
                    if (online != null && online.isOnline()) {
                        online.sendMessage(color("&#FFB700[NosmiWorld] &fСрок действия вашего подаренного доната (31 день) истёк!"));
                    }
                }
                dataConfig.set("active." + uuidStr, null);
                changed = true;
            }
        }
        if (changed) saveData();
    }

    private String formatDuration(long ms) {
        long totalSec = Math.max(1, ms / 1000L);
        long days = totalSec / 86400L;
        long hours = (totalSec % 86400L) / 3600L;
        long mins = (totalSec % 3600L) / 60L;
        return days + "д " + hours + "ч " + mins + "м";
    }

    private void loadData() {
        dataFile = new File(getDataFolder(), "grants.yml");
        if (!dataFile.exists()) {
            dataFile.getParentFile().mkdirs();
            try {
                dataFile.createNewFile();
            } catch (IOException ignored) {
            }
        }
        dataConfig = YamlConfiguration.loadConfiguration(dataFile);
    }

    private synchronized void saveData() {
        if (dataFile == null) return;
        try {
            dataConfig.save(dataFile);
        } catch (IOException ignored) {
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!(sender instanceof Player p) || !canUseGrant(p)) return List.of();
        if (args.length == 1) {
            List<String> list = new ArrayList<>();
            for (Player online : Bukkit.getOnlinePlayers()) list.add(online.getName());
            if (p.hasPermission("nosmigrant.admin")) list.add("reset");
            return list;
        }
        if (args.length == 2) {
            if (args[0].equalsIgnoreCase("reset") && p.hasPermission("nosmigrant.admin")) {
                List<String> list = new ArrayList<>();
                for (Player online : Bukkit.getOnlinePlayers()) list.add(online.getName());
                return list;
            }
            List<String> ranks = new ArrayList<>();
            for (GrantRank r : GrantRank.values()) {
                if (getLimitFor(p, r) > 0 || p.hasPermission("nosmigrant.admin")) {
                    ranks.add(r.rpName);
                }
            }
            return ranks;
        }
        return List.of();
    }

    private String color(String text) {
        Matcher matcher = HEX.matcher(text);
        StringBuffer buffer = new StringBuffer();
        while (matcher.find()) {
            matcher.appendReplacement(buffer, ChatColor.of("#" + matcher.group(1)).toString());
        }
        matcher.appendTail(buffer);
        return ChatColor.translateAlternateColorCodes('&', buffer.toString());
    }
}
