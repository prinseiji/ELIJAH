package boss.elijah;

import com.destroystokyo.paper.profile.ProfileProperty;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.block.Block;
import org.bukkit.block.Lidded;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.entity.*;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** One Elijah fight. Numbers come from the mod's Tuning.java unless noted. */
final class Fight {
    private enum State { INTRO, SWORD, WINDUP, AIR, EATING, TRANSFORM, EXHAUSTED, STAB, POTTING, BLAST }

    private final ElijahPlugin plugin;
    final Zombie boss;
    private final Hud hud = new Hud();
    private final List<Mark> marks = new ArrayList<>();
    private State state = State.SWORD;
    final UUID targetId;
    final Mannequin body;
    private final boolean hard;
    private Block enderChest, shulker;
    private final List<Entity> fakes = new ArrayList<>();
    private int eatCooldown = 200, runCooldown = 200, running, tpCooldown, doom = -1;
    private String track;
    private int trackLeft;
    private final Set<UUID> listeners = new HashSet<>();
    int hits;
    private final Moves moves;
    private int timer, apples = 3, idle, barrageIn = 400, slamsLeft;
    boolean phaseTwo;
    private boolean stun, burst;
    private double peakY;

    private static final class Mark {
        Location at; final Player follow; int left;
        Mark(Location at, Player follow, int left) { this.at = at; this.follow = follow; this.left = left; }
    }

    Fight(ElijahPlugin plugin, Player target, boolean intro, boolean hard) {
        this.plugin = plugin;
        this.hard = hard;
        this.targetId = target.getUniqueId();
        Location at = spawnSpot(target);
        double health = plugin.getConfig().getDouble("health", 100);
        boss = at.getWorld().spawn(at, Zombie.class, CreatureSpawnEvent.SpawnReason.CUSTOM, z -> {
            z.setAdult();
            z.setShouldBurnInDay(false);
            z.setCanPickupItems(false);
            z.setRemoveWhenFarAway(false);
            z.setPersistent(false);
            z.setInvisible(true);
            z.setSilent(true);
            z.getEquipment().clear();
            z.customName(Component.text("xX_ELIJ4H_Xx"));
            z.getAttribute(Attribute.MAX_HEALTH).setBaseValue(health);
            z.getAttribute(Attribute.SPAWN_REINFORCEMENTS).setBaseValue(0);
            z.setHealth(health);
        });
        Bukkit.getMobGoals().removeAllGoals(boss);
        moves = new Moves(this);
        body = at.getWorld().spawn(at, Mannequin.class, m -> {
            m.setPersistent(false);
            m.setImmovable(true);
            m.setGravity(false);
            m.setCollidable(false);
            m.setDescription(null);
            m.customName(Component.text("xX_ELIJ4H_Xx"));
            m.setCustomNameVisible(true);
            String value = plugin.getConfig().getString("skin.value", "");
            String signature = plugin.getConfig().getString("skin.signature", "");
            if (!value.isEmpty() && !signature.isEmpty()) {
                m.setProfile(ResolvableProfile.resolvableProfile()
                    .addProperty(new ProfileProperty("textures", value, signature)).build());
            }
        });
        announce(Component.text("xX_ELIJ4H_Xx joined the game", NamedTextColor.YELLOW));
        say("join");
        voice("summon");
        if (intro) {
            boss.setAI(false);
            go(State.INTRO);
        } else {
            armor("DIAMOND");
            hold(Material.DIAMOND_SWORD);
        }
    }

    /** A standable spot a few blocks in front of the target, or their own position. */
    private static Location spawnSpot(Player p) {
        Vector ahead = p.getLocation().getDirection().setY(0);
        if (ahead.lengthSquared() < 0.01) ahead = new Vector(1, 0, 0);
        ahead.normalize();
        for (int d = 7; d >= 2; d--) {
            Location l = p.getLocation().add(ahead.clone().multiply(d));
            Block b = l.getBlock();
            if (b.isPassable() && b.getRelative(0, 1, 0).isPassable() && b.getRelative(0, -1, 0).getType().isSolid()) {
                l.setDirection(ahead.clone().multiply(-1));
                return l;
            }
        }
        return p.getLocation();
    }

    private String name() {
        return phaseTwo ? "Elijah" : "xX_ELIJ4H_Xx";
    }

    /** Shows a message in game and, if DiscordSRV is running, in Discord too. */
    private void announce(Component message) {
        Bukkit.broadcast(message);
        if (plugin.getConfig().getBoolean("discord-relay", true)
                && Bukkit.getPluginManager().isPluginEnabled("DiscordSRV")) {
            String plain = PlainTextComponentSerializer.plainText().serialize(message)
                .replace("_", "\\_").replace("@", "");
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "discordsrv broadcast " + plain);
        }
    }

    private void chat(String text) {
        announce(Component.text("<" + name() + "> " + text));
    }

    private void say(String key) {
        List<String> options = plugin.getConfig().getStringList("lines." + key);
        if (!options.isEmpty()) line(key, ThreadLocalRandom.current().nextInt(options.size()));
    }

    private void line(String key, int index) {
        List<String> options = plugin.getConfig().getStringList("lines." + key);
        if (index >= options.size()) return;
        Player p = Bukkit.getPlayer(targetId);
        chat(options.get(index).replace("{player}", p == null ? "they" : p.getName()));
    }

    private boolean bothers() {
        return ThreadLocalRandom.current().nextDouble() < plugin.getConfig().getDouble("taunts.chance", 0.4);
    }

    private int gap() {
        return plugin.getConfig().getInt("taunts.cooldown-seconds", 60) * 20;
    }

    /** A sound at the fighter, heard by anyone near. */
    void voice(String id) {
        boss.getWorld().playSound(boss.getLocation(), "elijah:" + id, SoundCategory.HOSTILE, 2f, 1f);
    }

    /** Keeps the right theme playing for everyone near the fight. */
    private void music(Player target) {
        String want = state == State.INTRO ? null
            : hard ? (doom >= 0 ? "hard_three" : phaseTwo ? "hard_two" : "hard_one")
            : phaseTwo ? "phase_two" : "phase_one";
        if (want == null) return;
        boolean changed = track == null || !track.startsWith(want);
        if (changed || --trackLeft <= 0) {
            stopMusic();
            // Normal phase two opens with its longer intro version the first time.
            track = changed && want.equals("phase_two") ? "phase_two_intro" : want;
            trackLeft = Sounds.ticks(track);
        }
        Set<Player> near = new HashSet<>(nearby(48));
        if (target != null) near.add(target);
        for (Player p : near) {
            if (listeners.add(p.getUniqueId())) {
                p.stopSound(SoundCategory.MUSIC);
                p.playSound(p, "elijah:" + track, SoundCategory.MUSIC, 1f, 1f);
            }
        }
    }

    private void stopMusic() {
        if (track != null) {
            for (UUID id : listeners) {
                Player p = Bukkit.getPlayer(id);
                if (p != null) p.stopSound("elijah:" + track, SoundCategory.MUSIC);
            }
        }
        listeners.clear();
    }

    /** He does not lose his target: pearl after them, across worlds too. */
    private void follow(Player target) {
        if (--tpCooldown > 0) return;
        if (target.getWorld().equals(boss.getWorld())
                && target.getLocation().distanceSquared(boss.getLocation()) <= 32 * 32) return;
        tpCooldown = 60;
        clearBlocks();
        marks.clear();
        if (state == State.INTRO) {
            armor("DIAMOND");
            resume();
        }
        boss.teleport(spawnSpot(target));
        sync();
        boss.getWorld().playSound(boss.getLocation(), Sound.ENTITY_ENDER_PEARL_THROW, 1.5f, 1f);
        boss.getWorld().spawnParticle(Particle.PORTAL, boss.getLocation().add(0, 1, 0), 30, 0.4, 0.8, 0.4, 0.2);
    }

    void onEat(Player p) {
        if (!p.getUniqueId().equals(targetId) || state != State.SWORD || eatCooldown > 0) return;
        eatCooldown = gap();
        if (bothers()) say("eating");
    }

    /** A free block next to him with ground under it. */
    private Block freeBeside(Block taken) {
        Block at = boss.getLocation().getBlock();
        for (int[] o : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {-1, -1}}) {
            Block b = at.getRelative(o[0], 0, o[1]);
            if (b.getType().isAir() && b.getRelative(0, -1, 0).getType().isSolid() && !b.equals(taken)) return b;
        }
        return null;
    }

    private void lid(Block b, boolean open) {
        if (b != null && b.getState() instanceof Lidded l) {
            if (open) l.open(); else l.close();
        }
    }

    private void tickIntro() {
        switch (timer) {
            case 10 -> say("ready");
            case 25 -> {
                enderChest = freeBeside(null);
                if (enderChest != null) {
                    hold(Material.ENDER_CHEST);
                    plugin.place(enderChest, Material.ENDER_CHEST);
                    body.swingMainHand();
                }
            }
            case 40 -> { lid(enderChest, true); hold(Material.AIR); }
            case 60 -> hold(Material.BLACK_SHULKER_BOX);
            case 72 -> {
                shulker = freeBeside(enderChest);
                if (shulker != null) {
                    plugin.place(shulker, Material.BLACK_SHULKER_BOX);
                    body.swingMainHand();
                }
                hold(Material.AIR);
            }
            case 85 -> lid(shulker, true);
            case 100 -> {
                armor("DIAMOND");
                boss.getWorld().playSound(boss.getLocation(), Sound.ITEM_ARMOR_EQUIP_DIAMOND, 1f, 1f);
            }
            case 112 -> hold(Material.DIAMOND_SWORD);
            case 122 -> lid(shulker, false);
            case 132 -> clearBlocks();
            case 150 -> { say("start"); voice("spot"); resume(); }
        }
    }

    private void clearBlocks() {
        lid(enderChest, false);
        if (shulker != null) plugin.unplace(shulker);
        if (enderChest != null) plugin.unplace(enderChest);
        shulker = null;
        enderChest = null;
    }

    /** Keeps the visible body on top of the invisible fighter. */
    private void sync() {
        body.teleport(boss.getLocation());
    }

    private void toss(Color color) {
        ItemStack potion = new ItemStack(Material.SPLASH_POTION);
        PotionMeta meta = (PotionMeta) potion.getItemMeta();
        meta.setColor(color);
        potion.setItemMeta(meta);
        body.getEquipment().setItemInMainHand(potion);
        body.swingMainHand();
        boss.getWorld().spawn(boss.getLocation().add(0, 1.4, 0), SplashPotion.class, p -> {
            p.setItem(potion);
            p.setVelocity(new Vector(0, -0.4, 0));
        });
    }

    private void tickStab() {
        switch (timer) {
            case 8 -> line("totem", 0);
            case 30 -> line("totem", 1);
            case 52 -> { line("totem", 2); hold(Material.TOTEM_OF_UNDYING); }
            case 80 -> line("totem", 3);
            case 90 -> {
                // Totem pop: particles and sound only.
                boss.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, boss.getLocation().add(0, 1, 0), 60, 0.4, 0.8, 0.4, 0.3);
                becomePhaseTwo(1.0); // plays the totem sound
                announce(Component.text("[Server: Made Elijah a server operator]", NamedTextColor.GRAY, TextDecoration.ITALIC));
                armor("NETHERITE");
                hold(Material.NETHERITE_SWORD);
            }
            case 110 -> resume();
        }
    }

    private void tickPotting() {
        if (timer == 8) toss(Color.fromRGB(0x93, 0x24, 0x23)); // strength
        if (timer == 24) toss(Color.fromRGB(0x33, 0xEB, 0xFF)); // speed
        if (timer >= 40) {
            buff();
            doom = 1800;
            say("potting");
            resume();
        }
    }

    private void buff() {
        boss.addPotionEffect(new PotionEffect(PotionEffectType.STRENGTH, PotionEffect.INFINITE_DURATION, 0, false, false));
        boss.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, PotionEffect.INFINITE_DURATION, 0, false, false));
    }

    private void console(String text) {
        Component line = Component.text("[" + name() + ": " + text + "]", NamedTextColor.GRAY, TextDecoration.ITALIC);
        for (Player p : boss.getWorld().getPlayers()) {
            if (p.getLocation().distanceSquared(boss.getLocation()) < 96 * 96) p.sendMessage(line);
        }
    }

    private <T extends Entity> T prop(Location at, Class<T> type, java.util.function.Consumer<T> setup) {
        T e = at.getWorld().spawn(at, type, x -> {
            plugin.props.add(x.getUniqueId());
            x.setPersistent(false);
            x.setGravity(false);
            x.setInvulnerable(true);
            setup.accept(x);
        });
        fakes.add(e);
        return e;
    }

    private void tickBlast() {
        Location c = boss.getLocation();
        int x = c.getBlockX(), y = c.getBlockY(), z = c.getBlockZ();
        if (timer == 1) {
            line("blast", 0);
            console("/fill " + (x - 30) + " " + (y - 30) + " " + (z - 30) + " " + (x + 30) + " " + (y + 30) + " " + (z + 30) + " minecraft:tnt");
        }
        if (timer == 10) {
            console("Successfully filled 226981 block(s)");
            for (int ring = 6; ring <= 30; ring += 8) {
                for (int i = 0; i < 16; i++) {
                    double a = Math.PI * 2 * i / 16;
                    prop(c.clone().add(Math.cos(a) * ring, 2 + ring % 5, Math.sin(a) * ring), FallingBlock.class, f -> {
                        f.setBlockData(Material.TNT.createBlockData());
                        f.setDropItem(false);
                        f.setCancelDrop(true);
                    });
                }
            }
        }
        if (timer >= 20 && timer <= 34 && timer % 2 == 0) {
            double a = timer;
            prop(c.clone().add(Math.cos(a) * 4, 3, Math.sin(a) * 4), org.bukkit.entity.minecart.ExplosiveMinecart.class, m -> {});
            console("Summoned new Minecart with TNT");
        }
        if (timer == 20) line("blast", 1);
        if (timer == 40) line("blast", 2);
        ring(c, 30);
        if (timer < 60) return;
        c.getWorld().spawnParticle(Particle.EXPLOSION, c.clone().add(0, 1, 0), 60, 8, 3, 8);
        c.getWorld().playSound(c, Sound.ENTITY_GENERIC_EXPLODE, 8f, 0.6f);
        if (plugin.getConfig().getBoolean("blast-kills", true)) {
            for (Player p : nearby(30)) p.damage(100000); // no attacker, so a shield cannot block it
        }
        announce(Component.text("Elijah left the game", NamedTextColor.YELLOW));
        remove();
    }

    void dismiss() {
        say(hard ? "dismissed_hard" : "dismissed");
        leave();
    }

    private void leave() {
        announce(Component.text(name() + " left the game", NamedTextColor.YELLOW));
        remove();
    }

    private static ItemStack item(Material m, Enchantment ench, int level) {
        ItemStack s = new ItemStack(m);
        s.addUnsafeEnchantment(ench, level);
        return s;
    }

    private void armor(String tier) {
        EntityEquipment eq = body.getEquipment();
        eq.setHelmet(item(Material.valueOf(tier + "_HELMET"), Enchantment.PROTECTION, 2));
        eq.setChestplate(item(Material.valueOf(tier + "_CHESTPLATE"), Enchantment.PROTECTION, 2));
        eq.setLeggings(item(Material.valueOf(tier + "_LEGGINGS"), Enchantment.PROTECTION, 2));
        eq.setBoots(item(Material.valueOf(tier + "_BOOTS"), Enchantment.PROTECTION, 2));
        boss.getAttribute(Attribute.ARMOR).setBaseValue(20);
        boss.getAttribute(Attribute.ARMOR_TOUGHNESS).setBaseValue(tier.equals("NETHERITE") ? 12 : 8);
    }

    void hold(Material m) {
        body.getEquipment().setItemInMainHand(new ItemStack(m));
    }

    private float mult() {
        return (float) plugin.getConfig().getDouble("damage-multiplier", 1.0);
    }

    static boolean fair(Player p) {
        return !p.isDead() && (p.getGameMode() == GameMode.SURVIVAL || p.getGameMode() == GameMode.ADVENTURE);
    }

    private List<Player> nearby(double range) {
        return boss.getWorld().getPlayers().stream()
            .filter(p -> fair(p) && p.getLocation().distanceSquared(boss.getLocation()) <= range * range).toList();
    }

    void remove() {
        cleanup();
        boss.remove();
    }

    /** Everything except the fighter itself, which is left alone while it is dying. */
    private void cleanup() {
        stopMusic();
        moves.cleanup();
        if (mark != null) mark.remove();
        if (water != null) plugin.unplace(water);
        water = null;
        clearBlocks();
        fakes.forEach(e -> { plugin.props.remove(e.getUniqueId()); e.remove(); });
        fakes.clear();
        hud.clear();
        body.remove();
    }

    /** Returns false when the fight is over. */
    boolean tick() {
        if (!boss.isValid() || boss.isDead() || !body.isValid()) { remove(); return false; }
        Player target = Bukkit.getPlayer(targetId);
        if (target != null && target.isDead() && state != State.BLAST) { say("win"); leave(); return false; }
        boolean here = target != null && fair(target);
        if (here) {
            idle = 0;
            if (state != State.BLAST && state != State.STAB) follow(target);
        } else if (state != State.BLAST && ++idle > 200) {
            say("fled");
            leave();
            return false;
        }
        music(target);
        hud.update(nearby(48), name(), phaseTwo, boss.getHealth() / maxHealth(), moves.stock(), boss.getLocation(), boss.getTicksLived());
        boss.setFireTicks(0);
        body.setFireTicks(0);
        moves.tickRockets();
        tickWater();
        mark();
        outline();
        sync();
        timer++;
        eatCooldown--;
        runCooldown--;
        tickMarks();
        if (doom > 0 && state != State.BLAST) {
            if (--doom % 200 == 0 && doom > 0) {
                for (String l : plugin.getConfig().getStringList("lines.countdown")) chat(l.replace("{seconds}", String.valueOf(doom / 20)));
            }
            if (doom > 0 && doom <= 200 && doom % 20 == 0) voice("warning");
            if (doom == 0) { boss.setAI(false); marks.clear(); go(State.BLAST); }
        }
        // These run even if the target steps away.
        if (state == State.BLAST) {
            tickBlast();
            return boss.isValid();
        }
        if (!here || !target.getWorld().equals(boss.getWorld())) return true; // waiting to pearl across
        running = state == State.SWORD && target.getLocation().distanceSquared(boss.getLocation()) > 16 * 16 ? running + 1 : 0;
        if (running > 60 && runCooldown <= 0) {
            runCooldown = gap();
            if (bothers()) say("running");
        }

        switch (state) {
            case INTRO -> tickIntro();
            case STAB -> tickStab();
            case POTTING -> tickPotting();
            case BLAST -> { }
            case SWORD -> {
                if (hard && phaseTwo && doom < 0 && boss.getHealth() <= boss.getAttribute(Attribute.MAX_HEALTH).getValue() * 0.3) {
                    boss.setAI(false);
                    go(State.POTTING);
                    break;
                }
                if (apples > 0 && boss.getHealth() < boss.getAttribute(Attribute.MAX_HEALTH).getValue() * 0.4) {
                    apples--;
                    hold(Material.GOLDEN_APPLE);
                    boss.setAI(false);
                    go(State.EATING);
                } else if (!moves.busy() && (timer >= (phaseTwo ? 180 : 280) || hits >= (phaseTwo ? 4 : 5))) {
                    stun = ThreadLocalRandom.current().nextFloat() < (target.isBlocking() ? 0.7f : phaseTwo ? 0.6f : 0.35f);
                    burst = stun && ThreadLocalRandom.current().nextFloat() < 0.1f;
                    slamsLeft = burst ? 3 : 1;
                    windup();
                } else {
                    moves.tick(target);
                }
            }
            case WINDUP -> {
                if (stun) ring(boss.getLocation(), 3.0);
                if (timer >= (stun ? 30 : 11)) {
                    boss.setVelocity(new Vector(0, stun ? 1.5 : 1.1, 0));
                    boss.getWorld().playSound(boss.getLocation(), Sound.ENTITY_WIND_CHARGE_WIND_BURST, 1.5f, 1f);
                    peakY = boss.getLocation().getY();
                    go(State.AIR);
                }
            }
            case AIR -> {
                peakY = Math.max(peakY, boss.getLocation().getY());
                Vector to = target.getLocation().toVector().subtract(boss.getLocation().toVector()).setY(0);
                if (to.lengthSquared() > 0.04) {
                    Vector v = boss.getVelocity();
                    Vector flat = v.clone().setY(0).add(to.normalize().multiply(0.09));
                    if (flat.length() > 0.7) flat.normalize().multiply(0.7);
                    boss.setVelocity(flat.setY(v.getY()));
                }
                if (water == null && timer > 5 && boss.getVelocity().getY() < -0.2
                        && peakY - boss.getLocation().getY() > 5
                        && boss.getWorld().getEnvironment() != org.bukkit.World.Environment.NETHER) {
                    clutch();
                }
                if (timer > 5 && (boss.isOnGround() || boss.isInWater() || timer > 100)) land();
            }
            case EATING -> {
                if (timer % 5 == 0) boss.getWorld().playSound(boss.getLocation(), Sound.ENTITY_GENERIC_EAT, 1f, 1f);
                if (timer >= 32) {
                    boss.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 100, 1, false, false));
                    boss.addPotionEffect(new PotionEffect(PotionEffectType.ABSORPTION, 2400, 0, false, false));
                    resume();
                }
            }
            case EXHAUSTED -> { if (timer >= 100) resume(); }
            case TRANSFORM -> {
                boss.getWorld().spawnParticle(Particle.SCULK_SOUL, boss.getLocation().add(0, 1, 0), 3, 0.4, 0.6, 0.4, 0.02);
                if (timer >= 110) {
                    voice("enraged_sfx");
                    voice("enrage");
                    armor("NETHERITE");
                    buff();
                    resume();
                }
            }
        }
        return true;
    }

    Material sword() {
        return phaseTwo ? Material.NETHERITE_SWORD : Material.DIAMOND_SWORD;
    }

    double maxHealth() {
        return boss.getAttribute(Attribute.MAX_HEALTH).getValue();
    }

    double hitMult() {
        return mult() * (hard ? (phaseTwo ? 1.15 : 1.05) : 1.0);
    }

    /** After an air shot he comes down with the mace. */
    void dive() {
        stun = false;
        slamsLeft = 1;
        hold(Material.MACE);
        peakY = boss.getLocation().getY();
        go(State.AIR);
    }

    /** Java only: red before a stun slam, orange when burnt out, teal in phase two. */
    private void outline() {
        NamedTextColor color = moves.warning() || (stun && (state == State.WINDUP || state == State.AIR)) ? NamedTextColor.RED
            : state == State.EXHAUSTED ? NamedTextColor.GOLD
            : phaseTwo ? NamedTextColor.DARK_AQUA : null;
        body.setGlowing(color != null);
        if (color == null) return;
        Scoreboard board = Bukkit.getScoreboardManager().getMainScoreboard();
        String id = "elijah_" + color;
        Team team = board.getTeam(id);
        if (team == null) {
            team = board.registerNewTeam(id);
            team.color(color);
        }
        if (!team.hasEntity(body)) team.addEntity(body);
    }

    private ItemDisplay mark;

    /** The mod's turning target under a stun slam (Java only; everyone still gets the red ring). */
    private void mark() {
        if (!stun || (state != State.WINDUP && state != State.AIR)) {
            if (mark != null) mark.remove();
            mark = null;
            return;
        }
        Location at = boss.getLocation();
        for (int i = 0; i < 30 && at.getBlock().getRelative(0, -1, 0).isPassable(); i++) at.subtract(0, 1, 0);
        at.setY(Math.floor(at.getY()) + 0.05);
        at.setYaw(0);
        at.setPitch(0);
        if (mark == null || !mark.isValid()) {
            ItemStack stack = new ItemStack(Material.PAPER);
            ItemMeta meta = stack.getItemMeta();
            meta.setItemModel(new NamespacedKey("elijah", "stun_mark"));
            stack.setItemMeta(meta);
            mark = at.getWorld().spawn(at, ItemDisplay.class, m -> {
                m.setPersistent(false);
                m.setItemStack(stack);
                m.setBrightness(new Display.Brightness(15, 15));
                m.setTeleportDuration(1);
            });
        }
        mark.teleport(at);
        mark.setTransformation(new Transformation(new Vector3f(),
            new Quaternionf().rotateY(boss.getTicksLived() * 0.08f), new Vector3f(6, 1, 6), new Quaternionf()));
    }

    private void go(State next) {
        if (next != State.SWORD && next != State.AIR) moves.reset();
        state = next;
        timer = 0;
    }

    private void resume() {
        boss.setAI(true);
        hold(phaseTwo ? Material.NETHERITE_SWORD : Material.DIAMOND_SWORD);
        hits = 0;
        go(State.SWORD);
    }

    private void windup() {
        moves.reset();
        hold(Material.MACE);
        voice(stun ? "stun" : "wind");
        if (stun) voice("warning");
        go(State.WINDUP);
    }

    private Block water;
    private int waterTicks;

    private void clutch() {
        Block b = boss.getLocation().getBlock();
        for (int i = 0; i < 3; i++, b = b.getRelative(0, -1, 0)) {
            if (b.getType().isAir() && b.getRelative(0, -1, 0).getType().isSolid()) {
                water = b;
                waterTicks = 12;
                hold(Material.WATER_BUCKET);
                plugin.place(b, Material.WATER);
                b.getWorld().playSound(b.getLocation(), Sound.ITEM_BUCKET_EMPTY, 1f, 1f);
                return;
            }
        }
    }

    private void tickWater() {
        if (water == null || --waterTicks > 0) return;
        water.getWorld().playSound(water.getLocation(), Sound.ITEM_BUCKET_FILL, 1f, 1f);
        plugin.unplace(water);
        water = null;
        if (state == State.SWORD && !moves.busy()) hold(sword());
    }

    private void land() {
        double fall = Math.max(0, peakY - boss.getLocation().getY());
        float damage = (float) Math.min(4.0 + fall * 1.6, stun ? 9.0 : 7.0) * mult();
        double radius = stun ? 3.0 : 2.2;
        boolean connected = false;
        for (Player p : nearby(radius)) {
            if (!stun && !boss.hasLineOfSight(p)) continue;
            if (!stun && p.isBlocking()) {
                p.getWorld().playSound(p.getLocation(), Sound.ITEM_SHIELD_BLOCK, 1f, 1f);
                continue;
            }
            if (stun && p.isBlocking()) {
                p.clearActiveItem();
                p.setCooldown(Material.SHIELD, 100);
            }
            strike(p, damage * 0.8, 0.38);
            connected = true;
            Vector push = p.getLocation().toVector().subtract(boss.getLocation().toVector()).setY(0);
            if (push.lengthSquared() > 0.01) p.setVelocity(push.normalize().multiply(1.1).setY(0.4));
        }
        boss.getWorld().playSound(boss.getLocation(), fall > 5 ? Sound.ITEM_MACE_SMASH_GROUND_HEAVY : Sound.ITEM_MACE_SMASH_GROUND, 1.5f, 1f);
        boss.getWorld().spawnParticle(Particle.EXPLOSION, boss.getLocation(), 3, 1, 0.1, 1);
        if (connected) voice("smash");
        if (--slamsLeft > 0) {
            windup();
        } else if (burst) {
            burst = false;
            boss.setAI(false);
            voice("burnout");
            go(State.EXHAUSTED); // burnt out: takes extra damage
        } else {
            resume();
        }
    }

    private void barrage(Player target) {
        barrageIn = phaseTwo ? 360 : 500;
        boss.getWorld().playSound(boss.getLocation(), Sound.ENTITY_FIREWORK_ROCKET_LAUNCH, 2f, 1.2f);
        ThreadLocalRandom r = ThreadLocalRandom.current();
        for (int i = 0; i < 5; i++) {
            double angle = r.nextDouble(Math.PI * 2), dist = i == 0 ? 0 : r.nextDouble(4, 10);
            Location at = target.getLocation().add(Math.cos(angle) * dist, 0, Math.sin(angle) * dist);
            marks.add(new Mark(at, i == 0 ? target : null, 44 + i * 6));
        }
    }

    private void tickMarks() {
        for (Iterator<Mark> it = marks.iterator(); it.hasNext(); ) {
            Mark m = it.next();
            m.left--;
            if (m.follow != null && m.left > 14 && m.follow.getWorld().equals(boss.getWorld())) m.at = m.follow.getLocation();
            if (m.left % 4 == 0) ring(m.at, 3.5);
            if (m.left > 0) continue;
            it.remove();
            World w = m.at.getWorld();
            w.playSound(m.at, Sound.ENTITY_FIREWORK_ROCKET_BLAST, 2f, 0.8f);
            w.spawnParticle(Particle.SCULK_SOUL, m.at.clone().add(0, 0.5, 0), 30, 1, 0.5, 1, 0.1);
            for (Player p : nearby(64)) {
                if (p.getLocation().distanceSquared(m.at) > 3.5 * 3.5) continue;
                p.damage(14.0 * mult()); // no attacker, so a shield cannot block it
                p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 30, 1));
            }
        }
    }

    private static void ring(Location c, double radius) {
        Particle.DustOptions red = new Particle.DustOptions(Color.RED, 1.2f);
        for (int i = 0; i < 24; i++) {
            double a = Math.PI * 2 * i / 24;
            c.getWorld().spawnParticle(Particle.DUST, c.clone().add(Math.cos(a) * radius, 0.15, Math.sin(a) * radius), 1, red);
        }
    }

    private double intended, pierce;
    private final Map<UUID, Integer> lastHit = new HashMap<>();

    /** At least 16 ticks between any two of his hits on a player, so nothing can stack. */
    boolean canHit(Player p) {
        int now = Bukkit.getCurrentTick();
        if (now - lastHit.getOrDefault(p.getUniqueId(), -100) < 16) return false;
        lastHit.put(p.getUniqueId(), now);
        return true;
    }

    /** A hit for a set amount on any difficulty, ignoring part of the armor like Breach. */
    void strike(Player p, double damage, double ignore) {
        if (!canHit(p)) return;
        intended = damage;
        pierce = ignore;
        p.damage(damage, boss);
        intended = 0;
    }

    @SuppressWarnings("deprecation")
    void onAttack(EntityDamageByEntityEvent e) {
        if (intended <= 0) return;
        e.setDamage(intended);
        if (pierce > 0 && e.isApplicable(EntityDamageEvent.DamageModifier.ARMOR)) {
            double armor = e.getDamage(EntityDamageEvent.DamageModifier.ARMOR); // negative
            double after = e.getDamage(EntityDamageEvent.DamageModifier.BASE) + armor;
            if (e.isApplicable(EntityDamageEvent.DamageModifier.BLOCKING)) {
                after += e.getDamage(EntityDamageEvent.DamageModifier.BLOCKING);
            }
            if (after <= 0) return;
            // Resistance and Protection were worked out before piercing, so scale them to match.
            double factor = (after - armor * pierce) / after;
            e.setDamage(EntityDamageEvent.DamageModifier.ARMOR, armor * (1 - pierce));
            for (EntityDamageEvent.DamageModifier later : new EntityDamageEvent.DamageModifier[] {
                    EntityDamageEvent.DamageModifier.RESISTANCE, EntityDamageEvent.DamageModifier.MAGIC}) {
                if (e.isApplicable(later)) e.setDamage(later, e.getDamage(later) * factor);
            }
        }
    }

    void onHurt(EntityDamageEvent e) {
        if (e.getCause() == EntityDamageEvent.DamageCause.KILL || e.getCause() == EntityDamageEvent.DamageCause.VOID) return;
        if (e.getCause() == EntityDamageEvent.DamageCause.FALL || state == State.TRANSFORM
                || state == State.STAB || state == State.POTTING || state == State.BLAST) {
            e.setCancelled(true);
            return;
        }
        if (state == State.INTRO) {
            // Hitting him while he kits up cuts the intro short.
            e.setCancelled(true);
            say("interrupted");
            clearBlocks();
            armor("DIAMOND");
            resume();
            return;
        }
        if (state == State.SWORD && e instanceof EntityDamageByEntityEvent by && by.getDamager() instanceof Player attacker
                && moves.blocks(attacker, e.getDamage())) {
            e.setCancelled(true);
            return;
        }
        moves.hurt();
        // 0.68 stands in for the Protection II on the visible armor.
        e.setDamage(e.getDamage() * (hard ? 0.65 : 0.8) * 0.68 * (state == State.EXHAUSTED ? 1.75 : 1.0));
        body.playHurtAnimation(0);
        double left = boss.getHealth() + boss.getAbsorptionAmount() - e.getFinalDamage();
        if (!phaseTwo && hard && left <= boss.getAttribute(Attribute.MAX_HEALTH).getValue() * 0.45) {
            e.setCancelled(true);
            stun = false;
            burst = false;
            marks.clear();
            boss.setAI(false);
            hold(Material.DIAMOND_SWORD);
            go(State.STAB);
        } else if (!phaseTwo && left <= 0) {
            e.setCancelled(true);
            stun = false;
            burst = false;
            marks.clear();
            boss.setAI(false);
            becomePhaseTwo(0.7);
            hold(Material.ENCHANTED_GOLDEN_APPLE);
            go(State.TRANSFORM);
        }
    }

    private void becomePhaseTwo(double healthFraction) {
        phaseTwo = true;
        boss.clearActivePotionEffects();
        boss.setHealth(boss.getAttribute(Attribute.MAX_HEALTH).getValue() * healthFraction);
        boss.customName(Component.text("Elijah"));
        body.customName(Component.text("Elijah"));
        boss.getWorld().playSound(boss.getLocation(), Sound.ITEM_TOTEM_USE, 2f, 0.8f);
    }

    void onDeath(EntityDeathEvent e) {
        e.getDrops().clear();
        say("lost");
        voice("death");
        if (phaseTwo) voice("death_voice");
        announce(Component.text(name() + " left the game", NamedTextColor.YELLOW));
        if (plugin.getConfig().getBoolean("drop-loot", true) && boss.getKiller() != null) {
            e.getDrops().add(worn(Material.MACE, null));
            if (phaseTwo) {
                e.getDrops().add(worn(Material.NETHERITE_SWORD, "Eli's Sword"));
                for (ItemStack piece : body.getEquipment().getArmorContents()) {
                    if (piece != null && !piece.getType().isAir() && ThreadLocalRandom.current().nextFloat() < 0.85f) {
                        e.getDrops().add(worn(piece.getType(), null));
                    }
                }
            }
        }
        cleanup();
    }

    private static ItemStack worn(Material m, String name) {
        ItemStack s = new ItemStack(m);
        ItemMeta meta = s.getItemMeta();
        if (name != null) meta.displayName(Component.text(name));
        if (meta instanceof Damageable d) d.setDamage(m.getMaxDurability() / 2);
        s.setItemMeta(meta);
        return s;
    }
}
