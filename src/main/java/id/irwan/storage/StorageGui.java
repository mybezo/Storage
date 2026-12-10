package id.irwan.storage;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * The menu of the storage: the items on top (one page of 45), the buttons in the last row. A click on an item of
 * the player's own inventory puts it in, a click on a stored item takes it out. The database work runs off the
 * main thread, one action at a time per player.
 */
final class StorageGui implements InventoryHolder {

    private static final int PAGE_SIZE = 45;
    private static final int SIZE = 54;
    private static final int PREVIOUS = 45;
    private static final int INFO = 49;
    private static final int NEXT = 53;

    /** players whose last action has not finished */
    private static final Set<UUID> BUSY = new HashSet<>();

    private final StoragePlugin plugin;
    private final Player player;
    private final String owner;
    private Inventory inventory;
    private int page;
    private int total;
    /** what the slots of the current page hold, same order as the slots */
    private List<Database.Row> rows = List.of();

    private StorageGui(@NotNull StoragePlugin plugin, @NotNull Player player, int page) {
        this.plugin = plugin;
        this.player = player;
        this.owner = StoragePlugin.ownerOf(player);
        this.page = page;
    }

    @Override
    public @NotNull Inventory getInventory() {
        return inventory;
    }

    static void open(@NotNull StoragePlugin plugin, @NotNull Player player, int page) {
        new StorageGui(plugin, player, page).load(true);
    }

    // ---- loading and drawing ----

    /** reads the page from the database, then draws it on the main thread */
    private void load(boolean open) {
        final int wanted = Math.max(0, page);
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                final Database database = plugin.database();
                final int count = database.count(owner);
                final int pages = Math.max(1, (count + PAGE_SIZE - 1) / PAGE_SIZE);
                final int shown = Math.min(wanted, pages - 1);
                final List<Database.Row> list = database.page(owner, shown * PAGE_SIZE, PAGE_SIZE);
                Bukkit.getScheduler().runTask(plugin, () -> {
                    page = shown;
                    total = count;
                    rows = list;
                    draw(open);
                });
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "Cannot read the storage of " + owner, e);
                Bukkit.getScheduler().runTask(plugin, () -> player.sendMessage(plugin.settings().message("error")));
            }
        });
    }

    private void draw(boolean open) {
        if (!player.isOnline()) {
            return;
        }
        final Settings settings = plugin.settings();
        final int pages = Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE);
        if (inventory == null) {
            inventory = Bukkit.createInventory(this, SIZE, settings.component(
                settings.raw("title"), "page", Integer.toString(page + 1), "pages", Integer.toString(pages)));
        }
        inventory.clear();
        for (int i = 0; i < rows.size(); i++) {
            inventory.setItem(i, display(rows.get(i)));
        }
        if (page > 0) {
            inventory.setItem(PREVIOUS, button(Material.ARROW, settings.raw("gui.previous")));
        }
        if (page < pages - 1) {
            inventory.setItem(NEXT, button(Material.ARROW, settings.raw("gui.next")));
        }
        final List<Component> lore = new ArrayList<>();
        for (String line : settings.rawList("gui.info-lore")) {
            lore.add(settings.component(line, "count", Integer.toString(total), "max", Integer.toString(settings.maxItems))
                .decoration(TextDecoration.ITALIC, false));
        }
        final ItemStack info = new ItemStack(Material.CHEST);
        final ItemMeta meta = info.getItemMeta();
        meta.displayName(settings.component(settings.raw("gui.info-name")).decoration(TextDecoration.ITALIC, false));
        meta.lore(lore);
        info.setItemMeta(meta);
        inventory.setItem(INFO, info);

        if (open || player.getOpenInventory().getTopInventory().getHolder() != this) {
            player.openInventory(inventory);
        }
    }

    private @NotNull ItemStack button(@NotNull Material material, @NotNull String name) {
        final ItemStack item = new ItemStack(material);
        final ItemMeta meta = item.getItemMeta();
        meta.displayName(plugin.settings().component(name).decoration(TextDecoration.ITALIC, false));
        item.setItemMeta(meta);
        return item;
    }

    /** the stored item with a hint line, the stored bytes are never changed */
    private @NotNull ItemStack display(@NotNull Database.Row row) {
        final ItemStack item = read(row);
        if (item == null) {
            return button(Material.BARRIER, plugin.settings().raw("gui.broken-item"));
        }
        final ItemMeta meta = item.getItemMeta();
        final List<Component> lore = meta.hasLore() && meta.lore() != null ? new ArrayList<>(meta.lore()) : new ArrayList<>();
        lore.add(Component.empty());
        lore.add(plugin.settings().component(plugin.settings().raw("gui.take-hint")).decoration(TextDecoration.ITALIC, false));
        meta.lore(lore);
        item.setItemMeta(meta);
        return item;
    }

    private @Nullable ItemStack read(@NotNull Database.Row row) {
        try {
            return ItemStack.deserializeBytes(row.data());
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ---- actions ----

    private void click(int slot) {
        if (slot == PREVIOUS && page > 0) {
            page--;
            load(false);
        } else if (slot == NEXT) {
            page++;
            load(false);
        } else if (slot >= 0 && slot < rows.size()) {
            take(rows.get(slot));
        }
    }

    /** takes a stored item out, the delete decides which realm gets it */
    private void take(@NotNull Database.Row row) {
        final Settings settings = plugin.settings();
        final ItemStack item = read(row);
        if (item == null) {
            return;
        }
        if (player.getInventory().firstEmpty() == -1) {
            player.sendMessage(settings.message("inventory-full"));
            return;
        }
        if (!BUSY.add(player.getUniqueId())) {
            player.sendMessage(settings.message("busy"));
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            boolean claimed = false;
            try {
                claimed = plugin.database().claim(row.id(), owner);
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "Cannot take an item out of the storage of " + owner, e);
            }
            final boolean done = claimed;
            Bukkit.getScheduler().runTask(plugin, () -> {
                BUSY.remove(player.getUniqueId());
                if (!done) {
                    player.sendMessage(settings.message("already-taken"));
                    load(false);
                    return;
                }
                final var left = player.getInventory().addItem(item);
                if (!left.isEmpty()) {
                    // the inventory filled up meanwhile: the item goes back, it is never lost
                    final byte[] data = item.serializeAsBytes();
                    Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                        try {
                            plugin.database().insertForce(owner, data, settings.realm);
                        } catch (SQLException | RuntimeException e) {
                            plugin.getLogger().log(Level.SEVERE, "Could not put back an item of " + owner, e);
                        }
                    });
                } else {
                    final String name = nameOf(item);
                    player.sendMessage(settings.message("taken", "item", name));
                    Bukkit.getScheduler().runTaskAsynchronously(plugin,
                        () -> plugin.database().log(owner, "TAKE", settings.realm, name));
                }
                load(false);
            });
        });
    }

    /** puts the item of a slot of the player's inventory in the storage */
    private void put(@NotNull Inventory source, int slot) {
        final Settings settings = plugin.settings();
        final ItemStack item = source.getItem(slot);
        if (item == null || item.getType().isAir()) {
            return;
        }
        if (!settings.isGear(item.getType())) {
            player.sendMessage(settings.message("not-gear"));
            return;
        }
        if (!BUSY.add(player.getUniqueId())) {
            player.sendMessage(settings.message("busy"));
            return;
        }
        // out of the inventory first, so it cannot be used or moved while it is on its way
        final ItemStack taken = item.clone();
        source.setItem(slot, null);
        final byte[] data = taken.serializeAsBytes();
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            boolean stored = false;
            boolean failed = false;
            try {
                stored = plugin.database().insert(owner, data, settings.realm, settings.maxItems);
            } catch (SQLException | RuntimeException e) {
                failed = true;
                plugin.getLogger().log(Level.WARNING, "Cannot store an item of " + owner, e);
            }
            final boolean done = stored;
            final boolean error = failed;
            Bukkit.getScheduler().runTask(plugin, () -> {
                BUSY.remove(player.getUniqueId());
                if (done) {
                    final String name = nameOf(taken);
                    player.sendMessage(settings.message("stored", "item", name));
                    Bukkit.getScheduler().runTaskAsynchronously(plugin,
                        () -> plugin.database().log(owner, "STORE", settings.realm, name));
                } else {
                    // not stored: the item goes back to the player
                    final var left = player.getInventory().addItem(taken);
                    left.values().forEach(rest -> player.getWorld().dropItemNaturally(player.getLocation(), rest));
                    player.sendMessage(error
                        ? settings.message("error")
                        : settings.message("full", "max", Integer.toString(settings.maxItems)));
                }
                load(false);
            });
        });
    }

    private static @NotNull String nameOf(@NotNull ItemStack item) {
        final ItemMeta meta = item.getItemMeta();
        if (meta != null && meta.hasDisplayName() && meta.displayName() != null) {
            return PlainTextComponentSerializer.plainText().serialize(meta.displayName());
        }
        return item.getType().name();
    }

    // ---- events ----

    static final class Listener implements org.bukkit.event.Listener {

        private final StoragePlugin plugin;

        Listener(@NotNull StoragePlugin plugin) {
            this.plugin = plugin;
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onClick(@NotNull InventoryClickEvent event) {
            final Inventory top = event.getView().getTopInventory();
            if (!(top.getHolder() instanceof StorageGui gui)) {
                return;
            }
            // nothing moves by itself in this menu: every click is handled here
            event.setCancelled(true);
            final Inventory clicked = event.getClickedInventory();
            if (clicked == null) {
                return;
            }
            if (clicked == top) {
                gui.click(event.getSlot());
            } else if (clicked == gui.player.getInventory()) {
                gui.put(clicked, event.getSlot());
            }
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onDrag(@NotNull InventoryDragEvent event) {
            if (event.getView().getTopInventory().getHolder() instanceof StorageGui) {
                event.setCancelled(true);
            }
        }

        @EventHandler
        public void onQuit(@NotNull PlayerQuitEvent event) {
            BUSY.remove(event.getPlayer().getUniqueId());
        }
    }
}
