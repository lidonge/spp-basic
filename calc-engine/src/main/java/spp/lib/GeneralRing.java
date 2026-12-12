package spp.lib;

import com.servpp.calc.RingList;
import java.util.Map;

/** Ordered or unordered participant sequence, with reusable storage for retired memberships. */
public final class GeneralRing<E> extends RingList<E> {
    private boolean reuse = true;

    public GeneralRing() { reuseSlots(true); }

    public static boolean reuseMemberships(Map<String, String> params) {
        for (String key : params.keySet()) {
            if (!"reuseSlots".equals(key) && !"layoutKeyIndex".equals(key)) throw new IllegalArgumentException("Unknown GeneralRing parameter " + key);
        }
        keyIndex(params);
        return flag(params, "reuseSlots");
    }

    public static boolean keyIndex(Map<String, String> params) {
        return flag(params, "layoutKeyIndex");
    }

    private static boolean flag(Map<String, String> params, String key) {
        return switch (params.getOrDefault(key, "true")) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("GeneralRing " + key + " must be true or false");
        };
    }

    @Override public void configure(Map<String, String> params) {
        reuse = reuseMemberships(params);
        reuseSlots(reuse);
    }

    @Override public GeneralRing<E> copy() {
        var result = new GeneralRing<E>();
        result.reuse = reuse;
        if (!reuse) result.reuseSlots(false);
        result.addAll(this);
        return result;
    }

}
