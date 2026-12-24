package boss.elijah;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.*;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.CrossbowMeta;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/** Player-style movement and the ground fight, following the mod's Stagnated.java and Tuning.java. */
final class Moves {
    private enum Bow { NONE, HOP, RISE, LOAD, AIM, RECOVER }

    private static final class Rocket {
        Location at; Vector dir; Player target; double speed, homing, damage; int age; Firework shell;
    }

    private final Fight f;
    private final Zombie boss;
    private final List<Rocket> rockets = new ArrayList<>();

    private Bow bow = Bow.NONE;
    private int bowTicks, bowCool = 100, close, far, stall;
    private boolean air, stalled;
    private double riseTo;

    private int sinceSwing, sinceLanded, combo, comboWind, critCool;
    private int blockTicks, axeCool, axeOut;
    private int recentHits, recentWindow, guard, guardCool, guardRest;
    private int strafeDir = 1, strafeTicks, pearlWind, pearlCool, knocked;
    private int stock, stockCool = 100, meleeStock, chain, chainTotal, chainGap;
    private boolean stocking, unload;
    private Location cover;
    private int evade, windCool, escapeCool, shieldCool;
    private boolean threatened;
    private int reactCool;

    Moves(Fight f) {
        this.f = f;
        this.boss = f.boss;
    }

    /** True while a move is in progress, so he should not switch to a mace launch. */
    boolean busy() {
        return bow != Bow.NONE || comboWind > 0 || pearlWind > 0 || axeOut > 0;
    }

    /** True while the red warning outline should show. */
    boolean warning() {
        return comboWind > 0 || bow == Bow.LOAD || bow == Bow.AIM;
    }

    void hurt() {
        knocked = 6; // let knockback carry him, like a player
    }

    /** Guard and mace parry. Returns true if the hit is stopped. */
    boolean blocks(Player attacker, double amount) {
        Material held = attacker.getInventory().getItemInMainHand().getType();
        if (guard > 0) {
            Vector facing = boss.getLocation().getDirection().setY(0);
            boolean overhead = attacker.getLocation().getY() > boss.getLocation().getY() + 1;
            if (overhead || facing.dot(flat(attacker.getLocation())) > 0) {
                if (held.name().endsWith("_AXE")) {
                    dropGuard();
                    guardCool = 100;
                    boss.getWorld().playSound(boss.getLocation(), Sound.ITEM_SHIELD_BREAK, 1.3f, 1f);
                } else {
                    boss.getWorld().playSound(boss.getLocation(), Sound.ITEM_SHIELD_BLOCK, 1.2f, 0.9f);
                }
                return true;
            }
        }
        recentWindow = 60;
        if (++recentHits >= 2 && guardCool <= 0 && guardRest <= 0 && bow == Bow.NONE && comboWind <= 0) {
            guard = 50;
            recentHits = 0;
            f.body.getEquipment().setItemInOffHand(new ItemStack(Material.SHIELD));
        }
        return false;
    }

    private void dropGuard() {
        guard = 0;
        guardRest = 30;
        f.body.getEquipment().setItemInOffHand(null);
    }

    /** Stops everything, for phase changes and launches. */
    void reset() {
        bow = Bow.NONE;
        stocking = false;
        chain = 0;
        evade = 0;
        cover = null;
        comboWind = 0;
        pearlWind = 0;
        axeOut = 0;
        combo = 0;
        if (guard > 0) dropGuard();
        boss.setGravity(true);
    }

    void cleanup() {
        rockets.forEach(r -> r.shell.remove());
        rockets.clear();
    }

    private Vector flat(Location to) {
        Vector v = to.toVector().subtract(boss.getLocation().toVector()).setY(0);
        return v.lengthSquared() < 1.0E-4 ? new Vector(1, 0, 0) : v;
    }

    private void face(Player p) {
        Vector v = p.getEyeLocation().toVector().subtract(boss.getEyeLocation().toVector());
        Location l = boss.getLocation().setDirection(v);
        boss.setRotation(l.getYaw(), l.getPitch());
    }

    /** Sprint, sprint-jump and strafe at vanilla player speeds. */
    private void walk(Player target, double dist) {
        if (knocked > 0 || !boss.isOnGround()) return;
        Vector ahead = flat(target.getLocation()).normalize();
        Vector move = new Vector();
        if (dist > 2.6) {
            double speed = guard > 0 ? 0.12 : f.phaseTwo ? 0.31 : 0.28;
            move = ahead.clone().multiply(speed);
        }
        if (dist < 5) {
            if (--strafeTicks <= 0) {
                strafeDir = -strafeDir;
                strafeTicks = 20 + ThreadLocalRandom.current().nextInt(30);
            }
            move.add(new Vector(-ahead.getZ(), 0, ahead.getX()).multiply(0.11 * strafeDir));
            if (dist < 1.8) move.subtract(ahead.clone().multiply(0.15));
        }
        double up = boss.getVelocity().getY();
        boolean wall = move.lengthSquared() > 0.001
            && !boss.getLocation().add(move.clone().normalize().multiply(0.8)).getBlock().isPassable();
        if (wall || (dist > 6 && guard <= 0)) {
            up = 0.42;
            if (!wall) move.multiply(1.3);
        }
        boss.setVelocity(move.setY(up));
    }

    private void swing(Player p, double damage, double knock) {
        f.body.swingMainHand();
        sinceSwing = 0;
        boolean blocked = p.isBlocking();
        f.strike(p, damage * f.hitMult(), 0);
        if (blocked) return;
        sinceLanded = 0;
        p.setVelocity(flat(p.getLocation()).normalize().multiply(knock).setY(knock > 1 ? 0.4 : 0.3));
        p.setFireTicks(80);
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_PLAYER_ATTACK_STRONG, 1f, 1f);
    }

    void tick(Player target) {
        double dist = boss.getLocation().distance(target.getLocation());
        boolean sees = boss.hasLineOfSight(target);
        sinceSwing++;
        sinceLanded++;
        knocked--;
        critCool--;
        axeCool--;
        guardCool--;
        guardRest--;
        windCool--;
        reactCool--;
        escapeCool--;
        shieldCool--;
        stockCool--;
        pearlCool--;
        if (--recentWindow <= 0) recentHits = 0;
        if (guard > 0 && --guard == 0) dropGuard();
        face(target);
        if (antiMace(target, dist)) return;

        // Point-blank pressure still earns him a rocket now and then.
        if (bow == Bow.NONE && stock < 5 && dist < 7 && ++meleeStock >= 100) {
            meleeStock = 0;
            stock++;
        }

        if (bow != Bow.NONE) {
            tickBow(target, dist);
            return;
        }
        if (--bowCool <= 0 && comboWind <= 0 && axeOut <= 0 && pearlWind <= 0 && dist <= 22 && sees && startBow(target, dist)) return;
        if (stockCool <= 0 && !unload && stock < 5 && dist >= 6 && comboWind <= 0 && axeOut <= 0 && pearlWind <= 0
                && ThreadLocalRandom.current().nextDouble() < 0.04) {
            stocking = true;
            air = false;
            bowTicks = 0;
            if (guard > 0) dropGuard();
            hold(false);
            load();
            return;
        }
        close = dist < 2.5 ? close + 1 : Math.max(0, close - 2);
        far = dist >= 9 ? far + 1 : Math.max(0, far - 2);

        // Ender pearl when he cannot get to you.
        if (pearlWind > 0) {
            if (--pearlWind == 0) {
                Location to = target.getLocation().subtract(target.getLocation().getDirection().setY(0).normalize().multiply(2));
                if (!to.getBlock().isPassable() || !to.clone().add(0, 1, 0).getBlock().isPassable()) to = target.getLocation();
                boss.teleport(to);
                sinceLanded = 0;
                pearlCool = 100;
            }
            return;
        }
        if (pearlCool <= 0 && (dist > 24 || (dist > 6 && sinceLanded >= 160)
                || (dist > 2 && target.getLocation().getY() - boss.getLocation().getY() > 3.5 && target.isOnGround()))) {
            pearlWind = 12;
            boss.getWorld().playSound(boss.getLocation(), Sound.ENTITY_ENDER_PEARL_THROW, 1.2f, 1f);
            f.body.swingMainHand();
            return;
        }

        // Telegraphed heavy swing after two hits.
        if (comboWind > 0) {
            if (--comboWind == 0) {
                combo = 0;
                if (dist <= 3.6) swing(target, 8.0, 0.9);
            }
            return;
        }

        walk(target, dist);

        // Axe out if you turtle behind a shield.
        if (axeOut <= 0 && axeCool <= 0 && dist < 5) {
            blockTicks = target.isBlocking() ? blockTicks + 1 : Math.max(0, blockTicks - 1);
            if (blockTicks >= 60) {
                blockTicks = 0;
                axeOut = 40;
                if (guard > 0) dropGuard();
                f.hold(Material.DIAMOND_AXE);
            }
        }
        if (axeOut > 0) {
            axeOut--;
            if (dist <= 3.0 && axeOut < 30) {
                if (target.isBlocking()) {
                    target.clearActiveItem();
                    target.setCooldown(Material.SHIELD, 100);
                    target.getWorld().playSound(target.getLocation(), Sound.ITEM_SHIELD_BREAK, 1f, 1f);
                }
                swing(target, 6.0, 0.45);
                axeOut = 0;
            }
            if (axeOut == 0) {
                axeCool = 300;
                f.hold(f.sword());
            }
            return;
        }

        if (guard > 0 || dist > 3.0 || !sees) return;
        if (combo >= 3) {
            comboWind = 20;
            f.voice("warning");
            return;
        }
        if (critCool <= 0 && boss.isOnGround() && dist > 2.0 && ThreadLocalRandom.current().nextDouble() < 0.03) {
            boss.setVelocity(flat(target.getLocation()).normalize().multiply(0.2).setY(0.46));
            critCool = 60;
        }
        if (sinceSwing >= 18) {
            boolean crit = !boss.isOnGround() && boss.getVelocity().getY() < 0;
            swing(target, (f.phaseTwo ? 6.0 : 5.0) * (crit ? 1.25 : 1.0), 0.45);
            combo++;
            f.hits++;
        }
    }

    /** Shown on the boss bar so players can see what he has saved up. */
    int stock() {
        return stock;
    }

    /** A player dropping on him with a mace: get under cover, wind charge them, back off, shield up or pearl. */
    private boolean antiMace(Player target, double dist) {
        boolean diving = target.getInventory().getItemInMainHand().getType() == Material.MACE
            && !target.isOnGround() && target.getFallDistance() > 2
            && target.getLocation().getY() - boss.getLocation().getY() > 2 && flat(target.getLocation()).length() < 10;
        if (evade > 0) {
            evade--;
            if (cover != null) {
                Vector to = flat(cover);
                double up = boss.getVelocity().getY();
                if (boss.isOnGround() && to.length() > 0.4) {
                    boolean wall = !boss.getLocation().add(to.clone().normalize().multiply(0.8)).getBlock().isPassable();
                    boss.setVelocity(to.normalize().multiply(0.31).setY(wall ? 0.42 : up));
                }
            }
            if (evade == 0) cover = null;
            if (guard > 0 || cover != null) return true;
            return false;
        }
        if (!diving) {
            threatened = false;
            return false;
        }
        if (threatened || reactCool > 0) return false; // one reaction per dive, so a good player can bait it
        threatened = true;
        ThreadLocalRandom r = ThreadLocalRandom.current();
        reactCool = 100;
        if (r.nextDouble() < 0.5) return false; // sometimes he just misses it
        if (bow != Bow.NONE) {
            bow = Bow.NONE;
            stocking = false;
            chain = 0;
            boss.setGravity(true);
        }
        comboWind = 0;
        axeOut = 0;
        Location spot = findCover();
        List<Integer> options = new ArrayList<>(List.of(2)); // backing away always works
        if (spot != null) options.add(0);
        if (windCool <= 0) options.add(1);
        if (shieldCool <= 0 && guardCool <= 0) options.add(3);
        if (escapeCool <= 0) options.add(4);
        switch (options.get(r.nextInt(options.size()))) {
            case 0 -> {
                cover = spot;
                evade = 40;
                f.hold(f.sword());
            }
            case 1 -> {
                windCool = 100;
                f.body.getEquipment().setItemInMainHand(new ItemStack(Material.WIND_CHARGE));
                f.body.swingMainHand();
                Vector aim = target.getBoundingBox().getCenter().add(new Vector(0, -1, 0)) // lead the fall a little
                    .subtract(boss.getEyeLocation().toVector()).normalize();
                boss.launchProjectile(WindCharge.class, aim.multiply(1.5));
                evade = 8;
            }
            case 3 -> {
                shieldCool = 160;
                f.hold(f.sword());
                f.body.getEquipment().setItemInOffHand(new ItemStack(Material.SHIELD));
                guard = 35;
                evade = 35;
            }
            case 4 -> {
                Location away = escapeSpot(target);
                if (away != null) {
                    escapeCool = 200;
                    boss.getWorld().playSound(boss.getLocation(), Sound.ENTITY_ENDER_PEARL_THROW, 1.2f, 1f);
                    boss.teleport(away);
                    boss.getWorld().spawnParticle(Particle.PORTAL, away, 25, 0.3, 0.8, 0.3, 0.2);
                    sinceLanded = 0;
                    evade = 10;
                    break;
                }
                cover = retreat(target);
                evade = 20;
            }
            default -> {
                cover = retreat(target);
                evade = 20;
            }
        }
        return true;
    }

    private Location retreat(Player target) {
        return boss.getLocation().subtract(flat(target.getLocation()).normalize().multiply(6));
    }

    private static boolean standable(Location l) {
        return l.getBlock().isPassable() && !l.getBlock().isLiquid() && l.clone().add(0, 1, 0).getBlock().isPassable()
            && l.clone().add(0, -1, 0).getBlock().getType().isSolid();
    }

    /** Somewhere close with leaves or a roof overhead. */
    private Location findCover() {
        Location here = boss.getLocation().toBlockLocation().add(0.5, 0, 0.5);
        for (int radius = 0; radius <= 7; radius++) {
            for (int x = -radius; x <= radius; x++) {
                for (int z = -radius; z <= radius; z++) {
                    if (Math.max(Math.abs(x), Math.abs(z)) != radius) continue;
                    Location l = here.clone().add(x, 0, z);
                    if (!standable(l)) continue;
                    for (int y = 2; y <= 6; y++) {
                        if (!l.clone().add(0, y, 0).getBlock().isPassable()) return l;
                    }
                }
            }
        }
        return null;
    }

    private Location escapeSpot(Player target) {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        for (int i = 0; i < 12; i++) {
            double a = r.nextDouble(Math.PI * 2), d = r.nextDouble(8, 13);
            Location l = boss.getLocation().add(Math.cos(a) * d, 0, Math.sin(a) * d);
            if (standable(l)) return l;
        }
        return null;
    }

    private static double chainFactor(int shots) {
        return shots <= 1 ? 1.0 : shots <= 3 ? 0.7 : 0.55;
    }

    private boolean startBow(Player target, double dist) {
        double hp = boss.getHealth() / f.maxHealth();
        ThreadLocalRandom r = ThreadLocalRandom.current();
        if (!((unload && stock > 0) || stock >= 5 || close >= 30 || far >= 40 || hp < 0.35 || r.nextDouble() < (f.phaseTwo ? 0.02 : 0.01))) return false;
        air = false; // no flying shot on a server
        close = 0;
        far = 0;
        bowTicks = 0;
        stall = 0;
        stalled = false;
        if (guard > 0) dropGuard();
        hold(false);
        if (air) {
            bow = Bow.RISE;
            riseTo = boss.getLocation().getY() + 22;
            boss.setGravity(false);
            boss.getWorld().playSound(boss.getLocation(), Sound.ENTITY_WIND_CHARGE_WIND_BURST, 1.5f, 1f);
        } else if (dist < 7) {
            bow = Bow.HOP;
            boss.setVelocity(flat(target.getLocation()).normalize().multiply(-1.2).setY(0.42));
            boss.getWorld().playSound(boss.getLocation(), Sound.ENTITY_WIND_CHARGE_WIND_BURST, 1.3f, 1.1f);
        } else {
            load();
        }
        return true;
    }

    private void load() {
        bow = Bow.LOAD;
        bowTicks = 0;
        f.voice("warning");
        boss.getWorld().playSound(boss.getLocation(), Sound.ITEM_CROSSBOW_LOADING_START, 1.5f, 1f);
    }

    private void hold(boolean loaded) {
        ItemStack stack = new ItemStack(Material.CROSSBOW);
        if (loaded) {
            CrossbowMeta meta = (CrossbowMeta) stack.getItemMeta();
            meta.addChargedProjectile(new ItemStack(Material.FIREWORK_ROCKET));
            stack.setItemMeta(meta);
        }
        f.body.getEquipment().setItemInMainHand(stack);
    }

    private void tickBow(Player target, double dist) {
        bowTicks++;
        if (stocking && dist < 3.5) { // rushed him: he drops the reload
            stocking = false;
            stockCool = 20;
            bow = Bow.NONE;
            f.hold(f.sword());
            return;
        }
        if (air && bow != Bow.RISE) boss.setVelocity(new Vector());
        switch (bow) {
            case HOP -> {
                if ((bowTicks >= 6 && boss.isOnGround()) || bowTicks >= 24) load();
            }
            case RISE -> {
                boss.setVelocity(new Vector(0, 0.85, 0));
                if (boss.getLocation().getY() >= riseTo || bowTicks > 40) {
                    boss.setVelocity(new Vector());
                    load();
                }
            }
            case LOAD -> {
                if (bowTicks >= (boss.getHealth() / f.maxHealth() < 0.35 ? 9 : 14)) {
                    hold(true);
                    boss.getWorld().playSound(boss.getLocation(), Sound.ITEM_CROSSBOW_LOADING_END, 1.5f, 1f);
                    if (stocking) {
                        stock++;
                        stocking = false;
                        stockCool = 20;
                        unload = ThreadLocalRandom.current().nextBoolean(); // keep stocking, or cash in
                        bow = Bow.NONE;
                        f.hold(f.sword());
                        return;
                    }
                    bow = Bow.AIM;
                    bowTicks = 0;
                }
            }
            case AIM -> {
                if (bowTicks < 5) return;
                // He waits out a raised shield, sometimes.
                if (!air && !stalled && target.isBlocking() && ThreadLocalRandom.current().nextBoolean()) {
                    stalled = true;
                    stall = 24 + ThreadLocalRandom.current().nextInt(17);
                }
                if (stall > 0 && target.isBlocking()) {
                    stall--;
                    return;
                }
                chain = Math.min(stock, 2);
                chainGap = 16;
                chainTotal = chain + 1;
                fire(target, (air ? 16.0 : damageAt(dist)) * chainFactor(chainTotal));
                hold(chain > 0);
                bow = Bow.RECOVER;
                bowTicks = 0;
            }
            case RECOVER -> {
                if (chain > 0) {
                    if (--chainGap <= 0) {
                        chain--;
                        stock--;
                        chainGap = 16;
                        fire(target, (air ? 16.0 : damageAt(dist)) * chainFactor(chainTotal));
                        hold(chain > 0);
                        bowTicks = 0;
                    }
                    return;
                }
                if (bowTicks < 13) return;
                unload = ThreadLocalRandom.current().nextBoolean();
                bow = Bow.NONE;
                bowCool = boss.getHealth() / f.maxHealth() < 0.35 || f.phaseTwo ? 160 : 200;
                if (air) {
                    boss.setGravity(true);
                    f.dive();
                } else {
                    f.hold(f.sword());
                }
            }
            default -> { }
        }
    }

    private static double damageAt(double d) {
        double[][] pts = {{2.5, 24}, {4.5, 19}, {8, 14}, {12, 9}};
        if (d <= pts[0][0]) return pts[0][1];
        for (int i = 1; i < pts.length; i++) {
            if (d <= pts[i][0]) {
                double k = (d - pts[i - 1][0]) / (pts[i][0] - pts[i - 1][0]);
                return pts[i - 1][1] + (pts[i][1] - pts[i - 1][1]) * k;
            }
        }
        return 9;
    }

    private void fire(Player target, double damage) {
        Rocket r = new Rocket();
        r.at = boss.getLocation().add(0, 1.35, 0).add(boss.getLocation().getDirection().multiply(0.8));
        r.dir = target.getBoundingBox().getCenter().subtract(r.at.toVector()).normalize();
        r.target = target;
        r.speed = air ? 3.4 : 2.2;
        r.homing = air ? 0.05 : 0.09;
        r.damage = damage;
        r.shell = boss.getWorld().spawn(r.at, Firework.class, w -> {
            w.setPersistent(false);
            w.setShotAtAngle(true);
            w.setTicksToDetonate(200);
        });
        rockets.add(r);
        boss.getWorld().playSound(boss.getLocation(), Sound.ENTITY_FIREWORK_ROCKET_LAUNCH, 2f, 1f);
    }

    /** Runs every tick, so shots in the air keep flying whatever he is doing. */
    void tickRockets() {
        for (Iterator<Rocket> it = rockets.iterator(); it.hasNext(); ) {
            Rocket r = it.next();
            World w = r.at.getWorld();
            boolean done = ++r.age > 90;
            int steps = (int) Math.ceil(r.speed / 0.6);
            double len = r.speed / steps;
            for (int i = 0; i < steps && !done; i++) {
                boolean live = !r.target.isDead() && r.target.getWorld().equals(w);
                if (live) {
                    Vector want = r.target.getBoundingBox().getCenter().subtract(r.at.toVector()).normalize();
                    r.dir = r.dir.multiply(1 - r.homing).add(want.multiply(r.homing)).normalize();
                }
                RayTraceResult hit = w.rayTraceBlocks(r.at, r.dir, len, FluidCollisionMode.NEVER, true);
                if (hit != null) {
                    r.at = hit.getHitPosition().toLocation(w);
                    done = true;
                } else {
                    r.at.add(r.dir.clone().multiply(len));
                    done = live && r.target.getBoundingBox().expand(0.4).contains(r.at.toVector());
                }
                w.spawnParticle(Particle.FIREWORK, r.at, 1, 0, 0, 0, 0);
            }
            if (!done) {
                r.shell.teleport(r.at);
                continue;
            }
            it.remove();
            r.shell.remove();
            explode(r);
        }
    }

    private void explode(Rocket r) {
        World w = r.at.getWorld();
        w.playSound(r.at, Sound.ENTITY_FIREWORK_ROCKET_LARGE_BLAST, 2.5f, 1f);
        w.spawnParticle(Particle.EXPLOSION, r.at, 2, 0.3, 0.3, 0.3);
        for (Player p : w.getPlayers()) {
            if (!Fight.fair(p) || p.getBoundingBox().getCenter().distance(r.at.toVector()) > 2.2) continue;
            Vector toBoss = boss.getLocation().toVector().subtract(p.getLocation().toVector()).setY(0);
            if (p.isBlocking() && boss.getWorld().equals(w) && toBoss.dot(p.getLocation().getDirection().setY(0)) > 0) {
                w.playSound(p.getLocation(), Sound.ITEM_SHIELD_BLOCK, 1.4f, 0.9f);
                continue;
            }
            if (!f.canHit(p)) continue;
            p.damage((p.equals(r.target) ? r.damage : r.damage * 0.6) * 0.35 * f.hitMult(),
                DamageSource.builder(DamageType.FIREWORKS).build()); // armor and Resistance both count
            p.setVelocity(p.getVelocity().add(new Vector(0, 0.25, 0)));
        }
    }
}
