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
        if (args.length > 0 && args[0].equalsIgnoreCase("view")) {
            if (!player.hasPermission("storage.staff")) {
                player.sendMessage(settings.message("staff-only"));
            } else if (args.length < 2) {
                player.sendMessage(settings.message("usage-staff"));
            } else {
                StorageGui.openFor(this, player, args[1]);
            }
            return true;
        }
        if (!player.hasPermission("storage.use")) {
            player.sendMessage(settings.message("no-permission"));
            return true;
        }
        StorageGui.open(this, player);
        return true;
    }

    @Override
    public List<String> onTabComplete(
        @NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, String @NotNull [] args) {
        if (args.length == 1) {
            final List<String> options = new java.util.ArrayList<>();
            if (sender.hasPermission("storage.staff")) {
                options.add("view");
            }
            if (sender.hasPermission("storage.admin")) {
                options.add("reload");
            }
            return options;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("view") && sender.hasPermission("storage.staff")) {
            final String prefix = args[1].toLowerCase(Locale.ROOT);
            return Bukkit.getOnlinePlayers().stream().map(Player::getName)
                .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
        }
        return List.of();
    }
}
