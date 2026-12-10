package id.irwan.storage;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Material;
import org.bukkit.configuration.file.FileConfiguration;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** The values of config.yml, read once on every load. */
final class Settings {

    final String host;
    final int port;
    final String database;
    final String user;
    final String password;
    final int poolSize;
    final String realm;
    final int maxItems;

    private final List<String> suffixes = new ArrayList<>();
    private final Set<Material> materials = new HashSet<>();
    private final Set<Material> blocked = new HashSet<>();
    private final FileConfiguration config;

    Settings(@NotNull FileConfiguration config) {
        this.config = config;
        host = config.getString("database.host", "127.0.0.1");
        port = config.getInt("database.port", 3306);
        database = config.getString("database.name", "storage");
        user = config.getString("database.user", "storage");
        password = config.getString("database.password", "");
        poolSize = Math.max(1, config.getInt("database.pool-size", 4));
        realm = config.getString("realm", "realm");
        maxItems = Math.max(1, Math.min(27, config.getInt("max-items", 27)));

        for (String suffix : config.getStringList("gear.suffixes")) {
            suffixes.add(suffix.toUpperCase(Locale.ROOT));
        }
        read(config.getStringList("gear.materials"), materials);
        read(config.getStringList("gear.blocked-materials"), blocked);
    }

    private static void read(@NotNull List<String> names, @NotNull Set<Material> into) {
        for (String name : names) {
            final Material material = Material.matchMaterial(name);
            if (material != null) {
                into.add(material);
            }
        }
    }

    boolean isGear(@NotNull Material material) {
        if (material.isAir() || blocked.contains(material)) {
            return false;
        }
        if (materials.contains(material)) {
            return true;
        }
        final String name = material.name();
        for (String suffix : suffixes) {
            if (name.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    @NotNull String raw(@NotNull String path) {
        return config.getString("messages." + path, path);
    }

    @NotNull List<String> rawList(@NotNull String path) {
        return config.getStringList("messages." + path);
    }

    /** a message with the prefix and the placeholders ("%key%", value pairs) replaced */
    @NotNull Component message(@NotNull String path, String... pairs) {
        return component(raw("prefix") + raw(path), pairs);
    }

    @NotNull Component component(@NotNull String text, String... pairs) {
        String result = text;
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            result = result.replace("%" + pairs[i] + "%", pairs[i + 1]);
        }
        return LegacyComponentSerializer.legacyAmpersand().deserialize(result);
    }
}
