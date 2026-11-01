package de.erethon.mccinema.video.film;

import com.destroystokyo.paper.event.player.PlayerStopSpectatingEntityEvent;
import de.erethon.mccinema.MCCinema;
import de.erethon.mccinema.screen.Screen;
import net.kyori.adventure.key.Key;
import org.bukkit.GameMode;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class FilmSpectatorCamera implements Listener {
    private static final double REFERENCE_VERTICAL_FOV = Math.toRadians(70.0);
    private static final double REFERENCE_ASPECT_RATIO = 16.0 / 9.0;
    private static final double MAX_CAMERA_DISTANCE = 16.0;
    private static final double SCREEN_RAY_OFFSET = 0.25;
    private static final double WALL_CLEARANCE = 0.75;
    private static final String POST_EFFECT = "mcc:fullscreen";
    private record PreviousView(Location location, GameMode gameMode, UUID spectatorTarget) {}

    private final MCCinema plugin;
    private final TextDisplay anchor;
    private final Key postEffect;
    private final Map<UUID, PreviousView> viewers = new HashMap<>();
    private boolean closed;

    public FilmSpectatorCamera(MCCinema plugin, Screen screen, Key postEffect) {
        this.plugin = plugin;
        this.postEffect = postEffect;
        Location center = screen.getCenterLocation();
        if (center == null || center.getWorld() == null || screen.getFacing() == null) {
            throw new IllegalArgumentException("Screen has no camera position");
        }
        Vector towardViewer = screen.getFacing().getOppositeFace().getDirection();
        double tangent = Math.tan(REFERENCE_VERTICAL_FOV / 2.0);
        double horizontalFit = screen.getMapWidth() / (2.0 * tangent * REFERENCE_ASPECT_RATIO);
        double verticalFit = screen.getMapHeight() / (2.0 * tangent);
        double distance = Math.min(MAX_CAMERA_DISTANCE, Math.max(1.25, Math.max(horizontalFit, verticalFit)));

        Location rayStart = center.clone().add(towardViewer.clone().multiply(SCREEN_RAY_OFFSET));
        RayTraceResult wall = center.getWorld().rayTraceBlocks(rayStart, towardViewer,
            distance + WALL_CLEARANCE, FluidCollisionMode.NEVER, true);
        if (wall != null) {
            double wallDistance = wall.getHitPosition().distance(center.toVector());
            distance = Math.min(distance, wallDistance - WALL_CLEARANCE);
        }
        if (distance < 0.5) throw new IllegalArgumentException("No clear space in front of the screen for a camera");
        Location camera = center.clone().add(towardViewer.multiply(distance));
        camera.setDirection(center.toVector().subtract(camera.toVector()));
        anchor = center.getWorld().spawn(camera, TextDisplay.class, display -> {
            display.text(net.kyori.adventure.text.Component.empty());
            display.setPersistent(false);
            display.setInvulnerable(true);
            display.setGravity(false);
        });
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    public void add(Player player) {
        if (closed || viewers.containsKey(player.getUniqueId())) return;
        NamespacedKey returnKey = returnKey(plugin);
        if (player.getPersistentDataContainer().has(returnKey, PersistentDataType.STRING)) {
            if (!restoreMarkedViewer(plugin, player)
                || player.getPersistentDataContainer().has(returnKey, PersistentDataType.STRING)) {
                throw new IllegalStateException("Could not restore the previous fullscreen camera session");
            }
        }
        Entity target = player.getSpectatorTarget();
        PreviousView old = new PreviousView(player.getLocation().clone(), player.getGameMode(),
            target == null ? null : target.getUniqueId());
        player.getPersistentDataContainer().set(returnKey, PersistentDataType.STRING, serialize(old));
        try {
            // Persist the return point before any spectator state can be saved.
            player.saveData();
        } catch (RuntimeException failure) {
            player.getPersistentDataContainer().remove(returnKey);
            throw failure;
        }
        viewers.put(player.getUniqueId(), old);
        try {
            if (!player.teleport(anchor.getLocation())) throw new IllegalStateException("Camera teleport was cancelled");
            player.setGameMode(GameMode.SPECTATOR);
            player.setSpectatorTarget(anchor);
            player.postEffects().add(postEffect);
        } catch (RuntimeException failure) {
            try {
                remove(player);
            } catch (RuntimeException restoreFailure) {
                failure.addSuppressed(restoreFailure);
            }
            throw failure;
        }
    }

    public void remove(Player player) {
        PreviousView old = viewers.remove(player.getUniqueId());
        if (old == null) return;
        try {
            restore(player, old, plugin, postEffect);
        } catch (RuntimeException failure) {
            viewers.put(player.getUniqueId(), old);
            throw failure;
        }
    }

    public static boolean restoreMarkedViewer(MCCinema plugin, Player player) {
        NamespacedKey key = returnKey(plugin);
        String saved = player.getPersistentDataContainer().get(key, PersistentDataType.STRING);
        if (saved == null) return false;
        try {
            restore(player, deserialize(plugin, player, saved), plugin, Key.key(POST_EFFECT));
            plugin.getLogger().info("Restored fullscreen camera state for " + player.getName());
            return true;
        } catch (RuntimeException failure) {
            plugin.getLogger().warning("Could not restore fullscreen camera for " + player.getName()
                + "; return marker retained: " + failure.getMessage());
            return false;
        }
    }

    private static void restore(Player player, PreviousView old, MCCinema plugin, Key effect) {
        if (player.getGameMode() == GameMode.SPECTATOR) player.setSpectatorTarget(null);
        if (!player.teleport(old.location())) throw new IllegalStateException("Return teleport was cancelled");
        player.setGameMode(old.gameMode());
        if (old.gameMode() == GameMode.SPECTATOR && old.spectatorTarget() != null) {
            Entity target = plugin.getServer().getEntity(old.spectatorTarget());
            if (target != null && target.isValid()) player.setSpectatorTarget(target);
        }
        player.postEffects().remove(effect);
        NamespacedKey key = returnKey(plugin);
        String marker = player.getPersistentDataContainer().get(key, PersistentDataType.STRING);
        player.getPersistentDataContainer().remove(key);
        try {
            player.saveData();
        } catch (RuntimeException failure) {
            if (marker != null) player.getPersistentDataContainer().set(key, PersistentDataType.STRING, marker);
            throw failure;
        }
    }

    private static NamespacedKey returnKey(MCCinema plugin) {
        return new NamespacedKey(plugin, "fullscreen_camera_return");
    }

    private static String serialize(PreviousView view) {
        Location location = view.location();
        return "1|" + location.getWorld().getUID() + "|" + location.getX() + "|"
            + location.getY() + "|" + location.getZ() + "|" + location.getYaw() + "|"
            + location.getPitch() + "|" + view.gameMode().name() + "|"
            + (view.spectatorTarget() == null ? "" : view.spectatorTarget());
    }

    private static PreviousView deserialize(MCCinema plugin, Player player, String saved) {
        String[] parts = saved.split("\\|", -1);
        if (parts.length != 9 || !parts[0].equals("1")) {
            throw new IllegalArgumentException("Invalid fullscreen camera return marker");
        }
        World world = plugin.getServer().getWorld(UUID.fromString(parts[1]));
        Location location = world == null ? player.getWorld().getSpawnLocation()
            : new Location(world, Double.parseDouble(parts[2]), Double.parseDouble(parts[3]),
                Double.parseDouble(parts[4]), Float.parseFloat(parts[5]), Float.parseFloat(parts[6]));
        if (world == null) {
            plugin.getLogger().warning("Original fullscreen camera world is unavailable for "
                + player.getName() + "; returning to the current world spawn");
        }
        UUID target = parts[8].isEmpty() ? null : UUID.fromString(parts[8]);
        return new PreviousView(location, GameMode.valueOf(parts[7]), target);
    }

    public void close() {
        if (closed) return;
        closed = true;
        HandlerList.unregisterAll(this);
        for (UUID id : java.util.List.copyOf(viewers.keySet())) {
            Player player = plugin.getServer().getPlayer(id);
            if (player == null || !player.isOnline()) continue;
            try {
                remove(player);
            } catch (RuntimeException failure) {
                plugin.getLogger().warning("Fullscreen camera return failed for " + player.getName()
                    + "; the saved marker will retry on login: " + failure.getMessage());
            }
        }
        viewers.clear();
        anchor.remove();
    }

    @EventHandler
    public void onStopSpectating(PlayerStopSpectatingEntityEvent event) {
        if (!closed && viewers.containsKey(event.getPlayer().getUniqueId())
            && event.getSpectatorTarget().getUniqueId().equals(anchor.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        try {
            remove(event.getPlayer());
        } catch (RuntimeException failure) {
            plugin.getLogger().warning("Fullscreen camera return failed for " + event.getPlayer().getName()
                + "; the saved marker will retry on login: " + failure.getMessage());
        }
    }
}
