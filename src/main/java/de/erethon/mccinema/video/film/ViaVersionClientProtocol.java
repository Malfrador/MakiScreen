package de.erethon.mccinema.video.film;

import com.viaversion.viaversion.api.Via;
import org.bukkit.entity.Player;

final class ViaVersionClientProtocol {
    private ViaVersionClientProtocol() {}

    static int get(Player player) {
        return Via.getAPI().getPlayerVersion(player.getUniqueId());
    }
}
