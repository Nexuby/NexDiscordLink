package net.nex.discordlink.mcapi;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.nex.discordlink.NexDiscordLink;
import net.nex.discordlink.utils.GameText;
import net.nex.discordlink.utils.LinkManager;
import net.nex.discordlink.utils.SecurityManager.VerificationResult;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static net.nex.discordlink.utils.AuditLogger.AuditEvent.IP_VERIFIED;
import static net.nex.discordlink.utils.AuditLogger.AuditEvent.VERIFICATION_FAILED;

/**
 * The plugin with the MCAPI.TR Discord bot in place of a bot of its own. Which channel shows the chat
 * and which role belongs to a rank is set up in Discord; accounts stay in this server's database.
 */
public final class McapiBridge implements McapiClient.Handler {

    private final NexDiscordLink plugin;
    private final McapiClient client;
    // Questions sent to a player's Discord account, and what the last known groups of a player were.
    private final Map<String, Question> questions = new ConcurrentHashMap<>();
    private final Map<UUID, String> sentRanks = new ConcurrentHashMap<>();
    private volatile boolean stopped;

    public McapiBridge(NexDiscordLink plugin, String key) {
        this.plugin = plugin;
        this.client = new McapiClient(url(plugin), plugin.getDescription().getVersion(), key, this);
    }

    public void start() {
        client.start();
    }

    public void stop() {
        stopped = true;
        client.stop();
    }

    public boolean isConnected() {
        return client.isConnected();
    }

    public String guild() {
        return client.guild();
    }

    public void disconnect() throws IOException, InterruptedException {
        client.disconnect();
    }

    // --- the key -------------------------------------------------------------------
    // In a file of its own: config.yml is what people paste when they ask for help.

    private static Path keyFile(NexDiscordLink plugin) {
        return new File(plugin.getDataFolder(), "mcapi.key").toPath();
    }

    public static String url(NexDiscordLink plugin) {
        return plugin.getConfig().getString("mcapi.url", McapiClient.DEFAULT_URL);
    }

    public static String readKey(NexDiscordLink plugin) {
        try {
            String key = Files.readString(keyFile(plugin), StandardCharsets.UTF_8).trim();
            return key.isEmpty() ? null : key;
        } catch (IOException exception) {
            return null;
        }
    }

    public static void saveKey(NexDiscordLink plugin, String key) throws IOException {
        Path file = keyFile(plugin);
        Files.createDirectories(file.getParent());
        Path next = file.resolveSibling("mcapi.key.tmp");
        Files.deleteIfExists(next);
        try {
            Files.createFile(next, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } catch (UnsupportedOperationException exception) {
            Files.createFile(next); // Windows
        }
        Files.writeString(next, key + "\n", StandardCharsets.UTF_8);
        Files.move(next, file, StandardCopyOption.REPLACE_EXISTING);
    }

    public static void deleteKey(NexDiscordLink plugin) {
        try {
            Files.deleteIfExists(keyFile(plugin));
        } catch (IOException exception) {
            plugin.getLogger().warning("mcapi.key could not be deleted: " + exception.getMessage());
        }
    }

    // --- to Discord ----------------------------------------------------------------

    /** A line for the chat channel; dropped at once when nobody wants to see it. */
    public void gameEvent(String type, String player, String text) {
        if (!client.wants(type)) return;
        JsonObject event = event(type);
        event.addProperty("player", player);
        if (text != null) event.addProperty("text", text.length() > 256 ? text.substring(0, 256) : text);
        client.send(event, false);
    }

    /** Sends the groups of a linked player when they changed since the last time, or always when forced. */
    public void sendRank(Player player, boolean force) {
        if (!client.isConnected()) return;
        List<String> groups = plugin.getRoleManager().groupsOf(player);
        UUID uuid = player.getUniqueId();
        String known = String.join("\n", groups);
        if (!force && known.equals(sentRanks.get(uuid))) return;
        async(() -> {
            String discordId = plugin.getDatabaseManager().getDiscordId(uuid);
            if (discordId == null) return;
            sentRanks.put(uuid, known);
            JsonObject event = event("rank");
            event.addProperty("discord_id", discordId);
            event.addProperty("player", player.getName());
            JsonArray list = new JsonArray();
            groups.forEach(list::add);
            event.add("groups", list);
            client.send(event, false);
        });
    }

    public void forget(UUID uuid) {
        sentRanks.remove(uuid);
    }

    public void sendUnlinked(String discordId) {
        JsonObject event = event("unlinked");
        event.addProperty("discord_id", discordId);
        client.send(event, true);
    }

    /** Asks the owner of the account whether the login from a new address was theirs. */
    public void askLogin(Player player, String discordId, String token, Runnable failed) {
        ask("login", player, discordId, token, failed);
    }

    public void askUnlink(Player player, String discordId, String token, Runnable failed) {
        ask("unlink", player, discordId, token, failed);
    }

    private void ask(String kind, Player player, String discordId, String token, Runnable failed) {
        if (!client.isConnected()) {
            failed.run();
            return;
        }
        long now = System.currentTimeMillis();
        questions.values().removeIf(question -> now - question.at() > 10 * 60_000L);
        String id = UUID.randomUUID().toString();
        questions.put(id, new Question(kind, player.getUniqueId(), token, now, failed));
        JsonObject event = event("confirm");
        event.addProperty("id", id);
        event.addProperty("kind", kind);
        event.addProperty("discord_id", discordId);
        event.addProperty("player", player.getName());
        client.send(event, true);
    }

    // --- from Discord --------------------------------------------------------------

    @Override
    public void onAction(JsonObject action) {
        if (stopped) return;
        switch (McapiClient.text(action, "type")) {
            case "link" -> async(() -> link(action));
            case "player" -> lookUp(action);
            case "say" -> say(action);
            case "resync" -> sync(this::sendAllRanks);
            case "confirmed" -> sync(() -> confirmed(action));
            case "confirm_failed" -> {
                Question question = questions.remove(McapiClient.text(action, "id"));
                if (question != null) sync(question.failed());
            }
            default -> {
                // Something a newer bot knows.
            }
        }
    }

    private void link(JsonObject action) {
        plugin.getLinkManager().link(
                McapiClient.text(action, "code"),
                McapiClient.text(action, "discord_id"),
                GameText.sanitize(McapiClient.text(action, "discord_name"), 40),
                (result, playerName) -> {
                    JsonObject answer = answer(action, result == LinkManager.LinkResult.SUCCESS);
                    if (playerName != null) answer.addProperty("player", playerName);
                    answer.addProperty("reason", result.name().toLowerCase(java.util.Locale.ROOT));
                    client.send(answer, true);
                }
        );
    }

    /** Who a member is in the game, for tickets. */
    private void lookUp(JsonObject action) {
        async(() -> {
            UUID uuid = plugin.getDatabaseManager().getPlayerUUID(McapiClient.text(action, "discord_id"));
            if (uuid == null) {
                client.send(answer(action, false), true);
                return;
            }
            sync(() -> {
                Player online = Bukkit.getPlayer(uuid);
                OfflinePlayer player = online == null ? Bukkit.getOfflinePlayer(uuid) : online;
                String name = player.getName() == null ? "?" : player.getName();
                long lastSeen = player.getLastPlayed();
                String rank = online == null ? null : plugin.getRoleManager().primaryGroupOf(online);
                async(() -> {
                    JsonObject answer = answer(action, true);
                    answer.addProperty("player", name);
                    answer.addProperty("online", online != null);
                    answer.addProperty("last_seen", lastSeen);
                    // Permission plugins look up offline players in their files, so not on the main thread.
                    String group = online == null ? plugin.getRoleManager().primaryGroupOf(player) : rank;
                    if (group != null) answer.addProperty("rank", group);
                    client.send(answer, true);
                });
            });
        });
    }

    private void say(JsonObject action) {
        String user = GameText.sanitize(McapiClient.text(action, "user"), 64);
        String text = GameText.sanitize(McapiClient.text(action, "text"), 256);
        if (text.isBlank()) return;
        String format = plugin.getConfig().getString("chat-bridge.discord-to-game-format", "&8[&bDiscord&8] &f{user}: &7{message}");
        String line = GameText.fill(ChatColor.translateAlternateColorCodes('&', format), "user", user, "message", text);
        sync(() -> Bukkit.broadcastMessage(line));
    }

    private void sendAllRanks() {
        for (Player player : Bukkit.getOnlinePlayers()) sendRank(player, true);
    }

    private void confirmed(JsonObject action) {
        Question question = questions.remove(McapiClient.text(action, "id"));
        if (question == null) return;
        String discordId = McapiClient.text(action, "discord_id");
        if (question.kind().equals("unlink")) {
            if (plugin.getUnlinkManager().consumeApproval(question.uuid(), discordId, question.token())) {
                plugin.getUnlinkManager().performUnlink(question.uuid(), "Discord DM confirmation", success -> { });
            }
            return;
        }
        Player player = Bukkit.getPlayer(question.uuid());
        if (player == null || player.getAddress() == null || player.getAddress().getAddress() == null) return;
        String address = player.getAddress().getAddress().getHostAddress();
        VerificationResult result = plugin.getSecurityManager().validateVerification(question.uuid(), discordId, question.token(), address);
        if (result != VerificationResult.VALID) {
            plugin.getAuditLogger().log(VERIFICATION_FAILED, player.getName(), "IP verification: " + result.name());
            return;
        }
        if (!plugin.getDatabaseManager().updateIpAddress(question.uuid(), plugin.getSecurityManager().protectIp(address))) {
            plugin.getLanguageManager().sendMessage(player, "security.verification_save_failed");
            return;
        }
        if (plugin.getSecurityManager().completeVerification(question.uuid(), question.token())) {
            plugin.getAuditLogger().log(IP_VERIFIED, player.getName(), "Network address verified");
        }
    }

    // --- state ---------------------------------------------------------------------

    @Override
    public void onState(boolean connected) {
        if (stopped) return;
        sync(() -> {
            if (connected) {
                plugin.getLanguageManager().sendConsoleMessage("console.mcapi_connected", "guild", client.guild());
                sendAllRanks();
            } else {
                plugin.getLanguageManager().sendConsoleMessage("console.mcapi_lost");
            }
        });
    }

    @Override
    public void onRemoved() {
        if (stopped) return;
        sync(() -> plugin.mcapiRemoved(this));
    }

    @Override
    public int players() {
        return Bukkit.getOnlinePlayers().size();
    }

    @Override
    public int maxPlayers() {
        return Bukkit.getMaxPlayers();
    }

    private void sync(Runnable task) {
        if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, task);
    }

    private void async(Runnable task) {
        if (plugin.isEnabled()) Bukkit.getScheduler().runTaskAsynchronously(plugin, task);
    }

    private static JsonObject event(String type) {
        JsonObject event = new JsonObject();
        event.addProperty("type", type);
        return event;
    }

    private static JsonObject answer(JsonObject action, boolean ok) {
        JsonObject answer = event("answer");
        answer.addProperty("id", McapiClient.text(action, "id"));
        answer.addProperty("ok", ok);
        return answer;
    }

    private record Question(String kind, UUID uuid, String token, long at, Runnable failed) {
    }
}
