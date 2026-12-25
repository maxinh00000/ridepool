package com.ridepool.matching;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.OptionalDouble;

/**
 * Batch group formation (docs/DESIGN.md section 8.3).
 *
 * <p>Optimal grouping is a set-packing problem (NP-hard), so we use a greedy heuristic: process
 * trips in order of earliest departure; each unassigned trip seeds a group, which repeatedly
 * absorbs the remaining trip with the best join score until the cab is full or nothing fits.
 * Seeds that attract nobody stay unmatched and wait for the next run.
 */
public class GreedyGrouper {

    public record Result(List<List<TripCandidate>> groups, List<TripCandidate> unmatched) {}

    private final MatchScorer scorer;

    public GreedyGrouper(MatchScorer scorer) {
        this.scorer = scorer;
    }

    public Result group(List<TripCandidate> trips) {
        List<TripCandidate> pool = new ArrayList<>(trips);
        pool.sort(Comparator.comparing((TripCandidate t) -> t.window().earliest()).thenComparing(TripCandidate::id));

        List<List<TripCandidate>> groups = new ArrayList<>();
        List<TripCandidate> unmatched = new ArrayList<>();

        while (!pool.isEmpty()) {
            TripCandidate seed = pool.remove(0);
            List<TripCandidate> group = new ArrayList<>(List.of(seed));

            while (true) {
                TripCandidate best = null;
                double bestScore = -1;
                for (TripCandidate candidate : pool) {
                    OptionalDouble s = scorer.scoreJoin(group, candidate);
                    if (s.isPresent() && s.getAsDouble() > bestScore) {
                        best = candidate;
                        bestScore = s.getAsDouble();
                    }
                }
                if (best == null) break;
                group.add(best);
                pool.remove(best);
            }

            if (group.size() >= 2) {
                groups.add(List.copyOf(group));
            } else {
                unmatched.add(seed);
            }
        }
        return new Result(List.copyOf(groups), List.copyOf(unmatched));
    }
}
