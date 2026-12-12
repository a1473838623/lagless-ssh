package dev.lagless.desktop;

import java.util.*;

/**
 * Follows content that a full-screen application scrolls by redrawing the screen. Each
 * finished frame is compared with the previous one: when its rows reappear a few rows
 * higher or lower, the content moved by that many rows. Rows are numbered in one continuous
 * document, so a selection stays on its text, and rows that scrolled out of view are kept
 * for copying.
 *
 * <p>The application also draws rows that do not scroll: an input box, a status line, or a
 * button over the last row of the text. Content passes underneath them, so recording them
 * would replace text already seen. They are kept out of the scrolling region, and what was
 * recorded of them before the first scroll showed what they are is taken back.
 */
final class ScrollTracker {
    /** Where the shown frame sits: screen row r is document row {@code top + r}. */
    record Track(long top, int regionTop, int regionBottom, long generation) { }
    /** A recorded row, and what it replaced in case it turns out not to be content. */
    private record Line(int[] cells, long hash, Line before) { }

    static final int KEPT_ROWS = 20000;
    private static final long BLANK = Long.MIN_VALUE;
    /** Characters two frames share at the same place in a row before it counts as drawn in place. */
    private static final int SHARED_TEXT = 8;
    /** Scrolls a row that has scrolled before must sit out before it counts as fixed. */
    private static final int STAYED_SCROLLS = 3;

    private final LinkedHashMap<Long, Line> lines = new LinkedHashMap<>(256, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Long, Line> eldest) { return size() > KEPT_ROWS; }
    };
    private long[] previous;
    private int[] previousChars;
    /** For each row, over how many scrolls in a row it was drawn in place. */
    private int[] stayed = new int[0];
    /** Rows that have changed along with a scroll. */
    private boolean[] scrolled = new boolean[0];
    private int columns, rows, regionTop, regionBottom, scrolling;
    private long top, generation;
    private boolean active;

    boolean active() { return active; }

    /** Forgets the document; a selection made in it no longer applies. */
    void reset() {
        active = false; Arrays.fill(stayed, 0); Arrays.fill(scrolled, false); previous = null; previousChars = null; lines.clear(); top = 0; scrolling = 0; generation++;
    }

    Track track() { return active ? new Track(top, regionTop, regionBottom, generation) : null; }

    /** The user scrolls: down when positive, up when negative, 0 when they did something else. */
    void scrolling(int direction) { scrolling = Integer.signum(direction); }

    /** Records a finished frame of {@code rows} rows, row by row in {@code chars}, which must not change later. */
    Track frame(int columns, int rows, int[] chars) {
        if (columns != this.columns || rows != this.rows) {
            if (active) reset();
            this.columns = columns; this.rows = rows;
            stayed = new int[rows]; scrolled = new boolean[rows];
        }
        long[] current = new long[rows];
        for (int r = 0; r < rows; r++) {
            long hash = 17; boolean blank = true;
            for (int c = 0; c < columns; c++) {
                int cp = chars[r * columns + c];
                hash = hash * 31 + cp;
                if (cp > ' ') blank = false;
            }
            current[r] = blank ? BLANK : hash == BLANK ? hash + 1 : hash;
        }
        if (previous == null) {
            regionTop = 0; regionBottom = rows - 1;
        } else {
            int[] core = shift(previous, current, regionTop, regionBottom);
            if (core != null) moved(core[0], core[1], core[2], current, chars);
            else if (scrolling != 0 && replaced(chars)) jumped(current);
        }
        previous = current; previousChars = chars; active = true;
        for (int r = regionTop; r <= regionBottom; r++) {
            Line old = lines.get(top + r);
            if (old == null || old.hash() != current[r])
                lines.put(top + r, new Line(Arrays.copyOfRange(chars, r * columns, (r + 1) * columns), current[r],
                        old == null ? null : new Line(old.cells(), old.hash(), null)));
        }
        return track();
    }

    /** The last content seen in a document row, or null when none was. */
    int[] line(long row) { Line line = lines.get(row); return line == null ? null : line.cells(); }

    /** The content moved by {@code shift} rows; rows {@code low} to {@code high} show it for certain. */
    private void moved(int shift, int low, int high, long[] current, int[] chars) {
        for (int r = 0; r < rows; r++) {
            stayed[r] = inPlace(current, chars, r);
            if (stayed[r] == 0 && current[r] != previous[r]) scrolled[r] = true;
        }
        if (shift > 0) {
            // New content appears at the bottom; at the top, everything shown was shown before.
            while (low > 0 && carriedOn(current, low - 1, shift)) low--;
            while (high < rows - 1 && !fixed(high + 1)) high++;
            // A row is not fixed when rows beyond it, known to scroll, did.
            for (int r = regionBottom; r > high; r--) if (passedBy(current, r)) high = r;
        } else {
            while (high < rows - 1 && carriedOn(current, high + 1, shift)) high++;
            while (low > 0 && !fixed(low - 1)) low--;
            for (int r = regionTop; r < low; r++) if (passedBy(current, r)) low = r;
        }
        // Rows recorded as content that stayed where they are while it moved were not content.
        for (int r = regionTop; r <= regionBottom; r++) {
            if (r >= low && r <= high || !fixed(r)) continue;
            Line wrong = lines.get(top + r);
            if (wrong == null || wrong.hash() != previous[r]) continue;
            if (wrong.before() == null) lines.remove(top + r); else lines.put(top + r, wrong.before());
        }
        top += shift; regionTop = low; regionBottom = high;
    }

    /**
     * The row did not move with the content. One that scrolled until now may look the same
     * as before by chance (a blank table row, a repeated line), so it has to stay longer.
     */
    private boolean fixed(int row) {
        boolean content = scrolled[row] && row >= regionTop && row <= regionBottom;
        return stayed[row] >= (content ? STAYED_SCROLLS : 1);
    }

    private boolean passedBy(long[] current, int row) { return scrolled[row] && stayed[row] == 0 && current[row] != BLANK; }

    /** The row shows what the previous frame had {@code shift} rows further down. */
    private boolean carriedOn(long[] current, int row, int shift) {
        int from = row + shift;
        return from >= 0 && from < rows && current[row] == previous[from];
    }

    /**
     * Over how many scrolls in a row the row has been where it was, now included; 0 when it
     * moved. Text that stayed in the middle of a row that changed is drawn over the content
     * (a button), which is certain at once. Lines of text often begin alike, so a common
     * beginning only counts when most of the row is the same (a status line with a clock).
     */
    private int inPlace(long[] current, int[] chars, int row) {
        if (current[row] == BLANK) return 0;
        if (current[row] == previous[row]) return stayed[row] + 1;
        int same = 0, all = 0, shared = 0; boolean space = true, beginning = true;
        for (int at = row * columns; at < (row + 1) * columns; at++) {
            boolean text = chars[at] != ' ';
            if (text) all++;
            if (chars[at] != previousChars[at]) { shared = 0; space = true; beginning = false; continue; }
            if (text) { same++; space = false; if (++shared >= SHARED_TEXT && !beginning) return Math.max(STAYED_SCROLLS, stayed[row] + 1); }
            else { if (space) shared = 0; space = true; }
        }
        return same >= SHARED_TEXT && same * 10 >= all * 7 ? stayed[row] + 1 : 0;
    }

    /** Most of the scrolling region shows other text than in the previous frame. */
    private boolean replaced(int[] chars) {
        int same = 0, all = 0;
        for (int at = regionTop * columns; at < (regionBottom + 1) * columns; at++) {
            if (chars[at] <= ' ') continue;
            all++; if (chars[at] == previousChars[at]) same++;
        }
        return all >= 20 && same * 3 < all;
    }

    /**
     * The content moved by more than a screen, so no row connects it to the previous frame.
     * It is either a part seen before, or a new part that goes after (or before) the others.
     */
    private void jumped(long[] current) {
        Map<Long, Long> seen = new HashMap<>();
        long first = top, last = top;
        for (var entry : lines.entrySet()) {
            long row = entry.getKey(), hash = entry.getValue().hash();
            first = Math.min(first, row); last = Math.max(last, row);
            if (hash != BLANK) seen.merge(hash, row, (x, y) -> Long.MAX_VALUE);
        }
        Map<Long, Integer> votes = new HashMap<>();
        for (int r = regionTop; r <= regionBottom; r++) {
            Long row = current[r] == BLANK ? null : seen.get(current[r]);
            if (row != null && row != Long.MAX_VALUE) votes.merge(row - r, 1, Integer::sum);
        }
        var best = votes.entrySet().stream().max(Map.Entry.comparingByValue()).orElse(null);
        if (best != null && best.getValue() >= 2) top = best.getKey();
        else top = scrolling > 0 ? last + 2L * rows : first - 3L * rows;
    }

    /**
     * How far the content moved between two frames, given as row hashes: {shift, first row
     * and last row that show it}, or null when it did not move. A positive shift means the
     * content moved up. Only rows that occur once in both frames count, so repeated borders
     * or blank lines cannot suggest a move on their own. Rows that stayed count against it
     * only within {@code top} to {@code bottom}, where content is known to scroll.
     */
    static int[] shift(long[] previous, long[] current, int top, int bottom) {
        int rows = current.length;
        // An input box and status lines at the bottom say nothing about the content above.
        for (int box = rows / 3; box > 0 && bottom > top && current[bottom] == previous[bottom]; box--) bottom--;
        Map<Long, Integer> count = new HashMap<>();
        for (long hash : current) if (hash != BLANK) count.merge(hash, 1, Integer::sum);
        Map<Long, Integer> before = new HashMap<>();
        for (int r = 0; r < previous.length; r++) if (previous[r] != BLANK) before.merge(previous[r], r, (a, b) -> -1);
        int[] votes = new int[2 * rows + 1];
        int[] from = new int[rows];
        for (int r = 0; r < rows; r++) {
            from[r] = -1;
            if (current[r] == BLANK || count.get(current[r]) != 1) continue;
            Integer at = before.get(current[r]);
            if (at == null || at < 0) continue;
            from[r] = at;
            if (at != r || r >= top && r <= bottom) votes[at - r + rows]++;
        }
        int best = 0;
        for (int distance = 1; distance < rows; distance++)
            for (int d : new int[] {distance, -distance})
                if (best == 0 ? votes[d + rows] > 0 : votes[d + rows] > votes[best + rows]) best = d;
        if (best == 0 || votes[best + rows] < 2) {
            // Nearly only repeated rows: take the one move that all of them agree with.
            best = 0; int most = Math.max(3, agreeing(previous, current, top, bottom, 0)); boolean tie = false;
            for (int d = top - bottom + 1; d < bottom - top; d++) {
                if (d == 0) continue;
                int agree = agreeing(previous, current, top, bottom, d);
                if (agree > most) { most = agree; best = d; tie = false; } else if (agree == most) tie = true;
            }
            if (best == 0 || tie) return null;
            return new int[] {best, Math.max(top, top - best), Math.min(bottom, bottom - best)};
        }
        if (votes[best + rows] < votes[rows]) return null;
        int low = rows, high = -1;
        for (int r = 0; r < rows; r++) if (from[r] >= 0 && from[r] - r == best) { low = Math.min(low, r); high = Math.max(high, r); }
        return new int[] {best, low, high};
    }

    /** Rows with text that fit a move by {@code d}, or -1 when more than one row contradicts it. */
    private static int agreeing(long[] previous, long[] current, int top, int bottom, int d) {
        int agree = 0, differ = 0;
        for (int r = Math.max(top, top - d); r <= Math.min(bottom, bottom - d); r++)
            if (current[r] != previous[r + d]) differ++; else if (current[r] != BLANK) agree++;
        return differ > 1 ? -1 : agree;
    }
}
