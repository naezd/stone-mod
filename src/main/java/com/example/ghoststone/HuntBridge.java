package com.example.ghoststone;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Reads the Christmas hunt gifts that the CobbleMoon mod keeps in memory.
 * Uses reflection so Ghost Stone still works when that mod is not installed.
 */
public final class HuntBridge {
    public record Gift(double x, double y, double z, String tier) {}

    private static boolean resolved = false;
    private static boolean available = false;
    private static Field treasuresField;
    private static Method mx, my, mz, mTier, tierOf;

    private HuntBridge() {}

    private static synchronized void resolve() {
        if (resolved) return;
        resolved = true;
        try {
            Class<?> hunt = Class.forName("fr.cobblemoon.mod.client.christmas.ChristmasHuntClient");
            treasuresField = hunt.getDeclaredField("treasures");
            treasuresField.setAccessible(true);

            Class<?> treasure = Class.forName("fr.cobblemoon.mod.common.packet.server.ChristmasHuntPayload$Treasure");
            mx = treasure.getMethod("x");
            my = treasure.getMethod("y");
            mz = treasure.getMethod("z");
            mTier = treasure.getMethod("tier");
            mx.setAccessible(true);
            my.setAccessible(true);
            mz.setAccessible(true);
            mTier.setAccessible(true);

            try {
                Class<?> tier = Class.forName("fr.cobblemoon.mod.common.item.ChristmasBoxItem$Tier");
                tierOf = tier.getMethod("of", int.class);
                tierOf.setAccessible(true);
            } catch (Throwable ignored) {
                tierOf = null; // fall back to tier number
            }
            available = true;
        } catch (Throwable t) {
            available = false;
        }
    }

    public static boolean available() {
        resolve();
        return available;
    }

    private static String tierName(int tier) {
        if (tierOf != null) {
            try {
                Object t = tierOf.invoke(null, tier);
                if (t instanceof Enum<?> e) return e.name().toLowerCase(Locale.ROOT);
            } catch (Throwable ignored) {
                // use fallback
            }
        }
        return switch (tier) {
            case 0 -> "common";
            case 1 -> "rare";
            default -> "legendary";
        };
    }

    /** Gifts the server has told this client about right now (empty if the mod isn't there). */
    public static List<Gift> read() {
        resolve();
        if (!available) return List.of();
        try {
            Object value = treasuresField.get(null);
            if (!(value instanceof List<?> list) || list.isEmpty()) return List.of();
            List<Object> copy = new ArrayList<>(list);
            List<Gift> out = new ArrayList<>(copy.size());
            for (Object o : copy) {
                if (o == null) continue;
                out.add(new Gift(
                        ((Number) mx.invoke(o)).doubleValue(),
                        ((Number) my.invoke(o)).doubleValue(),
                        ((Number) mz.invoke(o)).doubleValue(),
                        tierName(((Number) mTier.invoke(o)).intValue())));
            }
            return out;
        } catch (Throwable t) {
            return List.of(); // list changed while reading, or the mod was updated
        }
    }
}
