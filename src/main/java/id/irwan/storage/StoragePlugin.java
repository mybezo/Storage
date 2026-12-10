package id.irwan.storage;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;

public final class StoragePlugin extends JavaPlugin {

    private Settings settings;
    private Database database;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (!connect()) {
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getServer().getPluginManager().registerEvents(new StorageGui.Listener(this), this);
    }

    @Override
    public void onDisable() {
        // players who look at the storage must not keep a menu that no longer works
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof StorageGui) {
                player.closeInventory();
            }
        }
        if (database != null) {
            database.close();
            database = null;
        }
    }

    /** reads the config and opens the database, returns whether it works */
    private boolean connect() {
        reloadConfig();
        settings = new Settings(getConfig());
        final Database opened;
        try {
            opened = new Database(settings);
            opened.init();
        } catch (RuntimeException | SQLException e) {
            getLogger().log(Level.SEVERE, "Cannot connect to the database, check database.* in config.yml", e);
            return false;
        }
        if (database != null) {
            database.close();
        }
        database = opened;
        return true;
    }

    @NotNull Settings settings() {
        return settings;
    }

    @NotNull Database database() {
        return database;
    }

    /** the key of a player: the name in lower case, Floodgate already gives Bedrock names their own prefix */
    static @NotNull String ownerOf(@NotNull Player player) {
        return player.getName().toLowerCase(Locale.ROOT);
    }

    @Override
    public boolean onCommand(
        @NotNull CommandSender sender, @NotNull Command command, @NotNull String label, String @NotNull [] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("storage.admin")) {
                sender.sendMessage(settings.message("no-permission"));
                return true;
            }
            if (connect()) {
                sender.sendMessage(settings.message("reloaded"));
            } else {
                sender.sendMessage(settings.message("error"));
            }
            return true;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage(settings.raw("player-only"));
            return true;
        }
        if (!player.hasPermission("storage.use")) {
            player.sendMessage(settings.message("no-permission"));
            return true;
        }
        StorageGui.open(this, player, 0);
        return true;
    }

    @Override
    public List<String> onTabComplete(
        @NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, String @NotNull [] args) {
        return args.length == 1 && sender.hasPermission("storage.admin") ? List.of("reload") : List.of();
    }
}
