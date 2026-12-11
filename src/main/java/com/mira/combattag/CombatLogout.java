package com.mira.combattag;

import com.mira.combattag.api.CombatTagApi;
import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.persistence.PersistentDataType;
import java.util.*;
import java.nio.file.*;
import java.io.*;

final class CombatLogout implements Listener, Runnable {
    private final MiraCombatTagPlugin plugin;
    private final CombatTagApi tags;
    private final NamespacedKey marker;
    private final File file;
    private final YamlConfiguration journal = new YamlConfiguration();
    private final Map<UUID,ArmorStand> bodies=new HashMap<>();
    private boolean locked;
    private final Map<UUID,Chunk> tickets=new HashMap<>();
    CombatLogout(MiraCombatTagPlugin plugin, CombatTagApi tags){
        this.plugin=plugin;this.tags=tags;marker=new NamespacedKey(plugin,"logout_body");
        file=new File(plugin.getDataFolder(),"combat-logout.yml");
        try{if(file.exists())journal.load(file);}catch(Exception e){locked=true;plugin.getLogger().severe("Combat logout journal unreadable: "+e);}
    }
    private boolean save(){
        if(locked)return false;
        Path temp=null;
        try{
            Files.createDirectories(file.toPath().toAbsolutePath().getParent());
            temp=Files.createTempFile(file.toPath().toAbsolutePath().getParent(),"logout-",".tmp");
            try(FileOutputStream out=new FileOutputStream(temp.toFile())){out.write(journal.saveToString().getBytes(java.nio.charset.StandardCharsets.UTF_8));out.getFD().sync();}
            Files.move(temp,file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);return true;
        }catch(Exception e){locked=true;plugin.getLogger().severe("Combat logout locked after save failure: "+e);return false;}
        finally{if(temp!=null)try{Files.deleteIfExists(temp);}catch(IOException ignored){}}
    }
    private org.bukkit.plugin.Plugin twilight(){return Bukkit.getPluginManager().getPlugin("ValkyriaTwilight");}
    private Object twilightCall(String method,Class<?>[] types,Object... args){
        var t=twilight();if(t==null||!t.isEnabled())throw new IllegalStateException("Twilight unavailable");
        try{return t.getClass().getMethod(method,types).invoke(t,args);}
        catch(ReflectiveOperationException e){throw new IllegalStateException("Twilight bridge "+method+" failed",e);}
    }
    private boolean isTwilight(Location at){
        var t=twilight();if(t==null)return false;
        if(t instanceof org.bukkit.plugin.java.JavaPlugin jp&&at!=null&&at.getWorld()!=null&&at.getWorld().getName().equals(jp.getConfig().getString("world")))return true;
        return false;
    }
    private boolean twilightEscrow(String k){return journal.getBoolean(k+".twilight",false)||isTwilight(journal.getLocation(k+".location"));}
    private boolean restore(Player p,Location at,boolean dead,boolean twilight){
        if(!twilight)return at!=null&&p.teleport(at);
        try{return Boolean.TRUE.equals(twilightCall("restoreTwilightLogout",new Class<?>[]{Player.class,Location.class,boolean.class},p,at,dead));}
        catch(RuntimeException ex){plugin.getLogger().severe(ex.toString());return false;}
    }
    private String key(UUID id){return "players."+id;}
    private boolean enabled(){return plugin.getConfig().getBoolean("combat-logging.enabled",false);}
    private UUID owner(Entity entity){String id=entity.getPersistentDataContainer().get(marker,PersistentDataType.STRING);try{return id==null?null:UUID.fromString(id);}catch(IllegalArgumentException e){return null;}}
    @EventHandler(priority=EventPriority.MONITOR)
    public void quit(PlayerQuitEvent event){
        Player p=event.getPlayer();UUID id=p.getUniqueId();String k=key(id);
        if(!enabled()||locked||p.isDead()||p.getGameMode()!=GameMode.SURVIVAL||!tags.inCombat(id)||journal.contains(k))return;
        journal.set(k+".state","PREPARED");
        journal.set(k+".location",p.getLocation());
        journal.set(k+".twilight",isTwilight(p.getLocation()));
        journal.set(k+".name",p.getName());
        journal.set(k+".deadline",System.currentTimeMillis()+Math.max(1,Math.min(3600,plugin.getConfig().getLong("combat-logging.timeout-seconds",120)))*1000L);
        journal.set(k+".opponent",tags.opponent(id).map(UUID::toString).orElse(""));
        journal.set(k+".inventory",Arrays.asList(p.getInventory().getContents()));
        journal.set(k+".held-slot",p.getInventory().getHeldItemSlot());
        journal.set(k+".health",Math.max(0.1,Math.min(p.getHealth(),plugin.getConfig().getDouble("combat-logging.body.health",20))));
        if(!save())return;
        p.getInventory().clear();p.getInventory().setArmorContents(new ItemStack[4]);p.getInventory().setItemInOffHand(null);
        p.saveData();
        journal.set(k+".state","ESCROW");if(save())spawn(id);
    }
    private void spawn(UUID id){
        if(locked||bodies.containsKey(id))return;
        String k=key(id);Location at=journal.getLocation(k+".location");
        if(at==null||at.getWorld()==null)return;
        if(!tickets.containsKey(id)){Chunk chunk=at.getChunk();chunk.addPluginChunkTicket(plugin);tickets.put(id,chunk);}
        ArmorStand stand=at.getWorld().spawn(at,ArmorStand.class,s->{
            s.setPersistent(false);s.setGravity(false);s.setArms(true);s.setBasePlate(false);
            s.setCustomName(org.bukkit.ChatColor.translateAlternateColorCodes('&',plugin.getConfig().getString("combat-logging.body.name","&c%player% &7(Disconnected)").replace("%player%",journal.getString(k+".name","Player"))));s.setCustomNameVisible(true);
            s.getPersistentDataContainer().set(marker,PersistentDataType.STRING,id.toString());
            s.setHealth(Math.max(0.1,Math.min(s.getMaxHealth(),journal.getDouble(k+".health",20))));
            if(plugin.getConfig().getBoolean("combat-logging.body.show-equipment",true)){
                ItemStack[] gear=items(k);var eq=s.getEquipment();
                if(eq!=null&&gear.length>=41){eq.setBoots(gear[36]);eq.setLeggings(gear[37]);eq.setChestplate(gear[38]);eq.setHelmet(gear[39]);eq.setItemInOffHand(gear[40]);eq.setItemInMainHand(gear[Math.max(0,Math.min(8,journal.getInt(k+".held-slot")))]);}
            }
            for(EquipmentSlot slot:EquipmentSlot.values())try{s.addEquipmentLock(slot,ArmorStand.LockType.ADDING_OR_CHANGING);s.addEquipmentLock(slot,ArmorStand.LockType.REMOVING_OR_CHANGING);}catch(IllegalArgumentException ignored){}
        });
        bodies.put(id,stand);
    }
    private void remove(UUID id){ArmorStand s=bodies.remove(id);if(s!=null)s.remove();Chunk chunk=tickets.remove(id);if(chunk!=null&&!tickets.containsValue(chunk))chunk.removePluginChunkTicket(plugin); }
    private ItemStack[] items(String k){
        List<?> list=journal.getList(k+".inventory",List.of());ItemStack[] result=new ItemStack[list.size()];
        for(int i=0;i<list.size();i++)if(list.get(i) instanceof ItemStack stack)result[i]=stack.clone();
        return result;
    }
    @EventHandler(priority=EventPriority.LOWEST)
    public void join(PlayerJoinEvent e){
        Player p=e.getPlayer();UUID id=p.getUniqueId();String k=key(id);
        if(locked){p.kickPlayer("Combat logout recovery unavailable. Contact staff.");return;}
        String state=journal.getString(k+".state","");if(state.isEmpty())return;
        remove(id);
        if(state.equals("PREPARED")||state.equals("RESTORING")||state.equals("DROPPING")||state.equals("DEATH_PENDING")){
            p.kickPlayer("Combat logout transaction requires staff reconciliation.");return;
        }
        if(state.equals("DEAD")){
            p.getInventory().clear();p.getInventory().setArmorContents(new ItemStack[4]);p.getInventory().setItemInOffHand(null);
            p.saveData();
            tags.clear(id);
            Location spawn=p.getRespawnLocation();
            if(spawn==null)spawn=Bukkit.getWorlds().getFirst().getSpawnLocation();
            if(!restore(p,spawn,true,twilightEscrow(k))){p.kickPlayer("Combat logout respawn unavailable.");return;}
            p.setHealth(p.getMaxHealth());p.setFoodLevel(20);p.setFireTicks(0);
            p.saveData();journal.set(k,null);save();return;
        }
        if(!state.equals("ESCROW")){p.kickPlayer("Unknown combat logout recovery state.");return;}
        if(System.currentTimeMillis()>=journal.getLong(k+".deadline")){finish(id);p.kickPlayer("Combat logout expired. Reconnect to respawn.");return;}
        if(Arrays.stream(p.getInventory().getContents()).anyMatch(i->i!=null&&!i.getType().isAir())){p.kickPlayer("Combat logout inventory conflict. Contact staff.");return;}
        Location at=journal.getLocation(k+".location");
        if(at==null||at.getWorld()==null||!restore(p,at,false,twilightEscrow(k))){p.kickPlayer("Combat logout location unavailable.");return;}
        journal.set(k+".state","RESTORING");if(!save()){p.kickPlayer("Combat logout recovery unavailable.");return;}
        p.getInventory().setContents(items(k));p.setHealth(Math.max(0.1,Math.min(p.getMaxHealth(),journal.getDouble(k+".health",p.getHealth()))));p.saveData();String opponent=journal.getString(k+".opponent","");
        journal.set(k,null);if(!save()){p.kickPlayer("Combat logout recovery unavailable.");return;}
        try{plugin.restoreLogoutTag(p,UUID.fromString(opponent));}catch(IllegalArgumentException ignored){}
    }
    private void finish(UUID id){
        UUID opponent=null;
        try{opponent=UUID.fromString(journal.getString(key(id)+".opponent",""));}catch(IllegalArgumentException ignored){}
        finish(id,opponent);
    }
    private void finish(UUID id,UUID killer){
        String k=key(id);
        if(locked||!"ESCROW".equals(journal.getString(k+".state")))return;
        Location at=journal.getLocation(k+".location");if(at==null||at.getWorld()==null)return;
        if(!tickets.containsKey(id)){Chunk chunk=at.getChunk();chunk.addPluginChunkTicket(plugin);tickets.put(id,chunk);}
        if(!at.getWorld().isChunkLoaded(at.getBlockX()>>4,at.getBlockZ()>>4))return;
        if(!plugin.offlineDeathReady()){plugin.getLogger().severe("Combat logout cannot settle until updated ValkyriaFactions is installed.");return;}
        boolean twilight=twilightEscrow(k);
        if(twilight){
            try{if(!Boolean.TRUE.equals(twilightCall("twilightLogoutReady",new Class<?>[]{})))return;}
            catch(RuntimeException ex){plugin.getLogger().severe(ex.toString());return;}
        }
        journal.set(k+".state","DROPPING");
        journal.set(k+".killer",killer==null?null:killer.toString());if(!save())return;
        ItemStack[] escrow=items(k);
        try{
            if(twilight){
                Object result=twilightCall("drainTwilightLogout",new Class<?>[]{ItemStack[].class},(Object)escrow);
                if(!(result instanceof List<?> list))throw new IllegalStateException("Invalid Twilight drain result");
                // Persist drained contents in the existing ambiguous-state journal before world drops.
                journal.set(k+".backpack-drops",list);if(!save())return;
                for(Object raw:list)if(raw instanceof ItemStack item&&!item.getType().isAir())at.getWorld().dropItemNaturally(at,item);
            }
            for(ItemStack item:escrow)if(item!=null&&!item.getType().isAir())at.getWorld().dropItemNaturally(at,item);
        }catch(RuntimeException ex){plugin.getLogger().severe("Combat logout drop reconciliation required for "+id+": "+ex);return;}
        remove(id);
        journal.set(k+".state","DEATH_PENDING");journal.set(k+".inventory",null);journal.set(k+".backpack-drops",null);if(!save())return;
        try{
            plugin.recordOfflineDeath(id,killer);
            if(twilight)twilightCall("recordTwilightLogout",new Class<?>[]{UUID.class,String.class,UUID.class,Location.class},id,journal.getString(k+".name",id.toString()),killer,at);
            tags.clear(id);
            journal.set(k+".state","DEAD");save();
        }catch(RuntimeException failure){plugin.getLogger().severe("Combat logout statistics reconciliation required for "+id+": "+failure);}
    }
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void damage(EntityDamageEvent e){
        UUID id=owner(e.getEntity());if(id==null)return;
        e.setCancelled(true);
        if(locked||!(e.getEntity() instanceof ArmorStand s))return;
        if(!(e instanceof EntityDamageByEntityEvent by))return;
        if(!(by.getDamager() instanceof Player)&&!(by.getDamager() instanceof Projectile pr&&pr.getShooter() instanceof Player))return;
        double health=s.getHealth()-e.getFinalDamage();
        Player killer=by.getDamager() instanceof Player p?p:(Player)((Projectile)by.getDamager()).getShooter();
        if(killer.getUniqueId().equals(id)||!plugin.canAttackLogout(killer,id,s.getLocation()))return;
        if(twilightEscrow(key(id))){try{if(!Boolean.TRUE.equals(twilightCall("canAttackTwilightLogout",new Class<?>[]{Player.class,UUID.class,Location.class},killer,id,s.getLocation())))return;}catch(RuntimeException ex){return;}}
        if(health<=0)finish(id,killer.getUniqueId());else {journal.set(key(id)+".health",health);if(save())s.setHealth(health);}
    }
    @EventHandler public void manipulate(PlayerArmorStandManipulateEvent e){if(owner(e.getRightClicked())!=null)e.setCancelled(true);}
    @EventHandler public void death(EntityDeathEvent e){UUID id=owner(e.getEntity());if(id!=null){e.getDrops().clear();e.setDroppedExp(0);bodies.remove(id);}}
    @Override public void run(){
        if(locked)return;var root=journal.getConfigurationSection("players");if(root==null)return;
        for(String raw:new HashSet<>(root.getKeys(false)))try{
            UUID id=UUID.fromString(raw);String k=key(id);if(!"ESCROW".equals(journal.getString(k+".state")))continue;
            if(Bukkit.getPlayer(id)!=null)continue;
            ArmorStand stand=bodies.get(id);if(stand!=null&&!stand.isValid())bodies.remove(id);
            if(System.currentTimeMillis()>=journal.getLong(k+".deadline"))finish(id);else spawn(id);
        }catch(RuntimeException e){plugin.getLogger().warning("Combat logout recovery: "+e.getMessage());}
    }
    boolean recoveryCommand(org.bukkit.command.CommandSender sender,String[] args){
        if(!sender.hasPermission("valkyriacombattag.recovery")){sender.sendMessage("No permission.");return true;}
        if(args.length==1&&args[0].equalsIgnoreCase("list")){
            var root=journal.getConfigurationSection("players");
            sender.sendMessage("Journal locked: "+locked);
            if(root!=null)for(String id:root.getKeys(false))sender.sendMessage(id+" "+root.getString(id+".name","")+" "+root.getString(id+".state",""));
            return true;
        }
        if(args.length<2){sender.sendMessage("/combatlogout list | inspect <uuid> | resolve <uuid> <keep-player|restore-escrow|mark-dead> confirm");return true;}
        UUID id;try{id=UUID.fromString(args[1]);}catch(IllegalArgumentException ex){sender.sendMessage("Use the UUID from /combatlogout list.");return true;}
        String k=key(id),state=journal.getString(k+".state","");
        if(state.isEmpty()){sender.sendMessage("No transaction.");return true;}
        if(args[0].equalsIgnoreCase("inspect")){
            sender.sendMessage(journal.getString(k+".name","")+" "+state+" items="+Arrays.stream(items(k)).filter(Objects::nonNull).count()+" location="+journal.getLocation(k+".location"));return true;
        }
        if(!args[0].equalsIgnoreCase("resolve")||args.length!=4||!args[3].equalsIgnoreCase("confirm")){sender.sendMessage("Explicit confirmation required.");return true;}
        if(locked||Bukkit.getPlayer(id)!=null||!Set.of("PREPARED","RESTORING","DROPPING","DEATH_PENDING").contains(state)){sender.sendMessage("Only offline ambiguous transactions in a writable journal can be reconciled.");return true;}
        String action=args[2].toLowerCase(Locale.ROOT);
        if(action.equals("restore-escrow")&&Set.of("PREPARED","RESTORING").contains(state)&&items(k).length==41){journal.set(k+".state","ESCROW");journal.set(k+".deadline",System.currentTimeMillis()+120000);}
        else if(action.equals("keep-player")&&Set.of("PREPARED","RESTORING","DEATH_PENDING").contains(state))journal.set(k,null);
        else if(action.equals("mark-dead")&&Set.of("DROPPING","DEATH_PENDING").contains(state)){journal.set(k+".state","DEAD");journal.set(k+".inventory",null);}
        else{sender.sendMessage("Resolution not permitted for this state.");return true;}
        if(save()){remove(id);plugin.getLogger().warning("Combat logout recovery "+sender.getName()+" "+id+" "+state+" -> "+action);sender.sendMessage("Resolution saved. Ensure player data and world drops were reconciled before allowing login.");}
        else sender.sendMessage("Save failed; journal locked.");
        return true;
    }
    void shutdown(){for(UUID id:new HashSet<>(tickets.keySet()))remove(id);for(UUID id:new HashSet<>(bodies.keySet()))remove(id);}
}
