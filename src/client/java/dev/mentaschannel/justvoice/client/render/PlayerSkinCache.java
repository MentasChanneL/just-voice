package dev.mentaschannel.justvoice.client.render;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.world.entity.player.PlayerSkin;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps player skins available for the lifetime of the current Minecraft server
 * connection. Some servers remove hidden players from the client player list;
 * their already-seen skins should still be used by the voice HUD.
 */
public final class PlayerSkinCache {
    private static final Map<String, PlayerSkin> SKINS_BY_NAME = new ConcurrentHashMap<>();

    private PlayerSkinCache() {
    }

    /**
     * Capture every profile currently known to the connection, not just players
     * currently speaking. This runs on the client tick so a profile is cached
     * before a server hides or removes it from the player list.
     */
    public static void capture(Minecraft client) {
        var connection = client.getConnection();
        if (connection == null) {
            return;
        }

        connection.getOnlinePlayers().forEach(PlayerSkinCache::cache);
        connection.getSeenPlayers().values().forEach(PlayerSkinCache::cache);
    }

    /**
     * Resolve the live profile first so skin changes during this connection
     * replace stale cache entries. If the profile disappeared, use the last
     * captured skin instead of Minecraft's default Steve/Alex fallback.
     */
    public static PlayerSkin resolve(Minecraft client, String playerName) {
        String key = normalize(playerName);
        if (key.isEmpty()) {
            return DefaultPlayerSkin.getDefaultSkin();
        }

        var connection = client.getConnection();
        if (connection != null) {
            PlayerInfo playerInfo = connection.getPlayerInfoIgnoreCase(playerName);
            if (playerInfo != null) {
                cache(playerInfo);
            }
        }

        return SKINS_BY_NAME.getOrDefault(key, DefaultPlayerSkin.getDefaultSkin());
    }

    /** Clears all server-specific skins when the Minecraft connection ends. */
    public static void clear() {
        SKINS_BY_NAME.clear();
    }

    private static void cache(PlayerInfo playerInfo) {
        if (playerInfo == null || playerInfo.getProfile() == null) {
            return;
        }

        String key = normalize(playerInfo.getProfile().name());
        if (key.isEmpty()) {
            return;
        }

        PlayerSkin skin = playerInfo.getSkin();
        if (skin != null) {
            SKINS_BY_NAME.put(key, skin);
        }
    }

    private static String normalize(String playerName) {
        return playerName == null ? "" : playerName.trim().toLowerCase(Locale.ROOT);
    }
}
