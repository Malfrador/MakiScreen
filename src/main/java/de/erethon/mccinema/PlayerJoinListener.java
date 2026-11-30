package de.erethon.mccinema;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * Forwards player joins to {@link MCCinema#onPlayerJoin(PlayerJoinEvent)}.
 * <p>
 * This must not be the main class: Bukkit reflects over all public methods of a listener, including the ones
 * MCCinema inherits from EPlugin. Some of those reference optional classes (Vault, bStats Metrics) that may not
 * be present at runtime, which makes Bukkit skip the whole listener.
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
