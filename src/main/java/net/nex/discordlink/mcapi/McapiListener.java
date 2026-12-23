package net.nex.discordlink.mcapi;

import net.nex.discordlink.NexDiscordLink;
import net.nex.discordlink.utils.GameText;
import org.bukkit.ChatColor;
import org.bukkit.advancement.Advancement;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.metadata.MetadataValue;

import java.lang.reflect.Method;

/** Game events for the MCAPI.TR bot. Last in line, so what another plugin cancelled is not shown. */
public final class McapiListener implements Listener {

    private final NexDiscordLink plugin;

    public McapiListener(NexDiscordLink plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent event) {
        send("chat", event.getPlayer(), ChatColor.stripColor(event.getMessage()));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        send("join", event.getPlayer(), null);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        send("quit", event.getPlayer(), null);
        McapiBridge bridge = plugin.getMcapiBridge();
        if (bridge != null) bridge.forget(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        // No message: another plugin or a game rule hides deaths.
        String message = event.getDeathMessage();
        if (message != null && !message.isBlank()) send("death", event.getEntity(), ChatColor.stripColor(message));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onAdvancement(PlayerAdvancementDoneEvent event) {
        String key = event.getAdvancement().getKey().getKey();
        // Recipes are advancements too, and "root" only opens a tab.
        if (key.startsWith("recipes/") || key.endsWith("root")) return;
        String title = title(event.getAdvancement());
        if (title != null) send("advancement", event.getPlayer(), title);
    }

    private void send(String type, Player player, String text) {
        McapiBridge bridge = plugin.getMcapiBridge();
        if (bridge == null || isVanished(player)) return;
        bridge.gameEvent(type, player.getName(), text);
    }

    /** The mark vanish plugins agree on. */
    private static boolean isVanished(Player player) {
        for (MetadataValue value : player.getMetadata("vanished")) {
            if (value.asBoolean()) return true;
        }
        return false;
    }

    /** The title players see; null for technical advancements. Older servers only know the key. */
    private static String title(Advancement advancement) {
        String fallback = GameText.advancementName(advancement.getKey().getKey());
        try {
            Method getDisplay = Advancement.class.getMethod("getDisplay");
            Object display = getDisplay.invoke(advancement);
            if (display == null) return null;
            Class<?> type = getDisplay.getReturnType();
            String title = type.getName().startsWith("io.papermc.")
                    ? plainText(type.getMethod("title").invoke(display))
                    : (String) type.getMethod("getTitle").invoke(display);
            return title == null || title.isBlank() ? fallback : ChatColor.stripColor(title);
        } catch (ReflectiveOperationException | RuntimeException exception) {
            return fallback;
        }
    }

    /** Paper gives titles as components. */
    private static String plainText(Object component) throws ReflectiveOperationException {
        Class<?> serializer = Class.forName("net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer");
        Object plain = serializer.getMethod("plainText").invoke(null);
        return (String) serializer.getMethod("serialize", Class.forName("net.kyori.adventure.text.Component")).invoke(plain, component);
    }
}
