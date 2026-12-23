package net.nex.discordlink;

import net.nex.discordlink.config.ConfigManager;
import net.nex.discordlink.config.LanguageManager;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

public class NexDiscordLink extends JavaPlugin {

    private static NexDiscordLink instance;
    private ConfigManager configManager;
    private LanguageManager languageManager;
    private net.nex.discordlink.database.DatabaseManager databaseManager;
    private net.nex.discordlink.bot.DiscordBot discordBot;
    private net.nex.discordlink.utils.SecurityManager securityManager;
    private net.nex.discordlink.utils.SyncManager syncManager;
    private net.nex.discordlink.utils.LinkManager linkManager;
    private net.nex.discordlink.utils.RoleManager roleManager;
    private net.nex.discordlink.utils.TwoFactorManager twoFactorManager;
    private net.nex.discordlink.utils.SensitiveDataProtector sensitiveDataProtector;
    private net.nex.discordlink.utils.ConsoleAppender consoleAppender;
    private net.nex.discordlink.utils.AuditLogger auditLogger;
    private net.nex.discordlink.utils.DiscordMessageManager discordMessageManager;
    private net.nex.discordlink.integrations.NexDiscordPlaceholderExpansion placeholderExpansion;
    private net.nex.discordlink.utils.UnlinkManager unlinkManager;
    private volatile net.nex.discordlink.mcapi.McapiBridge mcapiBridge;
    private BukkitTask rewardTask;
    private BukkitTask roleSyncTask;
    private BukkitTask proxyLinkTask;
    private int botGeneration;

    @Override
    public void onEnable() {
        instance = this;

        // Load Config
        this.configManager = new ConfigManager(this);

        // Load Language
        this.languageManager = new LanguageManager(this);

        languageManager.sendConsoleMessage("console.loading_config");
        languageManager.sendConsoleMessage("console.loading_lang");
        runDoctors();

        // Connect to Database
        if (!setupDatabase()) {
            languageManager.sendConsoleMessage("console.database_fatal");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        // Initialize Managers
        try {
            this.sensitiveDataProtector = new net.nex.discordlink.utils.SensitiveDataProtector(this);
        } catch (IllegalStateException exception) {
            getLogger().severe(exception.getMessage());
            languageManager.sendConsoleMessage("console.security_storage_fatal");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        this.securityManager = new net.nex.discordlink.utils.SecurityManager(this, sensitiveDataProtector);
        this.syncManager = new net.nex.discordlink.utils.SyncManager(this);
        this.linkManager = new net.nex.discordlink.utils.LinkManager(this);
        this.roleManager = new net.nex.discordlink.utils.RoleManager(this);
        this.twoFactorManager = new net.nex.discordlink.utils.TwoFactorManager(this, sensitiveDataProtector);
        this.discordMessageManager = new net.nex.discordlink.utils.DiscordMessageManager(this);
        this.auditLogger = new net.nex.discordlink.utils.AuditLogger(this);
        this.unlinkManager = new net.nex.discordlink.utils.UnlinkManager(this);

        // Initialize Console Appender
        this.consoleAppender = new net.nex.discordlink.utils.ConsoleAppender(this);
        this.consoleAppender.register();

        // Register Listeners
        getServer().getPluginManager().registerEvents(new net.nex.discordlink.listeners.SecurityListener(this, securityManager), this);
        getServer().getPluginManager().registerEvents(new net.nex.discordlink.listeners.SyncListener(this, syncManager), this);
        getServer().getPluginManager().registerEvents(new net.nex.discordlink.listeners.GameEventsListener(this), this);
        getServer().getPluginManager().registerEvents(new net.nex.discordlink.listeners.ChatListener(this), this);
        getServer().getPluginManager().registerEvents(new net.nex.discordlink.mcapi.McapiListener(this), this);
        getServer().getPluginManager().registerEvents(new net.nex.discordlink.listeners.UpdateListener(this, 130935), this);

        // Register Commands
        getCommand("nexdiscord").setExecutor(new net.nex.discordlink.commands.MainCommand(this));
        getCommand("link").setExecutor(new net.nex.discordlink.commands.LinkCommand(this));
        getCommand("unlink").setExecutor(new net.nex.discordlink.commands.UnlinkCommand(this));
        getCommand("2fa").setExecutor(new net.nex.discordlink.commands.TwoFactorCommand(this));
        getCommand("linkstatus").setExecutor(new net.nex.discordlink.commands.AccountStatusCommand(this));
        getCommand("linkreward").setExecutor(new net.nex.discordlink.commands.LinkRewardCommand(this));

        if (getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            placeholderExpansion = new net.nex.discordlink.integrations.NexDiscordPlaceholderExpansion(this);
            placeholderExpansion.register();
            getServer().getPluginManager().registerEvents(placeholderExpansion, this);
        }

        scheduleRewards();
        scheduleRoleSync();
        scheduleProxyLinkChecks();

        // Initialize bStats
        int pluginId = 28456; // Replace with your own plugin ID
        new org.bstats.bukkit.Metrics(this, pluginId);

        startDiscordBot(null, false);
    }

    private void printStartupMessage(String startupState) {
        org.bukkit.command.ConsoleCommandSender sender = org.bukkit.Bukkit.getConsoleSender();
        sender.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', "&b"));
        sender.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', "&b  _   _           _____  _                       _ _     _       _    "));
        sender.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', "&b | \\ | |         |  __ \\(_)                     | | |   (_)     | |   "));
        sender.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', "&b |  \\| | _____  _| |  | |_ ___  ___ ___  _ __ __| | |    _ _ __ | | __"));
        sender.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', "&b | . ` |/ _ \\ \\/ / |  | | / __|/ __/ _ \\| '__/ _` | |   | | '_ \\| |/ /"));
        sender.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', "&b | |\\  |  __/>  <| |__| | \\__ \\ (_| (_) | | | (_| | |___| | | | |   < "));
        sender.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', "&b |_| \\_|\\___/_/\\_\\_____/|_|___/\\___\\___/|_|  \\__,_|______|_|_| |_|_|\\_\\"));
        sender.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', "&b                                                                       "));
        sender.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', "&f NexDiscordLink &7v" + getDescription().getVersion() + " &fby &bNexuby"));
        sender.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', "&f"));
        sender.sendMessage(languageManager.getMessage("console.startup_config_loaded"));
        sender.sendMessage(languageManager.getMessage("console.startup_lang_loaded"));
        sender.sendMessage(languageManager.getMessage("console.startup_database_connected"));
        sender.sendMessage(languageManager.getMessage(startupState));
        sender.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', "&f"));
        sender.sendMessage(languageManager.getMessage("console.startup_ready"));
        sender.sendMessage(org.bukkit.ChatColor.translateAlternateColorCodes('&', "&f"));
    }

    private boolean setupDatabase() {
        String type = getConfig().getString("database-settings.type", "sqlite");
        if (getConfig().getBoolean("proxy.enabled", false) && !type.equalsIgnoreCase("mysql")) {
            getLogger().severe("Proxy mode requires the shared MySQL database type.");
            return false;
        }
        if (type.equalsIgnoreCase("mysql")) {
            this.databaseManager = new net.nex.discordlink.database.MySQLDatabase(this);
        } else {
            this.databaseManager = new net.nex.discordlink.database.SQLiteDatabase(this);
        }
        return this.databaseManager.init();
    }

    public void reloadPlugin(CommandSender sender) {
        languageManager.sendMessage(sender, "commands.reload_started");

        botGeneration++;
        if (mcapiBridge != null) {
            mcapiBridge.stop();
            mcapiBridge = null;
        }
        if (discordBot != null) {
            discordBot.stop();
            discordBot = null;
        }

        configManager.loadConfig();
        languageManager.loadLanguages();
        runDoctors();

        if (databaseManager != null) {
            databaseManager.close();
        }
        if (!setupDatabase()) {
            languageManager.sendMessage(sender, "commands.reload_failed");
            languageManager.sendConsoleMessage("console.database_fatal");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        scheduleRewards();
        scheduleRoleSync();
        scheduleProxyLinkChecks();
        startDiscordBot(sender, true);
    }

    private void scheduleRewards() {
        if (rewardTask != null) {
            rewardTask.cancel();
        }

        long minutes = Math.max(1L, getConfig().getLong("rewards.salary-interval", 60));
        long interval = minutes * 20L * 60L;
        rewardTask = new net.nex.discordlink.utils.RewardScheduler(this)
                .runTaskTimer(this, interval, interval);
    }

    private void runDoctors() {
        try {
            new net.nex.discordlink.utils.DoctorService(this).runAutomaticChecks();
        } catch (RuntimeException exception) {
            getLogger().warning("Automatic configuration doctor could not complete: " + exception.getClass().getSimpleName());
        }
    }

    private void scheduleRoleSync() {
        if (roleSyncTask != null) {
            roleSyncTask.cancel();
        }
        // With the MCAPI.TR bot the roles are set up in Discord, so ranks are always worth telling.
        boolean mcapi = mcapiBridge != null || net.nex.discordlink.mcapi.McapiBridge.readKey(this) != null;
        if (!mcapi && !getConfig().getBoolean("sync.role-sync.enabled", false)) {
            roleSyncTask = null;
            return;
        }

        long minutes = Math.max(1L, getConfig().getLong("sync.role-sync.interval-minutes", 5L));
        long interval = minutes * 20L * 60L;
        roleSyncTask = getServer().getScheduler().runTaskTimer(this, () -> {
            for (org.bukkit.entity.Player player : getServer().getOnlinePlayers()) {
                if (mcapiBridge != null) mcapiBridge.sendRank(player, false);
                else roleManager.syncPlayerRole(player);
            }
        }, interval, interval);
    }

    private void scheduleProxyLinkChecks() {
        if (proxyLinkTask != null) proxyLinkTask.cancel();
        if (!getConfig().getBoolean("proxy.enabled", false)) {
            proxyLinkTask = null;
            return;
        }
        long ticks = Math.max(20L, getConfig().getLong("proxy.link-check-interval-ticks", 40L));
        proxyLinkTask = getServer().getScheduler().runTaskTimer(
                this,
                () -> linkManager.checkProxyCompletions(),
                ticks,
                ticks
        );
    }

    /** Uses the MCAPI.TR bot from now on, in place of a bot of this server's own. */
    public void startMcapi(String key) {
        if (mcapiBridge != null) mcapiBridge.stop();
        botGeneration++;
        if (discordBot != null) {
            discordBot.stop();
            discordBot = null;
        }
        mcapiBridge = new net.nex.discordlink.mcapi.McapiBridge(this, key);
        mcapiBridge.start();
        scheduleRoleSync();
    }

    /** Forgets the connection and goes back to this server's own bot, if it has one. */
    public void stopMcapi() {
        if (mcapiBridge != null) mcapiBridge.stop();
        mcapiBridge = null;
        net.nex.discordlink.mcapi.McapiBridge.deleteKey(this);
        scheduleRoleSync();
        if (configManager.hasBotToken()) startDiscordBot(null, true);
    }

    /** The server was removed in Discord, so the key is worthless. */
    public void mcapiRemoved(net.nex.discordlink.mcapi.McapiBridge bridge) {
        if (bridge != mcapiBridge) return;
        languageManager.sendConsoleMessage("console.mcapi_removed");
        stopMcapi();
    }

    private void ready(CommandSender reloadSender, boolean reload, String startupState) {
        if (!reload) printStartupMessage(startupState);
        else if (reloadSender != null) languageManager.sendMessage(reloadSender, "commands.reload_success");
    }

    private void startDiscordBot(CommandSender reloadSender, boolean reload) {
        String mcapiKey = net.nex.discordlink.mcapi.McapiBridge.readKey(this);
        if (mcapiKey != null) {
            try {
                startMcapi(mcapiKey);
                ready(reloadSender, reload, "console.startup_mcapi");
                return;
            } catch (IllegalArgumentException exception) {
                getLogger().severe(exception.getMessage());
            }
        }
        if (getConfig().getBoolean("proxy.enabled", false)
                && !getConfig().getBoolean("proxy.bot-enabled", true)) {
            this.discordBot = null;
            languageManager.sendConsoleMessage("console.bot_skipped_proxy");
            ready(reloadSender, reload, "console.startup_proxy_worker");
            return;
        }
        if (!configManager.hasBotToken()) {
            // A fresh install: stay enabled, so that /nexdiscord connect works.
            this.discordBot = null;
            ready(reloadSender, reload, "console.startup_no_bot");
            languageManager.sendConsoleMessage("console.bot_not_configured");
            return;
        }

        int generation = ++botGeneration;
        this.discordBot = new net.nex.discordlink.bot.DiscordBot(this);
        this.discordBot.start(success -> {
            if (generation != botGeneration || !isEnabled()) return;

            if (success) {
                ready(reloadSender, reload, "console.startup_bot_started");
                return;
            }

            if (reload && reloadSender != null) {
                languageManager.sendMessage(reloadSender, "commands.reload_failed");
            }
            getServer().getPluginManager().disablePlugin(this);
        });
    }

    @Override
    public void onDisable() {
        // Shutdown logic
        botGeneration++;
        if (rewardTask != null) {
            rewardTask.cancel();
            rewardTask = null;
        }
        if (roleSyncTask != null) {
            roleSyncTask.cancel();
            roleSyncTask = null;
        }
        if (proxyLinkTask != null) {
            proxyLinkTask.cancel();
            proxyLinkTask = null;
        }
        if (consoleAppender != null) {
            consoleAppender.unregister();
        }
        if (mcapiBridge != null) {
            mcapiBridge.stop();
        }
        if (discordBot != null) {
            discordBot.stop();
        }
        if (databaseManager != null) {
            databaseManager.close();
        }
        if (languageManager != null) {
            languageManager.sendConsoleMessage("console.disabled");
        }
    }

    public static NexDiscordLink getInstance() {
        return instance;
    }

    public ConfigManager getConfigManager() {
        return configManager;
    }

    public LanguageManager getLanguageManager() {
        return languageManager;
    }

    public net.nex.discordlink.database.DatabaseManager getDatabaseManager() {
        return databaseManager;
    }

    public net.nex.discordlink.utils.RoleManager getRoleManager() {
        return roleManager;
    }

    public net.nex.discordlink.utils.LinkManager getLinkManager() {
        return linkManager;
    }

    public net.nex.discordlink.bot.DiscordBot getDiscordBot() {
        return discordBot;
    }

    /** The connection to the MCAPI.TR bot, or null when this server uses a bot of its own. */
    public net.nex.discordlink.mcapi.McapiBridge getMcapiBridge() {
        return mcapiBridge;
    }

    public net.nex.discordlink.utils.SecurityManager getSecurityManager() {
        return securityManager;
    }

    public net.nex.discordlink.utils.TwoFactorManager getTwoFactorManager() {
        return twoFactorManager;
    }

    public net.nex.discordlink.utils.AuditLogger getAuditLogger() {
        return auditLogger;
    }

    public net.nex.discordlink.utils.DiscordMessageManager getDiscordMessageManager() {
        return discordMessageManager;
    }

    public void refreshPlaceholders(java.util.UUID uuid) {
        if (placeholderExpansion != null) placeholderExpansion.refresh(uuid);
    }

    public net.nex.discordlink.utils.UnlinkManager getUnlinkManager() {
        return unlinkManager;
    }
}
