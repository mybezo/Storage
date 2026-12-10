package id.irwan.storage;

import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.inventory.InventoryAction;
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
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * The menu of the storage: 27 slots, nothing but the items. A click on an item of
 * the player's own inventory puts it in, a click on a stored item takes it out. The database work runs off the
 * main thread, one action at a time per player.
 */
final class StorageGui implements InventoryHolder {

    private static final int SIZE = 27;

    /** players whose last action has not finished */
    private static final Set<UUID> BUSY = new HashSet<>();

    private final StoragePlugin plugin;
    /** who looks at the menu */
    private final Player player;
    /** whose storage it is: the viewer, or a player a staff member looks at */
    private final String owner;
    private final String ownerName;
    private Inventory inventory;
    /** what the slots hold, same order as the slots */
    private List<Database.Row> rows = List.of();

    private StorageGui(@NotNull StoragePlugin plugin, @NotNull Player player, @NotNull String ownerName) {
        this.plugin = plugin;
        this.player = player;
        this.ownerName = ownerName;
        this.owner = ownerName.toLowerCase(Locale.ROOT);
    }

    @Override
    public @NotNull Inventory getInventory() {
        return inventory;
    }

    /** the storage of the player himself */
    static void open(@NotNull StoragePlugin plugin, @NotNull Player player) {
        new StorageGui(plugin, player, player.getName()).load(true);
    }

    /** the storage of someone else, for staff */
    static void openFor(@NotNull StoragePlugin plugin, @NotNull Player staff, @NotNull String targetName) {
        new StorageGui(plugin, staff, targetName).load(true);
    }

    private boolean foreign() {
        return !owner.equals(StoragePlugin.ownerOf(player));
    }

    // ---- loading and drawing ----

    /** reads the items from the database, then draws them on the main thread */
    private void load(boolean open) {
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                final List<Database.Row> list = plugin.database().page(owner, 0, SIZE);
                Bukkit.getScheduler().runTask(plugin, () -> {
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
        if (inventory == null) {
            final String title = foreign() ? settings.raw("gui.title-staff") : settings.raw("gui.title");
            inventory = Bukkit.createInventory(this, SIZE, settings.component(title, "player", ownerName));
        }
        inventory.clear();
        for (int i = 0; i < rows.size(); i++) {
            inventory.setItem(i, display(rows.get(i)));
        }
        if (open || player.getOpenInventory().getTopInventory().getHolder() != this) {
            player.openInventory(inventory);
        }
    }

    private @NotNull ItemStack display(@NotNull Database.Row row) {
        final ItemStack item = read(row);
        if (item != null) {
            return item;
        }
        final ItemStack broken = new ItemStack(Material.BARRIER);
        final ItemMeta meta = broken.getItemMeta();
        meta.displayName(plugin.settings().component(plugin.settings().raw("gui.broken-item"))
            .decoration(TextDecoration.ITALIC, false));
        broken.setItemMeta(meta);
        return broken;
    }

    private @Nullable ItemStack read(@NotNull Database.Row row) {
        try {
            return ItemStack.deserializeBytes(row.data());
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ---- actions ----

    /** a click on a stored item: it ends on the cursor (like a chest) or, with shift, in the inventory */
    private void click(int slot, boolean toCursor) {
        if (slot >= 0 && slot < rows.size()) {
            take(rows.get(slot), toCursor);
        }
    }

    /** takes a stored item out, the delete decides which realm gets it */
    private void take(@NotNull Database.Row row, boolean toCursor) {
        final Settings settings = plugin.settings();
        final ItemStack item = read(row);
        if (item == null) {
            return;
        }
        if (!toCursor && player.getInventory().firstEmpty() == -1) {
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
                deliver(item, toCursor);
            });
        });
    }

    /** gives a claimed item to the player, whatever is left goes back in the storage: it is never lost */
    private void deliver(@NotNull ItemStack item, boolean toCursor) {
        final Settings settings = plugin.settings();
        ItemStack rest = null;
        if (toCursor && player.getItemOnCursor().getType().isAir()) {
            player.setItemOnCursor(item);
        } else {
            final var left = player.getInventory().addItem(item);
            if (!left.isEmpty()) {
                rest = left.values().iterator().next();
            }
        }
        if (rest != null) {
            final byte[] data = rest.serializeAsBytes();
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
                () -> plugin.database().log(owner, "TAKE", settings.realm, logName(name)));
        }
        load(false);
    }

    /**
     * Puts an item in the storage. {@code remove} takes the item away from where the player had it (cursor or
     * inventory) and only runs once the item is accepted, so it cannot be used while it is on its way.
     */
    private void put(@NotNull ItemStack item, @NotNull Runnable remove) {
        final Settings settings = plugin.settings();
        if (item.getType().isAir()) {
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
        remove.run();
        final ItemStack taken = item.clone();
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
                        () -> plugin.database().log(owner, "STORE", settings.realm, logName(name)));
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

    /** staff actions are marked in the log with the staff member's name */
    private @NotNull String logName(@NotNull String item) {
        return foreign() ? item + " (by " + player.getName() + ")" : item;
    }

    private static @NotNull String nameOf(@NotNull ItemStack item) {
        final ItemMeta meta = item.getItemMeta();
        if (meta != null && meta.hasDisplayName() && meta.displayName() != null) {
            return PlainTextComponentSerializer.plainText().serialize(meta.displayName());
        }
        return item.getType().name();
    }

    // ---- events ----

    /** clicks in the player's own inventory that behave like in any chest and need no handling */
    private static final Set<InventoryAction> PLAIN = Set.of(
        InventoryAction.PICKUP_ALL, InventoryAction.PICKUP_HALF, InventoryAction.PICKUP_SOME,
        InventoryAction.PICKUP_ONE, InventoryAction.PLACE_ALL, InventoryAction.PLACE_SOME,
        InventoryAction.PLACE_ONE, InventoryAction.SWAP_WITH_CURSOR, InventoryAction.DROP_ALL_SLOT,
        InventoryAction.DROP_ONE_SLOT);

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
            final Inventory clicked = event.getClickedInventory();
            if (clicked == null) {
                event.setCancelled(true);
                return;
            }
            final boolean shift = event.isShiftClick();
            if (clicked == top) {
                // the menu never moves items by itself: it stores and takes through the database
                event.setCancelled(true);
                final ItemStack cursor = event.getCursor();
                if (!cursor.getType().isAir()) {
                    // an item dropped on the menu goes in, wherever it lands
                    gui.put(cursor.clone(), () -> gui.player.setItemOnCursor(null));
                } else if (shift || event.isLeftClick() || event.isRightClick()) {
                    gui.click(event.getSlot(), !shift);
                }
                return;
            }
            if (shift) {
                // shift-click on an item of the inventory sends it to the storage
                event.setCancelled(true);
                final int slot = event.getSlot();
                final ItemStack item = clicked.getItem(slot);
                if (item != null) {
                    gui.put(item.clone(), () -> clicked.setItem(slot, null));
                }
            } else if (!PLAIN.contains(event.getAction())) {
                event.setCancelled(true);
            }
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onDrag(@NotNull InventoryDragEvent event) {
            final Inventory top = event.getView().getTopInventory();
            if (!(top.getHolder() instanceof StorageGui gui)) {
                return;
            }
            // a stack dragged over the menu goes in
            if (event.getRawSlots().stream().anyMatch(slot -> slot < top.getSize())) {
                event.setCancelled(true);
                gui.put(event.getOldCursor().clone(), () -> gui.player.setItemOnCursor(null));
            }
        }

        @EventHandler
        public void onQuit(@NotNull PlayerQuitEvent event) {
            BUSY.remove(event.getPlayer().getUniqueId());
        }
    }
}
