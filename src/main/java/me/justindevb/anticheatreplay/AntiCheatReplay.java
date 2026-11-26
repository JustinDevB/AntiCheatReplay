package me.justindevb.anticheatreplay;

import com.tcoded.folialib.FoliaLib;
import dev.brighten.api.KauriAPI;
import me.justindevb.anticheatreplay.api.AntiCheatReplayAPI;
import me.justindevb.anticheatreplay.commands.ReloadCommand;
import me.justindevb.anticheatreplay.commands.ReportCommand;
import me.justindevb.anticheatreplay.listeners.PlayerListener;
import me.justindevb.anticheatreplay.utils.Messages;
import me.justindevb.anticheatreplay.utils.UpdateChecker;
import org.bstats.bukkit.Metrics;
import org.bstats.charts.SimplePie;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.logging.Level;

public class AntiCheatReplay extends JavaPlugin {

    private static AntiCheatReplay instance = null;
    private final Map<AntiCheat, ListenerBase> activeListeners = new EnumMap<>(AntiCheat.class);
    private final HashMap<UUID, PlayerCache> playerCache = new HashMap<>();
    private final Map<UUID, String> activeRecordings = new ConcurrentHashMap<>();
    private final ConcurrentLinkedDeque<UUID> alertList = new ConcurrentLinkedDeque<>();
    private final ConcurrentLinkedDeque<UUID> punishList = new ConcurrentLinkedDeque<>();
    private final Map<UUID, RecordingSource> activeRecordingSources = new ConcurrentHashMap<>();
    private AntiCheat anticheat = null;
    private FoliaLib foliaLib;

    public static AntiCheatReplay getInstance() {
        return instance;
    }

    @Override
    public void onEnable() {
        instance = this;
        foliaLib = new FoliaLib(this);
        initialInit();

    }

    private void initialInit() {
        foliaLib.getScheduler().runNextTick(task -> {
            checkRequiredPlugins();
            if (!isEnabled()) {
                return;
            }
            registerListener();
            initConfig();
            checkForUpdate();
            handleReload();
            registerCommands();
            initBstats();
            new AntiCheatReplayAPI(this);
        });
    }

    @Override
    public void onDisable() {
        this.playerCache.clear();
        this.activeRecordings.clear();
        this.alertList.clear();
        this.punishList.clear();
        this.activeRecordingSources.clear();

        // Properly disinitialize listeners
        for (ListenerBase value : this.activeListeners.values()) {
            value.disinit();
        }

        this.activeListeners.clear();
    }

    private void checkRequiredPlugins() {
        checkReplayAPI();
        findCompatAntiCheat();
    }

    private void registerListener() {
        Bukkit.getPluginManager().registerEvents(new PlayerListener(this), this);
    }

    /**
     * Find a compatible AntiCheat and register support for it
     */
    private void findCompatAntiCheat() {
        this.activeListeners.clear();
        this.anticheat = null;

        for (AntiCheat value : AntiCheat.values()) {
            if (value.getChecker().apply(this)) {
                final ListenerBase base = value.getInstantiator().apply(this);

                if (base == null) {
                    continue;
                }

                activeListeners.put(value, base);
                this.anticheat = value;
                break;
            }
        }

        if (activeListeners.isEmpty()) {
            disablePlugin();
        }
    }

    /**
     * Check if ReplayAPI is running on the server. If not disable AntiCheatReplay
     */
    private void checkReplayAPI() {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("BetterReplay");
        if (plugin == null || !plugin.isEnabled()) {
            log("BetterReplay is required to run this plugin. Shutting down...", true);
            Bukkit.getPluginManager().disablePlugin(this);
        }
    }

    /**
     * Initialize the Config
     */
    private void initConfig() {

        initGeneralConfigSettings();

        initDiscordConfigSettings();

        initGladiatorConfigSettings();

        initVulcanConfigSettings();

        // initSpartanConfigSettings();

        initThemisConfigSettings();

        initIntaveConfigSettings();

        initGrimConfigSettings();

        getConfig().options().copyDefaults(true);
        saveConfig();

        new Messages();
    }

    public void reloadReplayConfig() {
        KauriAPI.INSTANCE.unregisterEvents(this);

        for (ListenerBase value : activeListeners.values()) {
            try {
                if (value instanceof Listener listener) {
                    HandlerList.unregisterAll(listener);
                }

                value.disinit();
            } catch (Exception e) {
                log("Failed to properly unregister listener: " + e.getMessage(), true);
                e.printStackTrace();
            }
        }

        activeListeners.clear();

        activeRecordings.clear();
        alertList.clear();
        punishList.clear();
        activeRecordingSources.clear();

        reloadConfig();
        findCompatAntiCheat();

        new Messages();

        log("Reloaded Messages.yml", false);
        log("Reloaded config.yml", false);
    }

    public boolean tryStartRecording(UUID uuid, String replayName) {
        return tryStartRecording(uuid, replayName, RecordingSource.ANTICHEAT);
    }

    public boolean tryStartRecording(UUID uuid, String replayName, RecordingSource source) {
        if (this.activeRecordings.putIfAbsent(uuid, replayName) != null)
            return false;

        this.activeRecordingSources.put(uuid, source);
        return true;
    }

    public String getActiveRecordingName(UUID uuid) {
        return this.activeRecordings.get(uuid);
    }

    public void setRecordingSource(UUID uuid, RecordingSource source) {
        if (this.activeRecordings.containsKey(uuid)) {
            this.activeRecordingSources.put(uuid, source);
        }
    }

    public RecordingSource getRecordingSource(UUID uuid) {
        return this.activeRecordingSources.getOrDefault(uuid, RecordingSource.ANTICHEAT);
    }

    public void finishRecording(UUID uuid) {
        this.activeRecordings.remove(uuid);
        this.activeRecordingSources.remove(uuid);
    }

    public ConcurrentLinkedDeque<UUID> getAlertList() {
        return this.alertList;
    }

    public ConcurrentLinkedDeque<UUID> getPunishList() {
        return this.punishList;
    }

    private void initBstats() {
        final int pluginId = 13402;
        Metrics metrics = new Metrics(this, pluginId);
        metrics.addCustomChart(new SimplePie("anticheat", () -> {
            return this.anticheat != null ? this.anticheat.getName() : "none";
        }));

        metrics.addCustomChart(new SimplePie("discord-hook", () -> {
            return String.valueOf(getConfig().getBoolean("Discord.Enabled"));
        }));

    }

    /**
     * Return a player in the Player cache if they exist. If not, add them to the
     * cache
     *
     * @param uuid of Player to fetch
     * @return PlayerCache representing the Player
     */
    public PlayerCache getCachedPlayer(UUID uuid) {
        if (this.playerCache.containsKey(uuid))
            return this.playerCache.get(uuid);

        final PlayerCache cachedPlayer = new PlayerCache(Bukkit.getPlayer(uuid), this);
        this.playerCache.put(uuid, cachedPlayer);
        return cachedPlayer;

    }

    /**
     * Add a player to the PlayerCache
     *
     * @param uuid
     * @param player
     */
    public void putCachedPlayer(UUID uuid, PlayerCache player) {
        if (this.playerCache.containsKey(uuid))
            return;
        this.playerCache.put(uuid, player);
    }

    /**
     * Check if player is Cached
     *
     * @return
     */
    public boolean isPlayerCached(UUID uuid) {
        return this.playerCache.containsKey(uuid);
    }

    /**
     * Remove a player from the PlayerCache
     *
     * @param uuid
     */
    public void removeCachedPlayer(UUID uuid) {
        if (isPlayerCached(uuid))
            this.playerCache.remove(uuid);
    }

    /**
     * Log a message to the console
     *
     * @param msg    to log
     * @param severe Whether this is a severe message or not
     */
    public void log(String msg, boolean severe) {
        if (severe)
            getLogger().log(Level.SEVERE, msg);
        else
            getLogger().log(Level.INFO, msg);
    }

    private void checkForUpdate() {
        if (!getConfig().getBoolean("General.Check-Update"))
            return;
        new UpdateChecker(this, 97845).getVersion(version -> {
            if (this.getDescription().getVersion().equals(version))
                log("You are up to date!", false);
            else
                getLogger().log(Level.INFO, "There is an update available! Download at: https://www.spigotmc.org/resources/anticheat-replay.97845/");
        });
    }

    /**
     * Attempt to handle if the plugin was reloaded with /reload or PlugMan
     */
    private void handleReload() {
        //Bukkit.getScheduler().runTask(this, () -> {
        getFoliaLib().getScheduler().runNextTick(task -> {
            if (!Bukkit.getOnlinePlayers().isEmpty()) {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    PlayerCache cachedPlayer = new PlayerCache(p, this);
                    putCachedPlayer(p.getUniqueId(), cachedPlayer);
                }
            }
        });
    }

    /**
     * Disable plugin if no supported AntiCheat is found
     */
    private void disablePlugin() {
        log("No supported AntiCheat detected!", true);
        Bukkit.getPluginManager().disablePlugin(this);
    }

    private void initDiscordConfigSettings() {
        String path = "Discord.";
        FileConfiguration config = getConfig();
        config.addDefault(path + "Enabled", true);
        config.addDefault(path + "Webhook", "Enter webhook here");
        config.addDefault(path + "Avatar", "https://i.imgur.com/JPG1Kwk.png");
        config.addDefault(path + "Username", "AntiCheatReplay");
        config.addDefault(path + "Server-Name", "Server");
        config.addDefault(path + "Red", 0);
        config.addDefault(path + "Green", 255);
        config.addDefault(path + "Blue", 0);
    }

    private void initGladiatorConfigSettings() {
        List<String> list = new ArrayList<>();
        getConfig().addDefault("Gladiator.Disabled-Recordings", list);
        getConfig().addDefault("Gladiator.Record-Experimental-Checks", true);
    }

    private void initVulcanConfigSettings() {
        List<String> list = new ArrayList<>();
        list.add("timer");
        list.add("strafe");
        getConfig().addDefault("Vulcan.Disabled-Recordings", list);
    }

    private void initThemisConfigSettings() {
        List<String> list = new ArrayList<>();
        list.add("notify");
        getConfig().addDefault("Themis.Disabled-Actions", list);
    }

    @SuppressWarnings("unused")
    private void initSpartanConfigSettings() {
        List<String> list = new ArrayList<>();
        list.add("timer");
        list.add("strafe");
        getConfig().addDefault("Spartan.Disabled-Recordings", list);
    }

    private void initIntaveConfigSettings() {
        List<String> list = new ArrayList<>();
        list.add("intave");
        list.add("ban");
        list.add("kick");
        getConfig().addDefault("Intave.Punish-Commands", list);
    }

    private void initGrimConfigSettings() {
        List<String> list = new ArrayList<>();
        list.add("kick");
        list.add("ban");
        getConfig().addDefault("Grim.Punish-Commands", list);
    }

    private void initGeneralConfigSettings() {
        FileConfiguration config = getConfig();
        config.addDefault("General.Check-Update", true);
        config.addDefault("General.Nearby-Range", 30);

        config.addDefault("General.Recording-Length", 2);
        config.addDefault("General.Overwrite", false);
        config.addDefault("General.Notify-Staff", true);
        config.addDefault("General.Save-Recording-On-Disconnect", false);
        config.addDefault("General.Always-Save-Recording", false);
        config.addDefault("General.Report-Cooldown", 3);
        config.addDefault("General.Report-Enabled", true);
    }

    /**
     * Register Plugin Commands
     */
    private void registerCommands() {
        this.getCommand("replayreload").setExecutor(new ReloadCommand());
        if (getConfig().getBoolean("General.Report-Enabled"))
            this.getCommand("report").setExecutor(new ReportCommand(this));
    }

    public boolean isChecking(final AntiCheat antiCheat) {
        return activeListeners.containsKey(antiCheat);
    }

    public AntiCheat getAntiCheat() {
        return this.anticheat;
    }

    public FoliaLib getFoliaLib() {
        return foliaLib;
    }
}
