package com.ridepool.fare;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Splits a fare by seats, in integer paise (never floating point money).
 *
 * <p>Each rider gets {@code floor(total * seats / totalSeats)}. The few paise left over go one at
 * a time to riders in a fixed order (largest fractional part first, then by join order), so the
 * shares always add up to the total exactly and the same input always gives the same split.
 * Example: Rs 100.00 over 3 one-seat riders gives 33.34, 33.33, 33.33.
 */
public final class FareSplitter {

    public record Rider(UUID userId, int seats) {}

    private FareSplitter() {}

    /** @param riders in join order (ties in the remainder go to earlier riders) */
    public static Map<UUID, Long> split(long totalPaise, List<Rider> riders) {
        if (totalPaise <= 0) throw new IllegalArgumentException("Fare must be positive");
        if (riders.isEmpty()) throw new IllegalArgumentException("No riders to split between");
        long totalSeats = riders.stream().mapToLong(Rider::seats).sum();
        if (riders.stream().anyMatch(r -> r.seats() < 1)) throw new IllegalArgumentException("Every rider needs a seat");

        record Part(int index, Rider rider, long base, long fraction) {}
        List<Part> parts = new ArrayList<>();
        long assigned = 0;
        for (int i = 0; i < riders.size(); i++) {
            Rider r = riders.get(i);
            long numerator = Math.multiplyExact(totalPaise, (long) r.seats());
            long base = numerator / totalSeats;
            parts.add(new Part(i, r, base, numerator % totalSeats));
            assigned += base;
        }

        long leftover = totalPaise - assigned;   // always < riders.size()
        List<Part> order = new ArrayList<>(parts);
        order.sort(Comparator.comparingLong(Part::fraction).reversed().thenComparingInt(Part::index));
        Map<UUID, Long> shares = new LinkedHashMap<>();
        parts.forEach(p -> shares.put(p.rider().userId(), p.base()));
        for (int i = 0; i < leftover; i++) {
            shares.merge(order.get(i).rider().userId(), 1L, Long::sum);
        }
        return shares;
    }
}
