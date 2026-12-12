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
    /** whether items can be taken out on the realm they were stored from */
    final boolean allowOwnTake;

    private final List<String> suffixes = new ArrayList<>();
    private final Set<Material> materials = new HashSet<>();
    private final Set<Material> blocked = new HashSet<>();
    private final List<String> oreSuffixes = new ArrayList<>();
    private final Set<Material> oreMaterials = new HashSet<>();
    private final Set<Material> extra = new HashSet<>();
    private final boolean depositGear;
    private final boolean depositOre;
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
        allowOwnTake = config.getBoolean("allow-own-take", true);

        for (String suffix : config.getStringList("gear.suffixes")) {
            suffixes.add(suffix.toUpperCase(Locale.ROOT));
        }
        read(config.getStringList("gear.materials"), materials);
        read(config.getStringList("gear.blocked-materials"), blocked);
        for (String suffix : config.getStringList("ore.suffixes")) {
            oreSuffixes.add(suffix.toUpperCase(Locale.ROOT));
        }
        read(config.getStringList("ore.materials"), oreMaterials);
        final String base = "deposit." + realm + ".";
        depositGear = config.getBoolean(base + "gear", true);
        depositOre = config.getBoolean(base + "ore", false);
        read(config.getStringList(base + "materials"), extra);
    }

    private static void read(@NotNull List<String> names, @NotNull Set<Material> into) {
        for (String name : names) {
            final Material material = Material.matchMaterial(name);
            if (material != null) {
                into.add(material);
            }
        }
    }

    /** whether this realm accepts the material: gear and/or ore (as configured for the realm) or a listed item */
    boolean canDeposit(@NotNull Material material) {
        if (material.isAir() || blocked.contains(material)) {
            return false;
        }
        if (extra.contains(material)) {
            return true;
        }
        return (depositGear && matches(material, suffixes, materials))
            || (depositOre && matches(material, oreSuffixes, oreMaterials));
    }

    private static boolean matches(@NotNull Material material, @NotNull List<String> endings, @NotNull Set<Material> listed) {
        if (listed.contains(material)) {
            return true;
        }
        final String name = material.name();
        for (String ending : endings) {
            if (name.endsWith(ending)) {
                return true;
            }
        }
        return false;
    }

    @NotNull String raw(@NotNull String path) {
        final String text = config.getString("messages." + path);
        return text != null ? text : path;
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
