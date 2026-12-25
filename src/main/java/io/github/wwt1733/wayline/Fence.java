package io.github.wwt1733.wayline;

/**
 * Pure event-time state machine for one (vehicle, stop) pair.
 * A fix is evidence only if its entire accuracy disk is on the target side.
 * Silence never counts as dwell. An uncertain fix breaks the candidate streak.
 */
public final class Fence {
    private Fence() {}

    public enum Transition { ARRIVAL, DEPARTURE }

    public record Rule(double radiusM, double marginM, long dwellMs, long exitMs,
                       int minFixes, long maxGapMs, double maxAccuracyM) {
        public Rule {
            if (!Double.isFinite(radiusM) || !Double.isFinite(marginM) || !Double.isFinite(maxAccuracyM)
                    || radiusM <= 0 || marginM < 0 || marginM >= radiusM || dwellMs < 0 || exitMs < 0
                    || minFixes < 2 || maxGapMs < 1 || maxAccuracyM <= 0) {
                throw new IllegalArgumentException("Invalid fence rule");
            }
        }
    }

    public record State(boolean inside, long since, int hits, long lastTime) {
        public static State outside() { return new State(false, 0, 0, -1); }
    }

    public record Step(State state, Transition event, long firstEvidenceMs) {}

    public static Step observe(Rule rule, State old, long at, double distance, double accuracy) {
        if (at < 0 || distance < 0 || !Double.isFinite(distance) || accuracy < 0 || !Double.isFinite(accuracy)) {
            throw new IllegalArgumentException("Invalid measurement");
        }
        if (at <= old.lastTime()) return new Step(old, null, 0);

        boolean crossing = accuracy <= rule.maxAccuracyM() && (old.inside()
                ? distance - accuracy > rule.radiusM() + rule.marginM()
                : distance + accuracy <= rule.radiusM());
        if (!crossing) return new Step(new State(old.inside(), 0, 0, at), null, 0);

        boolean contiguous = old.hits() > 0 && at - old.lastTime() <= rule.maxGapMs();
        long first = contiguous ? old.since() : at;
        int hits = contiguous ? Math.min(old.hits() + 1, rule.minFixes()) : 1;
        long required = old.inside() ? rule.exitMs() : rule.dwellMs();
        if (hits >= rule.minFixes() && at - first >= required) {
            return new Step(new State(!old.inside(), 0, 0, at),
                    old.inside() ? Transition.DEPARTURE : Transition.ARRIVAL, first);
        }
        return new Step(new State(old.inside(), first, hits, at), null, 0);
    }
}
