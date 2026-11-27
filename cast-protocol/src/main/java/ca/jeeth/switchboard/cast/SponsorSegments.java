package ca.jeeth.switchboard.cast;

import java.util.*;

/** Immutable union of valid skip ranges, in milliseconds. */
public final class SponsorSegments {
    private final List<long[]> ranges = new ArrayList<>();
    public SponsorSegments(List<double[]> input) {
        List<long[]> sorted = new ArrayList<>();
        for (double[] r : input) if (r.length == 2 && Double.isFinite(r[0]) && Double.isFinite(r[1])
                && r[0] >= 0 && r[1] > r[0] && r[1] < Long.MAX_VALUE / 1000.0)
            sorted.add(new long[]{(long)(r[0]*1000), (long)(r[1]*1000)});
        sorted.sort(Comparator.comparingLong(r -> r[0]));
        for (long[] r : sorted) {
            if (!ranges.isEmpty() && r[0] <= ranges.get(ranges.size()-1)[1])
                ranges.get(ranges.size()-1)[1] = Math.max(r[1], ranges.get(ranges.size()-1)[1]);
            else ranges.add(r);
        }
    }
    public long skipTo(long position, long duration) {
        for (long[] r : ranges) if (position >= r[0] && position < r[1])
            return duration > 0 ? Math.min(duration, r[1]) : r[1];
        return position;
    }
    public int size() { return ranges.size(); }
}
