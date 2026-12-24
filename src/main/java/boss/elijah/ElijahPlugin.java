package boss.elijah;

import java.io.File;
import java.io.IOException;
import java.util.*;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.plugin.java.JavaPlugin;

public final class ElijahPlugin extends JavaPlugin implements Listener {
    private final List<Fight> fights = new ArrayList<>();
    /** Temporary intro blocks: protected while placed, and remembered on disk in case of a crash. */
    private final Set<Location> temp = new HashSet<>();
    /** Fake TNT: visuals only. */
    final Set<UUID> props = new HashSet<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        File file = new File(getDataFolder(), "temp.yml");
        for (Object o : YamlConfiguration.loadConfiguration(file).getList("blocks", List.of())) {
            if (o instanceof Location l && l.getWorld() != null
                    && (l.getBlock().getType() == Material.ENDER_CHEST || l.getBlock().getType() == Material.BLACK_SHULKER_BOX || l.getBlock().getType() == Material.WATER)) {
                l.getBlock().setType(Material.AIR);
            }
        }
        saveTemp();
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, () -> {
            for (Fight f : List.copyOf(fights)) {
                if (!f.tick()) fights.remove(f);
            }
        }, 1L, 1L);
    }

    @Override
    public void onDisable() {
        fights.forEach(Fight::remove);
        fights.clear();
    }

    private void saveTemp() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("blocks", new ArrayList<>(temp));
        try {
            y.save(new File(getDataFolder(), "temp.yml"));
        } catch (IOException e) {
            getLogger().warning("Could not save temp.yml: " + e.getMessage());
        }
    }

    void place(Block b, Material m) {
        temp.add(b.getLocation());
        saveTemp();
        b.setType(m);
    }

    void unplace(Block b) {
        if (temp.remove(b.getLocation())) {
            b.setType(Material.AIR);
            saveTemp();
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length >= 2 && args[0].equalsIgnoreCase("summon")) {
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                sender.sendMessage("That player is not online.");
            } else if (!Fight.fair(target) || target.getWorld().getDifficulty() == Difficulty.PEACEFUL) {
                sender.sendMessage("Target must be in survival or adventure, and not on Peaceful.");
            } else if (fights.stream().anyMatch(f -> f.targetId.equals(target.getUniqueId()))) {
                sender.sendMessage("Elijah is already fighting them.");
            } else {
                List<String> flags = Arrays.stream(args).skip(2).map(s -> s.toLowerCase(Locale.ROOT)).toList();
                fights.add(new Fight(this, target, !flags.contains("rush"), flags.contains("hard")));
            }
            return true;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("dismiss")) {
            fights.removeIf(f -> {
                Player p = Bukkit.getPlayer(f.targetId);
                boolean match = args[1].equalsIgnoreCase("all") || (p != null && p.getName().equalsIgnoreCase(args[1]));
                if (match) f.dismiss();
                return match;
            });
            return true;
        }
        return false;
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onDamage(EntityDamageEvent e) {
        for (Fight f : List.copyOf(fights)) {
            if (e.getEntity().equals(f.body)) {
                // Hits on the visible body count against the fighter inside it.
                e.setCancelled(true);
                if (e instanceof EntityDamageByEntityEvent by && !by.getDamager().equals(f.boss)) {
                    f.boss.damage(e.getDamage(), by.getDamager());
                }
                return;
            }
            if (e.getEntity().equals(f.boss)) f.onHurt(e);
            if (e instanceof EntityDamageByEntityEvent by && by.getDamager().equals(f.boss)) f.onAttack(by);
        }
    }

    @EventHandler
    public void onDeath(EntityDeathEvent e) {
        fights.removeIf(f -> {
            if (!e.getEntity().equals(f.boss)) return false;
            f.onDeath(e);
            return true;
        });
    }

    @EventHandler
    public void onEat(PlayerItemConsumeEvent e) {
        fights.forEach(f -> f.onEat(e.getPlayer()));
    }

    @EventHandler
    public void onTransform(EntityTransformEvent e) {
        if (fights.stream().anyMatch(f -> e.getEntity().equals(f.boss))) e.setCancelled(true);
    }

    // His clutch water does not spread and cannot be scooped up.
    @EventHandler(ignoreCancelled = true)
    public void onFlow(BlockFromToEvent e) {
        if (temp.contains(e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onScoop(PlayerBucketFillEvent e) {
        if (temp.contains(e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onFill(BlockPlaceEvent e) {
        if (temp.contains(e.getBlock().getLocation())) e.setCancelled(true);
    }

    // Intro blocks cannot be taken, opened, blown up or pushed.
    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (temp.contains(e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void onUse(PlayerInteractEvent e) {
        if (e.getClickedBlock() != null && temp.contains(e.getClickedBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void onBlockBoom(BlockExplodeEvent e) {
        e.blockList().removeIf(b -> temp.contains(b.getLocation()));
    }

    @EventHandler
    public void onPush(BlockPistonExtendEvent e) {
        if (e.getBlocks().stream().anyMatch(b -> temp.contains(b.getLocation()))) e.setCancelled(true);
    }

    @EventHandler
    public void onPull(BlockPistonRetractEvent e) {
        if (e.getBlocks().stream().anyMatch(b -> temp.contains(b.getLocation()))) e.setCancelled(true);
    }

    @EventHandler
    public void onBoom(EntityExplodeEvent e) {
        if (props.contains(e.getEntity().getUniqueId())) e.setCancelled(true);
        e.blockList().removeIf(b -> temp.contains(b.getLocation()));
    }

    @EventHandler
    public void onPrime(ExplosionPrimeEvent e) {
        if (props.contains(e.getEntity().getUniqueId())) e.setCancelled(true);
    }

    @EventHandler
    public void onLand(EntityChangeBlockEvent e) {
        if (props.contains(e.getEntity().getUniqueId())) e.setCancelled(true);
    }

    @EventHandler
    public void onCartBreak(VehicleDestroyEvent e) {
        if (props.contains(e.getVehicle().getUniqueId())) e.setCancelled(true);
    }
}
