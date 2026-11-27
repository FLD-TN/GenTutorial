package com.dex.gentutorial;

import com.dex.gencore.GenCorePlugin;
import com.dex.gencore.config.MapArea;
import com.dex.gencore.util.BlockPos;
import com.dex.gencore.util.CubePos;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;

import java.util.concurrent.ThreadLocalRandom;

/**
 * A free cube for a new player (owner 27/11/2026): no owner, claimable by GenCore's rules, empty inside, a floor under
 * its middle and at least one open side (never shut a player in). Random picks, a few per tick (main thread).
 */
final class CubeFinder {

    /** A cube found and the y its core goes at (the floor of its middle). */
    record Found(CubePos cube, int floorY) {
    }

    private CubeFinder() {
    }

    static Found tryOne() {
        GenCorePlugin core = GenCorePlugin.instance();
        if (core == null) return null;
        String worldName = core.settings().baseWorld();
        World w = Bukkit.getWorld(worldName);
        if (w == null) return null;
        MapArea m = core.map();
        ThreadLocalRandom r = ThreadLocalRandom.current();
        int x = r.nextInt(Math.min(m.minX(), m.maxX()), Math.max(m.minX(), m.maxX()) + 1);
        int z = r.nextInt(Math.min(m.minZ(), m.maxZ()), Math.max(m.minZ(), m.maxZ()) + 1);
        int minY = Math.max(w.getMinHeight(), m.minY());
        int maxY = Math.min(w.getMaxHeight() - 1, m.maxY());
        if (maxY <= minY) return null;
        int y = r.nextInt(minY, maxY + 1);
        CubePos c = new BlockPos(worldName, x, y, z).cube();
        return check(core, w, c);
    }

    static Found check(GenCorePlugin core, World w, CubePos c) {
        try {
            if (core.cubes().claim(c) != null) return null;
            if (core.rules().cubeNearSpawn(c) || core.rules().cubeNearArea(c) != null || !core.rules().cubeInsideMap(c)) {
                return null;
            }
            if (!w.isChunkGenerated(c.minX() >> 4, c.minZ() >> 4)) return null;
            int x0 = c.minX() + 8;
            int z0 = c.minZ() + 8;
            int floorY;
            if (w.getType(x0, c.minY(), z0).isSolid()) floorY = c.minY() + 1;
            else if (w.getType(x0, c.minY() - 1, z0).isSolid()) floorY = c.minY();
            else return null;
            // empty inside (the shell may stay)
            for (int yy = floorY; yy <= c.minY() + 14; yy++) {
                for (int xx = c.minX() + 1; xx <= c.minX() + 14; xx++) {
                    for (int zz = c.minZ() + 1; zz <= c.minZ() + 14; zz++) {
                        if (!w.getType(xx, yy, zz).isAir()) return null;
                    }
                }
            }
            if (!openSide(w, c, floorY)) return null;
            if (core.cubeService().hasUnbreakable(c)) return null;
            return new Found(c, floorY);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** A 1x2 hole in one side wall at floor height (no shell = open everywhere). */
    private static boolean openSide(World w, CubePos c, int floorY) {
        for (int t = 1; t <= 14; t++) {
            int[][] spots = {{c.minX(), c.minZ() + t}, {c.minX() + 15, c.minZ() + t}, {c.minX() + t, c.minZ()},
                    {c.minX() + t, c.minZ() + 15}};
            for (int[] s : spots) {
                Material a = w.getType(s[0], floorY, s[1]);
                Material b = w.getType(s[0], floorY + 1, s[1]);
                if (a.isAir() && b.isAir()) return true;
            }
        }
        return false;
    }
}
