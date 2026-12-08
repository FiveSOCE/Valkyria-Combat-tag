package com.mira.combattag;

import com.mira.combattag.api.CombatTagApi;
import com.mira.combattag.api.event.CombatTagChangedEvent;
import com.mira.core.api.MiraCore;
import com.mira.core.api.MiraCoreProvider;
import com.mira.core.api.ModuleHealth;
import com.mira.factions.api.FactionFlightController;
import com.mira.factions.api.MiraFactionsApi;
import com.mira.fly.api.MiraFlyApi;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Tameable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.projectiles.ProjectileSource;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class MiraCombatTagPlugin extends JavaPlugin implements Listener {
    private MiraCore core;
    private MiraFactionsApi factions;
    private MiraFlyApi fly;
    private FactionFlightController factionFlight;
    private CombatTagService service;
    private BukkitTask maintenanceTask;
    private CombatLogout logout;
    private BukkitTask logoutTask;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        core = MiraCoreProvider.require();

        RegisteredServiceProvider<MiraFactionsApi> factionsRegistration =
                getServer().getServicesManager().getRegistration(MiraFactionsApi.class);
        if (factionsRegistration == null || factionsRegistration.getProvider() == null) {
            throw new IllegalStateException("MiraFactions API is required for MiraCombatTag.");
        }
        factions = factionsRegistration.getProvider();

        hookFly();

        service = new CombatTagService();
        getServer().getServicesManager().register(
                CombatTagApi.class, service, this, ServicePriority.Normal);
        core.services().register(CombatTagApi.class, service);

        core.modules().register(this, "MiraCombatTag");
        boolean flyInstalled = getServer().getPluginManager().isPluginEnabled("MiraFly");
        boolean flyReady = !flyInstalled || fly != null;
        core.modules().setHealth(
                this,
                flyReady ? ModuleHealth.HEALTHY : ModuleHealth.DEGRADED,
                flyReady
                        ? "Rolling PvP combat tags, command lockdown, SafeZone immunity and MiraFly shutdown ready"
                        : "Combat tagging ready, but MiraFly is installed without its service API"
        );

        getServer().getPluginManager().registerEvents(this, this);
        logout = new CombatLogout(this, service);
        Objects.requireNonNull(getCommand("combatlogout")).setExecutor((sender,command,label,args)->logout.recoveryCommand(sender,args));
        getServer().getPluginManager().registerEvents(logout, this);
        logoutTask = getServer().getScheduler().runTaskTimer(this, logout, 1L, 20L);

        maintenanceTask = getServer().getScheduler().runTaskTimer(
                this, service::maintenance, 1L, Math.max(1L, getConfig().getLong("actionbar.refresh-ticks", 20L)));

        getLogger().info("ValkyriaCombatTag v" + getPluginMeta().getVersion() + " enabled.");
    }

    @Override
    public void onDisable() {
        if (maintenanceTask != null) maintenanceTask.cancel();
        if (logoutTask != null) logoutTask.cancel();
        if (logout != null) logout.shutdown();
        getServer().getServicesManager().unregisterAll(this);

        if (core != null) {
            if (service != null) core.services().unregister(CombatTagApi.class, service);
            core.modules().unregister(this);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim)) return;
        if (event.getFinalDamage() <= 0D) return;

        Player attacker = resolvePlayerSource(event.getDamager());
        if (attacker == null || attacker.getUniqueId().equals(victim.getUniqueId())) return;

        if (safeZone(attacker) || safeZone(victim)) return;

        service.tagPair(attacker, victim);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        if (!service.inCombat(player.getUniqueId())) return;
        // Teleport requests must not be sent or resolved while tagged, even if
        // an administrator accidentally adds one to the normal command allowlist.
        if (!isTeleportRequestCommand(event.getMessage()) && !hardBlockedCommand(event.getMessage())) {
            if (player.hasPermission("miracombattag.bypass.commands")) return;
            if (isAllowedCommand(event.getMessage())) return;
        }

        event.setCancelled(true);

        long seconds = Math.max(1L, service.remaining(player.getUniqueId()).toSeconds());
        send(player, message("messages.command-blocked",
                "&cYou cannot use commands while in combat. &7%seconds%s remaining.")
                .replace("%seconds%", Long.toString(seconds)));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (!service.inCombat(event.getPlayer().getUniqueId())) return;
        disableFly(event.getPlayer(), false);
    }

    void restoreLogoutTag(Player player, UUID opponent) {
        long expires=System.currentTimeMillis()+Math.max(1L,getConfig().getLong("tag-duration-seconds",30L))*1000L;
        service.tagOne(player,opponent,Objects.toString(Bukkit.getOfflinePlayer(opponent).getName(),"Unknown"),expires);
    }
    private Object factionDeathProvider(){
        var provider=Bukkit.getServicesManager().getRegistration(MiraFactionsApi.class);
        return provider==null?null:provider.getPlugin();
    }
    boolean offlineDeathReady(){
        Object provider=factionDeathProvider();if(provider==null)return false;
        try{provider.getClass().getMethod("recordOfflineCombatDeath",UUID.class);return true;}catch(ReflectiveOperationException e){return false;}
    }
    void recordOfflineDeath(UUID victim,UUID killer){
        Object provider=factionDeathProvider();
        try{provider.getClass().getMethod("recordOfflineCombatDeath",UUID.class).invoke(provider,victim);}
        catch(ReflectiveOperationException e){throw new IllegalStateException("Offline faction death integration unavailable",e);}
        Bukkit.getOfflinePlayer(victim).incrementStatistic(org.bukkit.Statistic.DEATHS);
        if(killer!=null&&!killer.equals(victim)){
            Bukkit.getOfflinePlayer(killer).incrementStatistic(org.bukkit.Statistic.PLAYER_KILLS);
            Bukkit.getOfflinePlayer(killer).incrementStatistic(org.bukkit.Statistic.KILL_ENTITY,org.bukkit.entity.EntityType.PLAYER);
        }
        var scoreboard=Bukkit.getPluginManager().getPlugin("ValkyriaScoreboard");
        if(scoreboard!=null&&scoreboard.isEnabled()){
            try{scoreboard.getClass().getMethod("recordOfflineCombatDeath",UUID.class,UUID.class).invoke(scoreboard,victim,killer);}
            catch(ReflectiveOperationException e){getLogger().warning("Offline killstreak integration unavailable: "+e.getMessage());}
        }
    }
    boolean canAttackLogout(Player attacker,UUID owner,org.bukkit.Location at) {
        if(factions.isSafeZone(at)||safeZone(attacker))return false;
        var a=factions.factionId(attacker.getUniqueId());var b=factions.factionId(owner);
        if(a.isPresent()&&a.equals(b))return false;
        return !Set.of("ALLY","MEMBER","OWN","TRUCE").contains(String.valueOf(factions.relation(attacker.getUniqueId(),owner)));
    }
    private boolean hardBlockedCommand(String raw){
        if(raw==null||raw.isBlank())return false;
        String command=raw.startsWith("/")?raw.substring(1):raw;
        String[] parts=command.trim().toLowerCase(Locale.ROOT).split("\\s+");
        String root=parts[0].substring(parts[0].lastIndexOf(':')+1);
        if(Set.of("home","homes","sethome","back","spawn","warp","warps","rtp","randomtp","heal","feed","fix","repair","ec","enderchest","craft","workbench","anvil","fly","ah","auctionhouse","trade","shop","crate","crates","outpost","o","rv","roam").contains(root))return true;
        if(root.startsWith("e")&&Set.of("home","homes","sethome","back","spawn","warp","warps","heal","feed","fix","repair","ec","enderchest","craft","workbench","anvil","fly").contains(root.substring(1)))return true;
        if(Set.of("f","fac","faction","factions").contains(root)&&parts.length>1&&Set.of("home","warp","fly","sethome","setwarp").contains(parts[1]))return true;
        var registered=Bukkit.getPluginCommand(parts[0]);
        return registered!=null&&!registered.getName().equalsIgnoreCase(root)&&hardBlockedCanonical(registered.getName());
    }
    private boolean hardBlockedCanonical(String name){return Set.of("home","homes","back","spawn","warp","rtp","heal","feed","fix","repair","enderchest","craft","anvil","fly","auctionhouse","trade","shop","crates","outpost","resetvault","roam","tpa","tpahere","tpaccept","tpdeny","tpcancel").contains(name.toLowerCase(Locale.ROOT));}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void glide(org.bukkit.event.entity.EntityToggleGlideEvent e){
        if(e.isGliding()&&e.getEntity() instanceof Player p&&service.inCombat(p.getUniqueId())&&getConfig().getBoolean("restrictions.elytra",true))e.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void useItem(org.bukkit.event.player.PlayerInteractEvent e){
        if(!service.inCombat(e.getPlayer().getUniqueId())||e.getItem()==null)return;
        var material=e.getItem().getType();
        if((material==org.bukkit.Material.FIREWORK_ROCKET&&getConfig().getBoolean("restrictions.fireworks",true))||(material==org.bukkit.Material.CHORUS_FRUIT&&getConfig().getBoolean("restrictions.chorus-fruit",true)))e.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void consume(org.bukkit.event.player.PlayerItemConsumeEvent e){
        if(service.inCombat(e.getPlayer().getUniqueId())&&e.getItem().getType()==org.bukkit.Material.CHORUS_FRUIT&&getConfig().getBoolean("restrictions.chorus-fruit",true))e.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void teleport(org.bukkit.event.player.PlayerTeleportEvent e){
        if(service.inCombat(e.getPlayer().getUniqueId())&&e.getCause()==org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT&&getConfig().getBoolean("restrictions.chorus-fruit",true))e.setCancelled(true);
    }
    @EventHandler(priority=EventPriority.MONITOR)
    public void died(org.bukkit.event.entity.PlayerDeathEvent e){service.clear(e.getEntity().getUniqueId());}
    private Player resolvePlayerSource(Entity damager) {
        if (damager instanceof Player player) return player;

        if (damager instanceof Projectile projectile) {
            ProjectileSource shooter = projectile.getShooter();
            if (shooter instanceof Player player) return player;
        }

        if (damager instanceof TNTPrimed tnt && tnt.getSource() instanceof Player player) {
            return player;
        }

        if (damager instanceof AreaEffectCloud cloud) {
            ProjectileSource source = cloud.getSource();
            if (source instanceof Player player) return player;
        }

        if (damager instanceof Tameable tameable && tameable.getOwner() instanceof Player player) {
            return player;
        }

        return null;
    }

    private boolean safeZone(Player player) {
        return factions.isSafeZone(player.getLocation());
    }

    private static final Set<String> TELEPORT_REQUEST_COMMANDS = Set.of(
            "tpa", "tpahere", "tpaccept", "tpdeny", "tpcancel",
            "etpa", "etpahere", "etpaccept", "etpdeny", "etpcancel",
            "teleportrequest", "teleporthere", "tpask", "tpyes", "tpno",
            "teleportaccept", "teleportdeny", "tpacancel", "tpacceptall");

    private boolean isTeleportRequestCommand(String raw) {
        if (raw == null || raw.isBlank()) return false;
        String command = raw.startsWith("/") ? raw.substring(1) : raw;
        String root = command.trim().split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        int namespace = root.lastIndexOf(':');
        if (namespace >= 0) root = root.substring(namespace + 1);
        return TELEPORT_REQUEST_COMMANDS.contains(root);
    }

    private boolean isAllowedCommand(String raw) {
        if (raw == null || raw.isBlank()) return false;

        String command = raw.charAt(0) == '/' ? raw.substring(1) : raw;
        String root = command.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        int namespace = root.indexOf(':');
        if (namespace >= 0 && namespace + 1 < root.length()) {
            root = root.substring(namespace + 1);
        }

        for (String configured : getConfig().getStringList("commands.allowed-while-tagged")) {
            String allowed = configured == null ? "" : configured.trim().toLowerCase(Locale.ROOT);
            if (allowed.startsWith("/")) allowed = allowed.substring(1);
            int allowedNamespace = allowed.indexOf(':');
            if (allowedNamespace >= 0 && allowedNamespace + 1 < allowed.length()) {
                allowed = allowed.substring(allowedNamespace + 1);
            }
            if (!allowed.isBlank() && allowed.equals(root)) return true;
        }

        return false;
    }

    private void hookFly() {
        fly = getServer().getServicesManager().load(MiraFlyApi.class);
        factionFlight = getServer().getServicesManager().load(FactionFlightController.class);

        if (getServer().getPluginManager().isPluginEnabled("MiraFly") && fly == null) {
            getLogger().warning("MiraFly is enabled but MiraFlyApi was not available.");
        }
    }

    private boolean disableFly(Player player, boolean notify) {
        if (player == null || !player.isOnline()) return false;

        if (fly == null && getServer().getPluginManager().isPluginEnabled("MiraFly")) {
            hookFly();
        }

        boolean changed = false;
        UUID playerId = player.getUniqueId();

        if (fly != null && fly.factionActive(playerId)) {
            if (factionFlight != null && factionFlight.active(playerId)) {
                FactionFlightController.ToggleResult result = factionFlight.toggle(player);
                changed |= result.success() && !result.enabled();
            }
        }

        if (fly != null && fly.active(playerId) && !fly.factionActive(playerId)) {
            fly.toggle(player);
            changed = true;
        }

        if (fly != null && fly.active(playerId)) {
            if (player.getGameMode() != GameMode.CREATIVE
                    && player.getGameMode() != GameMode.SPECTATOR) {
                if (player.isFlying()) player.setFlying(false);
                player.setAllowFlight(false);
                changed = true;
            }
        }

        if (changed && notify) {
            String text = message("messages.fly-disabled",
                    "&cFlight was disabled because you entered combat.");
            if (!text.isBlank()) send(player, text);
        }

        return changed;
    }

    private String message(String path, String fallback) {
        return getConfig().getString(path, fallback);
    }

    private void send(CommandSender sender, String raw) {
        if (raw == null || raw.isBlank()) return;
        core.messages().send(sender, raw);
    }

    private final class CombatTagService implements CombatTagApi {
        private final Map<UUID, CombatState> tags = new ConcurrentHashMap<>();

        @Override
        public boolean inCombat(UUID player) {
            CombatState state = tags.get(player);
            if (state == null) return false;
            if (state.expiresAtMillis() <= System.currentTimeMillis()) {
                expire(player, state);
                return false;
            }
            return true;
        }

        @Override
        public Duration remaining(UUID player) {
            CombatState state = tags.get(player);
            if (state == null) return Duration.ZERO;

            long millis = state.expiresAtMillis() - System.currentTimeMillis();
            if (millis <= 0L) {
                expire(player, state);
                return Duration.ZERO;
            }
            return Duration.ofMillis(millis);
        }

        @Override
        public Optional<UUID> opponent(UUID player) {
            return inCombat(player)
                    ? Optional.ofNullable(tags.get(player)).map(CombatState::opponent)
                    : Optional.empty();
        }

        @Override
        public boolean tag(Player attacker, Player victim) {
            if (attacker == null || victim == null) return false;
            if (attacker.getUniqueId().equals(victim.getUniqueId())) return false;
            if (safeZone(attacker) || safeZone(victim)) return false;
            tagPair(attacker, victim);
            return true;
        }

        @Override
        public boolean clear(UUID player) {
            CombatState removed = tags.remove(player);
            if (removed == null) return false;

            Player online = Bukkit.getPlayer(player);
            if(online!=null&&getConfig().getBoolean("actionbar.enabled",true))online.sendActionBar(net.kyori.adventure.text.Component.empty());
            Bukkit.getPluginManager().callEvent(
                    new CombatTagChangedEvent(online, player, removed.opponent(),
                            CombatTagChangedEvent.Change.CLEARED, 0L));
            return true;
        }

        void tagPair(Player attacker, Player victim) {
            long durationMillis = Math.max(
                    1L, getConfig().getLong("tag-duration-seconds", 30L)) * 1000L;
            long expires = System.currentTimeMillis() + durationMillis;

            tagOne(attacker, victim.getUniqueId(), victim.getName(), expires);
            tagOne(victim, attacker.getUniqueId(), attacker.getName(), expires);

            core.audit().record(
                    "MiraCombatTag",
                    "PVP_COMBAT_TAG",
                    attacker.getUniqueId(),
                    attacker.getName(),
                    victim.getUniqueId().toString(),
                    "PvP combat tag applied to both players",
                    Map.of(
                            "attacker", attacker.getUniqueId().toString(),
                            "victim", victim.getUniqueId().toString(),
                            "durationSeconds", Long.toString(durationMillis / 1000L),
                            "world", victim.getWorld().getName()
                    )
            );
        }

        private void tagOne(Player player, UUID opponent, String opponentName, long expires) {
            UUID playerId = player.getUniqueId();
            CombatState previous = tags.put(playerId, new CombatState(opponent, expires));
            boolean refreshed = previous != null
                    && previous.expiresAtMillis() > System.currentTimeMillis();

            if (!refreshed) {
                String text = message("messages.enter",
                        "&cYou are now in combat with &f%opponent%&c for &f%seconds%s&c.")
                        .replace("%opponent%", opponentName)
                        .replace("%seconds%", Long.toString(tagSeconds()));
                if (!text.isBlank()) send(player, text);
            } else {
                String text = message("messages.refresh", "")
                        .replace("%opponent%", opponentName)
                        .replace("%seconds%", Long.toString(tagSeconds()));
                if (!text.isBlank()) send(player, text);
            }

            disableFly(player, !refreshed);
            if(getConfig().getBoolean("restrictions.elytra",true)&&player.isGliding())player.setGliding(false);

            Bukkit.getPluginManager().callEvent(
                    new CombatTagChangedEvent(
                            player,
                            playerId,
                            opponent,
                            refreshed
                                    ? CombatTagChangedEvent.Change.REFRESHED
                                    : CombatTagChangedEvent.Change.TAGGED,
                            expires
                    )
            );
        }

        void maintenance() {
            long now = System.currentTimeMillis();

            for (Map.Entry<UUID, CombatState> entry : new ArrayList<>(tags.entrySet())) {
                UUID playerId = entry.getKey();
                CombatState state = entry.getValue();

                if (state.expiresAtMillis() <= now) {
                    expire(playerId, state);
                    continue;
                }

                Player online = Bukkit.getPlayer(playerId);
                if (online != null && online.isOnline() && getConfig().getBoolean("actionbar.enabled", true)) {
                    String opponent = java.util.Objects.toString(Bukkit.getOfflinePlayer(state.opponent()).getName(), "Unknown");
                    String bar = getConfig().getString("actionbar.format", "&c&lCOMBAT &8| &f%time%s &8| &cOpponent: &f%opponent%")
                            .replace("%time%", Long.toString(Math.max(0,(state.expiresAtMillis()-now+999)/1000))).replace("%opponent%", opponent);
                    online.sendActionBar(net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacyAmpersand().deserialize(bar));
                }
                if (online != null && online.isOnline()
                        && fly != null && fly.active(playerId)) {
                    disableFly(online, false);
                }
            }
        }

        private void expire(UUID playerId, CombatState expected) {
            if (!tags.remove(playerId, expected)) return;

            Player online = Bukkit.getPlayer(playerId);
            if (online != null && online.isOnline()) {
                if (getConfig().getBoolean("actionbar.enabled", true)) online.sendActionBar(net.kyori.adventure.text.Component.empty());
                String text = message("messages.expired",
                        "&aYou are no longer in combat.");
                if (!text.isBlank()) send(online, text);
            }

            Bukkit.getPluginManager().callEvent(
                    new CombatTagChangedEvent(
                            online,
                            playerId,
                            expected.opponent(),
                            CombatTagChangedEvent.Change.EXPIRED,
                            0L
                    )
            );
        }

        private long tagSeconds() {
            return Math.max(1L, getConfig().getLong("tag-duration-seconds", 30L));
        }
    }

    private record CombatState(UUID opponent, long expiresAtMillis) { }
}
