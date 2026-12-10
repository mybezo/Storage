package id.irwan.storage;

import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * The menu of the storage. It is a normal 27-slot chest: items move in and out like in an ender chest.
 * <p>
 * While a menu is open its owner is locked in the database, so no other realm (or staff member) can open the same
 * storage at the same time. Every change is written to the database right away, the lock is released when the
 * menu closes. Only gear may be put in.
 */
final class StorageGui implements InventoryHolder {

    private static final int SIZE = 27;
    /** how long a lock lives without being refreshed */
    private static final long LOCK_MILLIS = 120_000L;
    private static final long HEARTBEAT_TICKS = 20L * 30;
    private static final int MAX_RETRIES = 10;

    /** menus that are open on this server, main thread only */
    private static final Set<StorageGui> OPEN = new HashSet<>();

    private final StoragePlugin plugin;
    /** who looks at the menu */
    private final Player player;
    /** whose storage it is: the viewer, or a player a staff member looks at */
    private final String owner;
    private final String ownerName;
    /** identifies this menu in the lock */
    private final String holder;
    private final Inventory inventory;
    /** items that could not be read: their slot and original bytes, kept untouched and not movable */
    private final Map<Integer, byte[]> broken = new HashMap<>();

    private boolean saving;
    private boolean dirty;
    private boolean closing;
    private boolean dead;
    private int retries;
    private @Nullable BukkitTask heartbeat;

    private StorageGui(@NotNull StoragePlugin plugin, @NotNull Player player, @NotNull String ownerName) {
        this.plugin = plugin;
        this.player = player;
        this.ownerName = ownerName;
        this.owner = ownerName.toLowerCase(Locale.ROOT);
        this.holder = plugin.settings().realm + ":" + UUID.randomUUID();
        final Settings settings = plugin.settings();
        final String title = foreign() ? settings.raw("gui.title-staff") : settings.raw("gui.title");
        this.inventory = Bukkit.createInventory(this, SIZE, settings.component(title, "player", ownerName));
    }

    @Override
    public @NotNull Inventory getInventory() {
        return inventory;
    }

    private boolean foreign() {
        return !owner.equals(StoragePlugin.ownerOf(player));
    }

    // ---- opening ----

    /** Opens the storage of {@code ownerName} for {@code player}: the player's own, or one a staff member views. */
    static void open(@NotNull StoragePlugin plugin, @NotNull Player player, @NotNull String ownerName) {
        final StorageGui gui = new StorageGui(plugin, player, ownerName);
        final Settings settings = plugin.settings();
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            List<Database.Row> rows = null;
            boolean locked = false;
            try {
                final Database database = plugin.database();
                locked = database.lock(gui.owner, gui.holder, LOCK_MILLIS);
                if (locked) {
                    rows = database.load(gui.owner);
                }
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "Cannot open the storage of " + gui.owner, e);
                if (locked) {
                    gui.unlockQuietly();
                }
                Bukkit.getScheduler().runTask(plugin, () -> player.sendMessage(settings.message("error")));
                return;
            }
            final List<Database.Row> loaded = rows;
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (loaded == null) {
                    player.sendMessage(settings.message("locked"));
                } else if (!player.isOnline() || !plugin.isEnabled()) {
                    gui.unlockQuietly();
                } else {
                    gui.show(loaded);
                }
            });
        });
    }

    private void show(@NotNull List<Database.Row> rows) {
        // items with a known slot first, the rest fills the free slots
        final List<Database.Row> loose = new ArrayList<>();
        for (Database.Row row : rows) {
            if (row.slot() >= 0 && row.slot() < SIZE && inventory.getItem(row.slot()) == null && !broken.containsKey(row.slot())) {
                place(row.slot(), row.data());
            } else {
                loose.add(row);
            }
        }
        for (Database.Row row : loose) {
            final int free = freeSlot();
            if (free >= 0) {
                place(free, row.data());
            } else {
                // cannot happen with 27 slots and a limit of 27, but an item must never be dropped silently
                plugin.getLogger().severe("The storage of " + owner + " holds more items than the menu has slots");
            }
        }
        OPEN.add(this);
        heartbeat = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, () -> {
            try {
                plugin.database().lock(owner, holder, LOCK_MILLIS);
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "Cannot refresh the lock of " + owner, e);
            }
        }, HEARTBEAT_TICKS, HEARTBEAT_TICKS);
        player.openInventory(inventory);
        if (foreign()) {
            final String realm = plugin.settings().realm;
            final String staff = player.getName();
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> plugin.database().log(owner, "VIEW", realm, "by " + staff));
        }
    }

    private int freeSlot() {
        for (int i = 0; i < SIZE; i++) {
            if (inventory.getItem(i) == null && !broken.containsKey(i)) {
                return i;
            }
        }
        return -1;
    }

    private void place(int slot, byte @NotNull [] data) {
        try {
            inventory.setItem(slot, ItemStack.deserializeBytes(data));
        } catch (RuntimeException e) {
            broken.put(slot, data);
            final ItemStack marker = new ItemStack(Material.BARRIER);
            final ItemMeta meta = marker.getItemMeta();
            meta.displayName(plugin.settings().component(plugin.settings().raw("gui.broken-item"))
                .decoration(TextDecoration.ITALIC, false));
            marker.setItemMeta(meta);
            inventory.setItem(slot, marker);
        }
    }

    // ---- saving ----

    /** The content of the menu as it is now. */
    private @NotNull List<Database.Row> snapshot() {
        final List<Database.Row> rows = new ArrayList<>();
        for (int slot = 0; slot < SIZE; slot++) {
            final byte[] original = broken.get(slot);
            if (original != null) {
                rows.add(new Database.Row(slot, original));
                continue;
            }
            final ItemStack item = inventory.getItem(slot);
            if (item != null && !item.getType().isAir()) {
                rows.add(new Database.Row(slot, item.serializeAsBytes()));
            }
        }
        return rows;
    }

    /** Writes the menu to the database. Writes never overlap: a change that comes meanwhile is written next. */
    private void save() {
        if (dead) {
            return;
        }
        if (saving) {
            dirty = true;
            return;
        }
        saving = true;
        dirty = false;
        final List<Database.Row> rows = snapshot();
        final String realm = plugin.settings().realm;
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            boolean written = false;
            try {
                written = plugin.database().save(owner, holder, LOCK_MILLIS, realm, rows);
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "Cannot save the storage of " + owner, e);
            }
            final boolean ok = written;
            Bukkit.getScheduler().runTask(plugin, () -> finishSave(ok));
        });
    }

    private void finishSave(boolean ok) {
        saving = false;
        if (dead) {
            return;
        }
        if (ok) {
            retries = 0;
            if (dirty) {
                save();
            } else if (closing) {
                release();
            }
            return;
        }
        if (++retries > MAX_RETRIES) {
            plugin.getLogger().severe("Giving up saving the storage of " + owner + ", its items are kept as last saved");
            player.sendMessage(plugin.settings().message("error"));
            release();
            return;
        }
        // the database is not reachable: try again shortly, what is on screen is not lost
        if (retries == 1 && !closing) {
            player.sendMessage(plugin.settings().message("error"));
        }
        dirty = true;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!dead && !saving) {
                save();
            }
        }, 40L);
    }

    /** The menu is closed and written: the storage can be opened again. */
    private void release() {
        dead = true;
        OPEN.remove(this);
        if (heartbeat != null) {
            heartbeat.cancel();
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, this::unlockQuietly);
    }

    private void unlockQuietly() {
        try {
            plugin.database().unlock(owner, holder);
        } catch (SQLException | RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "Cannot release the lock of " + owner + " (it runs out by itself)", e);
        }
    }

    private void closed() {
        if (dead || closing) {
            return;
        }
        closing = true;
        save();
    }

    /** Server stop: writes every open menu at once, on this thread, because no task can run any more. */
    static void shutdown(@NotNull StoragePlugin plugin) {
        for (StorageGui gui : new ArrayList<>(OPEN)) {
            gui.dead = true;
            if (gui.heartbeat != null) {
                gui.heartbeat.cancel();
            }
            try {
                plugin.database().save(gui.owner, gui.holder, LOCK_MILLIS, plugin.settings().realm, gui.snapshot());
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "Cannot save the storage of " + gui.owner + " on shutdown", e);
            }
            gui.unlockQuietly();
            gui.player.closeInventory();
        }
        OPEN.clear();
    }

    // ---- events ----

    private boolean refuses(@Nullable ItemStack incoming) {
        if (incoming == null || incoming.getType().isAir()) {
            return false;
        }
        if (plugin.settings().isGear(incoming.getType())) {
            return false;
        }
        player.sendMessage(plugin.settings().message("not-gear"));
        return true;
    }

    static final class Listener implements org.bukkit.event.Listener {

        private final StoragePlugin plugin;

        Listener(@NotNull StoragePlugin plugin) {
            this.plugin = plugin;
        }

        /** checks what would enter the menu: only gear may go in, and a slot that holds a broken item stays */
        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void onClick(@NotNull InventoryClickEvent event) {
            final Inventory top = event.getView().getTopInventory();
            if (!(top.getHolder() instanceof StorageGui gui) || gui.dead) {
                return;
            }
            final Inventory clicked = event.getClickedInventory();
            if (clicked == null) {
                return;
            }
            final ClickType click = event.getClick();
            if (clicked == top) {
                if (gui.broken.containsKey(event.getSlot())) {
                    event.setCancelled(true);
                    return;
                }
                final ItemStack incoming;
                if (click == ClickType.NUMBER_KEY) {
                    incoming = gui.player.getInventory().getItem(event.getHotbarButton());
                } else if (click == ClickType.SWAP_OFFHAND) {
                    incoming = gui.player.getInventory().getItemInOffHand();
                } else {
                    incoming = event.getCursor();
                }
                if (gui.refuses(incoming)) {
                    event.setCancelled(true);
                }
            } else if (event.isShiftClick() && gui.refuses(event.getCurrentItem())) {
                // shift-click from the inventory sends the item to the menu
                event.setCancelled(true);
            }
        }

        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void onDrag(@NotNull InventoryDragEvent event) {
            final Inventory top = event.getView().getTopInventory();
            if (!(top.getHolder() instanceof StorageGui gui) || gui.dead) {
                return;
            }
            boolean touchesMenu = false;
            for (int raw : event.getRawSlots()) {
                if (raw < top.getSize()) {
                    touchesMenu = true;
                    if (gui.broken.containsKey(raw)) {
                        event.setCancelled(true);
                        return;
                    }
                }
            }
            if (touchesMenu && gui.refuses(event.getOldCursor())) {
                event.setCancelled(true);
            }
        }

        /** whatever changed in the menu is written to the database after the click */
        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void afterClick(@NotNull InventoryClickEvent event) {
            changed(event.getView().getTopInventory());
        }

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void afterDrag(@NotNull InventoryDragEvent event) {
            changed(event.getView().getTopInventory());
        }

        private void changed(@NotNull Inventory top) {
            if (top.getHolder() instanceof StorageGui gui && !gui.dead && plugin.isEnabled()) {
                // one tick later, when the click has changed the inventory
                Bukkit.getScheduler().runTask(plugin, gui::save);
            }
        }

        @EventHandler
        public void onClose(@NotNull InventoryCloseEvent event) {
            if (event.getInventory().getHolder() instanceof StorageGui gui && plugin.isEnabled()) {
                gui.closed();
            }
        }
    }
}
