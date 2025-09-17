package pixik.ru.hoolfreerewards;

import org.bukkit.Bukkit;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.io.File;
import java.io.IOException;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.UUID;

public class HoolFreeRewards extends JavaPlugin {

    private FileConfiguration config;
    private FileConfiguration dataConfig;
    private File dataFile;
    private Connection connection;
    private final HashMap<UUID, BossBar> activeBossBars = new HashMap<>();
    private final HashMap<UUID, Integer> activeTasks = new HashMap<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        config = getConfig();

        setupDatabase();
        createDataFile();
        loadData();

        getLogger().info("hoolfreerewards plugin enabled!");
    }

    @Override
    public void onDisable() {
        for (Integer taskId : activeTasks.values()) {
            Bukkit.getScheduler().cancelTask(taskId);
        }

        for (BossBar bossBar : activeBossBars.values()) {
            bossBar.removeAll();
        }

        try {
            if (connection != null && !connection.isClosed()) {
                connection.close();
            }
        } catch (SQLException e) {
            getLogger().warning("Failed to close database connection: " + e.getMessage());
        }

        getLogger().info("hoolfreerewards plugin disabled!");
    }

    private void setupDatabase() {
        try {
            File dbFile = new File(getDataFolder(), "data.db");
            if (!dbFile.exists()) {
                dbFile.getParentFile().mkdirs();
                dbFile.createNewFile();
            }

            String url = "jdbc:sqlite:" + dbFile.getAbsolutePath();
            connection = DriverManager.getConnection(url);

            String createTable = "CREATE TABLE IF NOT EXISTS player_cooldowns (" +
                    "uuid TEXT PRIMARY KEY, " +
                    "last_used DATETIME, " +
                    "active INTEGER DEFAULT 0)";
            Statement stmt = connection.createStatement();
            stmt.execute(createTable);
            stmt.close();

        } catch (SQLException | IOException e) {
            getLogger().severe("Failed to setup database: " + e.getMessage());
        }
    }

    private void createDataFile() {
        dataFile = new File(getDataFolder(), "data.yml");
        if (!dataFile.exists()) {
            saveResource("data.yml", false);
        }
        dataConfig = YamlConfiguration.loadConfiguration(dataFile);
    }

    private void loadData() {
    }

    private void saveData() {
        try {
            dataConfig.save(dataFile);
        } catch (IOException e) {
            getLogger().warning("Failed to save data.yml: " + e.getMessage());
        }
    }

    private boolean hasCooldown(Player player) {
        try {
            String query = "SELECT last_used, active FROM player_cooldowns WHERE uuid = ?";
            PreparedStatement stmt = connection.prepareStatement(query);
            stmt.setString(1, player.getUniqueId().toString());
            ResultSet rs = stmt.executeQuery();

            if (rs.next()) {
                Timestamp lastUsed = rs.getTimestamp("last_used");
                boolean active = rs.getInt("active") == 1;

                if (active) {
                    return true;
                }

                if (lastUsed != null) {
                    LocalDateTime lastUsedTime = lastUsed.toLocalDateTime();
                    LocalDateTime now = LocalDateTime.now();
                    return lastUsedTime.plusMinutes(config.getInt("cooldown.duration-minutes")).isAfter(now);
                }
            }

            rs.close();
            stmt.close();

        } catch (SQLException e) {
            getLogger().warning("Database error: " + e.getMessage());
        }
        return false;
    }

    private void setCooldown(Player player) {
        try {
            String query = "INSERT OR REPLACE INTO player_cooldowns (uuid, last_used, active) VALUES (?, ?, ?)";
            PreparedStatement stmt = connection.prepareStatement(query);
            stmt.setString(1, player.getUniqueId().toString());
            stmt.setTimestamp(2, new Timestamp(System.currentTimeMillis()));
            stmt.setInt(3, 1);
            stmt.executeUpdate();
            stmt.close();

        } catch (SQLException e) {
            getLogger().warning("Failed to set cooldown: " + e.getMessage());
        }
    }

    private void completeCooldown(Player player) {
        try {
            String query = "UPDATE player_cooldowns SET active = 0 WHERE uuid = ?";
            PreparedStatement stmt = connection.prepareStatement(query);
            stmt.setString(1, player.getUniqueId().toString());
            stmt.executeUpdate();
            stmt.close();

        } catch (SQLException e) {
            getLogger().warning("Failed to complete cooldown: " + e.getMessage());
        }
    }

    private void giveDonate(Player player) {
        String permission = config.getString("donate.permission");
        String command = config.getString("donate.command")
                .replace("{player}", player.getName())
                .replace("{permission}", permission);

        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);

        String completeMessage = config.getString("cooldown.complete-message");
        player.sendMessage(completeMessage.replace("&", "§"));
    }

    private void startBossBarTimer(Player player) {
        int durationMinutes = config.getInt("cooldown.duration-minutes");
        final int[] timeLeft = {durationMinutes * 60}; // в секундах

        String title = config.getString("bossbar.title").replace("&", "§");
        BarColor color = BarColor.valueOf(config.getString("bossbar.color"));
        BarStyle style = BarStyle.valueOf(config.getString("bossbar.style"));

        BossBar bossBar = Bukkit.createBossBar(title, color, style);
        bossBar.setProgress(1.0);
        bossBar.addPlayer(player);
        activeBossBars.put(player.getUniqueId(), bossBar);

        int taskId = new BukkitRunnable() {
            @Override
            public void run() {
                if (!player.isOnline()) {
                    cancelTask(player);
                    return;
                }

                timeLeft[0]--;

                if (timeLeft[0] <= 0) {
                    giveDonate(player);
                    bossBar.removeAll();
                    activeBossBars.remove(player.getUniqueId());
                    activeTasks.remove(player.getUniqueId());
                    completeCooldown(player);
                    this.cancel();
                    return;
                }

                int minutes = timeLeft[0] / 60;
                int seconds = timeLeft[0] % 60;
                String timeText = String.format("%d:%02d", minutes, seconds);

                bossBar.setTitle(title.replace("{time}", timeText));
                bossBar.setProgress((double) timeLeft[0] / (durationMinutes * 60));
            }
        }.runTaskTimer(this, 0L, 20L).getTaskId();

        activeTasks.put(player.getUniqueId(), taskId);
    }

    private void cancelTask(Player player) {
        Integer taskId = activeTasks.get(player.getUniqueId());
        if (taskId != null) {
            Bukkit.getScheduler().cancelTask(taskId);
            activeTasks.remove(player.getUniqueId());
        }

        BossBar bossBar = activeBossBars.get(player.getUniqueId());
        if (bossBar != null) {
            bossBar.removeAll();
            activeBossBars.remove(player.getUniqueId());
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("Эта команда только для игроков!");
            return true;
        }

        Player player = (Player) sender;

        if (command.getName().equalsIgnoreCase("free")) {
            if (!player.hasPermission("hoolfreerewards.use")) {
                player.sendMessage(config.getString("messages.no-permission").replace("&", "§"));
                return true;
            }

            if (hasCooldown(player)) {
                player.sendMessage(config.getString("cooldown.already-active").replace("&", "§"));
                return true;
            }

            setCooldown(player);
            player.sendMessage(config.getString("cooldown.message").replace("&", "§"));
            startBossBarTimer(player);

            return true;
        }

        if (command.getName().equalsIgnoreCase("freereload") && player.hasPermission("hoolfreerewards.admin")) {
            reloadConfig();
            config = getConfig();
            player.sendMessage(config.getString("messages.reload").replace("&", "§"));
            return true;
        }

        return false;
    }
}