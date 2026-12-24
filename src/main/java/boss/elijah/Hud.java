package boss.elijah;

import java.util.*;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.ShadowColor;
import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** The mod's boss bar and the stocked-rocket stars. Bedrock players get a plain bar and particles. */
final class Hud {
    // The pack makes the pink vanilla bar invisible, so only the art shows.
    private final BossBar art = BossBar.bossBar(Component.empty(), 1f, BossBar.Color.PINK, BossBar.Overlay.PROGRESS);
    private final BossBar plain = BossBar.bossBar(Component.empty(), 1f, BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);
    private final Set<Player> viewers = new HashSet<>();
    private final List<ItemDisplay> stars = new ArrayList<>();

    private static boolean bedrock(Player p) {
        return p.getUniqueId().getMostSignificantBits() == 0; // Floodgate player IDs
    }

    void update(Collection<Player> near, String name, boolean phaseTwo, double health, int stock, Location boss, int tick) {
        float fraction = (float) Math.max(0, Math.min(1, health));
        String frame = String.valueOf((char) (0xE000 + (int) Math.ceil(fraction * 50)));
        art.name(Component.text(frame).font(Key.key("elijah", "bar")).shadowColor(ShadowColor.none()));
        plain.name(Component.text(name + (stock > 0 ? "  " + "\u2726".repeat(stock) : "")));
        plain.progress(fraction);
        plain.color(phaseTwo ? BossBar.Color.PURPLE : BossBar.Color.BLUE);
        for (Player p : new ArrayList<>(viewers)) {
            if (!near.contains(p)) {
                p.hideBossBar(bedrock(p) ? plain : art);
                viewers.remove(p);
            }
        }
        for (Player p : near) {
            if (viewers.add(p)) p.showBossBar(bedrock(p) ? plain : art);
        }
        stars(near, stock, boss, tick);
    }

    private void stars(Collection<Player> near, int stock, Location boss, int tick) {
        while (stars.size() > stock) stars.remove(stars.size() - 1).remove();
        for (int i = 0; i < stock; i++) {
            double angle = tick * 0.09 + i * Math.PI * 2 / stock;
            Location at = boss.clone().add(Math.cos(angle) * 0.6, 2.4 + Math.sin(tick * 0.12 + i) * 0.06, Math.sin(angle) * 0.6);
            at.setYaw(0);
            at.setPitch(0);
            if (i >= stars.size() || !stars.get(i).isValid()) {
                ItemStack stack = new ItemStack(Material.PAPER);
                ItemMeta meta = stack.getItemMeta();
                meta.setItemModel(new NamespacedKey("elijah", "stock_star"));
                stack.setItemMeta(meta);
                ItemDisplay star = at.getWorld().spawn(at, ItemDisplay.class, d -> {
                    d.setPersistent(false);
                    d.setItemStack(stack);
                    d.setBillboard(Display.Billboard.CENTER);
                    d.setBrightness(new Display.Brightness(15, 15));
                    d.setTeleportDuration(1);
                    d.setTransformation(new Transformation(new Vector3f(), new Quaternionf(),
                        new Vector3f(0.35f, 0.35f, 0.35f), new Quaternionf()));
                });
                if (i < stars.size()) stars.set(i, star); else stars.add(star);
            }
            stars.get(i).teleport(at);
            if (tick % 3 == 0) {
                for (Player p : near) {
                    if (bedrock(p)) p.spawnParticle(Particle.END_ROD, at, 1, 0, 0, 0, 0);
                }
            }
        }
    }

    void clear() {
        for (Player p : viewers) {
            p.hideBossBar(art);
            p.hideBossBar(plain);
        }
        viewers.clear();
        stars.forEach(Entity::remove);
        stars.clear();
    }
}
