package de.erethon.mccinema;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * Forwards player joins to {@link MCCinema#onPlayerJoin(PlayerJoinEvent)}.
 * <p>
 * Kept separate from the main class: Bukkit reflects over all public methods of a listener, and if any
 * signature references a class missing at runtime, the whole listener is silently skipped.
 */
public class PlayerJoinListener implements Listener {

    private final MCCinema plugin;

    public PlayerJoinListener(MCCinema plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        plugin.onPlayerJoin(event);
    }
}
