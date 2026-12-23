package net.nex.discordlink.commands;

import net.nex.discordlink.NexDiscordLink;
import net.nex.discordlink.mcapi.McapiBridge;
import net.nex.discordlink.mcapi.McapiClient;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;

import java.io.IOException;
import java.util.Arrays;

import static net.nex.discordlink.utils.AuditLogger.AuditEvent.ADMIN_ACTION;

/** /nexdiscord connect CODE [name] and /nexdiscord disconnect: the MCAPI.TR Discord bot. */
public final class ConnectCommand {

    private final NexDiscordLink plugin;

    public ConnectCommand(NexDiscordLink plugin) {
        this.plugin = plugin;
    }

    public boolean connect(CommandSender sender, String[] args) {
        if (refused(sender)) return true;
        if (args.length == 0) {
            say(sender, "commands.connect_usage");
            return true;
        }
        String name = args.length > 1
                ? String.join(" ", Arrays.copyOfRange(args, 1, args.length))
                : plugin.getConfig().getBoolean("proxy.enabled", false) ? plugin.getConfig().getString("proxy.server-id") : null;
        say(sender, "commands.connect_started");
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                McapiClient.Connection connection = McapiClient.connect(
                        McapiBridge.url(plugin), plugin.getDescription().getVersion(), args[0], name);
                McapiBridge.saveKey(plugin, connection.key());
                later(() -> {
                    plugin.getAuditLogger().log(ADMIN_ACTION, sender.getName(), "Connected to the MCAPI.TR bot");
                    plugin.startMcapi(connection.key());
                    say(sender, "commands.connect_success", "guild", connection.guild(), "name", connection.name());
                });
            } catch (McapiClient.RefusedException exception) {
                later(() -> say(sender, switch (exception.code()) {
                    case "CODE_UNKNOWN", "INVALID_INPUT" -> "commands.connect_code_invalid";
                    case "TOO_MANY" -> "commands.connect_too_many";
                    default -> "commands.connect_failed";
                }));
            } catch (IOException | IllegalArgumentException exception) {
                plugin.getLogger().warning("MCAPI.TR could not be reached: " + exception);
                later(() -> say(sender, "commands.connect_failed"));
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        });
        return true;
    }

    public boolean disconnect(CommandSender sender) {
        if (refused(sender)) return true;
        McapiBridge bridge = plugin.getMcapiBridge();
        if (bridge == null) {
            say(sender, "commands.connect_not_connected");
            return true;
        }
        plugin.stopMcapi();
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                bridge.disconnect();
            } catch (IOException exception) {
                // The bot shows the server as offline then; it can be removed there.
                plugin.getLogger().info("The MCAPI.TR bot could not be told about the disconnect: " + exception.getMessage());
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        });
        plugin.getAuditLogger().log(ADMIN_ACTION, sender.getName(), "Disconnected from the MCAPI.TR bot");
        say(sender, "commands.disconnect_success");
        return true;
    }

    private boolean refused(CommandSender sender) {
        if (sender.hasPermission("nexdiscord.admin")) return false;
        say(sender, "commands.no_permission");
        return true;
    }

    private void say(CommandSender sender, String key, String... placeholders) {
        plugin.getLanguageManager().sendMessage(sender, key, placeholders);
    }

    private void later(Runnable task) {
        if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, task);
    }
}
