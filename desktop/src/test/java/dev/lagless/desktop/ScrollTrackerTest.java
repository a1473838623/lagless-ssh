package dev.lagless.desktop;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ScrollTrackerTest {
    static final int COLUMNS = 20;

    /** A screen of {@code rows} rows showing document lines from {@code first}, with an optional header and status line. */
    static int[] screen(int rows, int first, boolean chrome) {
        int[] chars = new int[COLUMNS * rows];
        java.util.Arrays.fill(chars, ' ');
        for (int r = 0; r < rows; r++) {
            String text = chrome && r == 0 ? "HEADER" : chrome && r == rows - 1 ? "-- status --" : "line " + (first + r - (chrome ? 1 : 0));
            for (int c = 0; c < text.length(); c++) chars[r * COLUMNS + c] = text.charAt(c);
        }
        return chars;
    }

    static String text(int[] cells) {
        StringBuilder text = new StringBuilder();
        for (int cp : cells) text.appendCodePoint(cp);
        return text.toString().strip();
    }

    @Test void followsContentScrolledUpAndDown() {
        ScrollTracker tracker = new ScrollTracker();
        ScrollTracker.Track start = tracker.frame(COLUMNS, 10, screen(10, 0, false));
        assertEquals(0, start.top());
        assertEquals(3, tracker.frame(COLUMNS, 10, screen(10, 3, false)).top());
        assertEquals(1, tracker.frame(COLUMNS, 10, screen(10, 1, false)).top());
        assertEquals(1, tracker.frame(COLUMNS, 10, screen(10, 1, false)).top(), "an unchanged frame does not move");
        // Every line seen stays readable at its document row, even after it scrolled away.
        for (int line = 0; line < 13; line++) assertEquals("line " + line, text(tracker.line(line)));
    }

    @Test void headerAndStatusLineStayOutsideTheScrollingRegion() {
        ScrollTracker tracker = new ScrollTracker();
        tracker.frame(COLUMNS, 12, screen(12, 0, true));
        ScrollTracker.Track moved = tracker.frame(COLUMNS, 12, screen(12, 4, true));
        assertEquals(4, moved.top());
        assertEquals(1, moved.regionTop());
        assertEquals(10, moved.regionBottom());
        assertEquals("line 4", text(tracker.line(moved.top() + 1)));
        assertEquals("line 0", text(tracker.line(1)));
    }

    @Test void unrelatedRedrawsAndRepeatedRowsDoNotSuggestAMove() {
        ScrollTracker tracker = new ScrollTracker();
        tracker.frame(COLUMNS, 8, screen(8, 0, false));
        int[] other = new int[COLUMNS * 8];
        java.util.Arrays.fill(other, '|');
        assertEquals(0, tracker.frame(COLUMNS, 8, other).top());
        assertEquals(0, tracker.frame(COLUMNS, 8, other).top());
        // One row that happens to reappear elsewhere is not a scroll.
        int[] single = screen(8, 100, false);
        System.arraycopy(screen(8, 0, false), 0, single, 5 * COLUMNS, COLUMNS);
        tracker.frame(COLUMNS, 8, screen(8, 0, false));
        assertEquals(0, tracker.frame(COLUMNS, 8, single).top());
    }

    @Test void resizeStartsANewDocument() {
        ScrollTracker tracker = new ScrollTracker();
        long generation = tracker.frame(COLUMNS, 10, screen(10, 0, false)).generation();
        tracker.frame(COLUMNS, 10, screen(10, 2, false));
        ScrollTracker.Track resized = tracker.frame(COLUMNS, 9, screen(9, 2, false));
        assertNotEquals(generation, resized.generation());
        assertEquals(0, resized.top());
    }

    static final int WIDE = 60, TALL = 24, VIEW = TALL - 5;

    /** A transcript as Claude Code shows it: wrapped text, blank lines, tables and repeated lines. */
    static java.util.List<String> transcript(java.util.Random random, int size) {
        java.util.List<String> lines = new java.util.ArrayList<>();
        for (int n = 0; n < size; n++) lines.add(switch (random.nextInt(14)) {
            case 0, 1 -> "";
            case 2 -> "  - repeated item in a list";
            case 3 -> "  " + "\u2500".repeat(40);
            case 4 -> "  \u2502 cell one with text \u2502 value " + n;
            default -> {
                StringBuilder words = new StringBuilder(" ");
                while (words.length() < 25 + random.nextInt(25)) {
                    words.append(' ');
                    for (int c = 2 + random.nextInt(8); c > 0; c--) words.append((char) ('a' + random.nextInt(26)));
                }
                yield words.toString();
            }
        });
        return lines;
    }

    /** Its screen: the transcript, then the input box and a status line; a button covers the last row until the end is shown. */
    static int[] claude(java.util.List<String> lines, int at, int seconds) {
        int[] chars = new int[WIDE * TALL];
        java.util.Arrays.fill(chars, ' ');
        for (int r = 0; r < VIEW; r++) put(chars, r, 0, lines.get(at + r));
        if (at + VIEW < lines.size()) put(chars, VIEW - 1, 20, " Jump to bottom (ctrl+end) \u2193 ");
        put(chars, VIEW, 0, "\u273b Working on the answer (" + seconds + "s)");
        put(chars, VIEW + 1, 0, "\u2500".repeat(WIDE));
        put(chars, VIEW + 2, 0, "\u276f ");
        put(chars, VIEW + 3, 0, "\u2500".repeat(WIDE));
        put(chars, VIEW + 4, 0, "  ? for shortcuts");
        return chars;
    }

    private static void put(int[] chars, int row, int column, String text) {
        for (int c = 0; c < text.length(); c++) chars[row * WIDE + column + c] = text.charAt(c);
    }

    private static String row(int[] cells) {
        StringBuilder text = new StringBuilder();
        for (int cp : cells) text.appendCodePoint(cp);
        return text.toString().stripTrailing();
    }

    /** Whatever was scrolled, every row kept for copying holds the transcript's own line. */
    @Test void fixedRowsNeverReplaceScrolledText() {
        for (int seed = 0; seed < 300; seed++) {
            java.util.Random random = new java.util.Random(seed);
            var lines = transcript(random, 140);
            int end = lines.size() - VIEW, at = random.nextBoolean() ? end : random.nextInt(end + 1);
            ScrollTracker tracker = new ScrollTracker();
            tracker.frame(WIDE, TALL, claude(lines, at, 0));
            long origin = at; // document row 0 is transcript line "at"
            int lowest = at, highest = at, direction = random.nextBoolean() ? 1 : -1;
            ScrollTracker.Track track = null;
            for (int step = 1; step <= 60; step++) {
                if (random.nextInt(12) == 0) direction = -direction;
                at = Math.max(0, Math.min(end, at + direction * (1 + random.nextInt(6))));
                if (at == 0) direction = 1; else if (at == end) direction = -1;
                lowest = Math.min(lowest, at); highest = Math.max(highest, at);
                track = tracker.frame(WIDE, TALL, claude(lines, at, step / 5));
                String where = "seed " + seed + " step " + step;
                assertEquals(at, track.top() + origin, where);
                if (lowest == highest) continue; // nothing has scrolled yet
                assertTrue(track.regionBottom() < VIEW, where + ": the input box is not content");
                if (at < end) assertTrue(track.regionBottom() < VIEW - 1, where + ": nor is the button");
            }
            for (int line = lowest; line < highest + VIEW - 1; line++) {
                int[] kept = tracker.line(line - origin);
                assertNotNull(kept, "seed " + seed + " line " + line);
                assertEquals(lines.get(line).stripTrailing(), row(kept), "seed " + seed + " line " + line);
            }
            for (int below = highest + VIEW; below < highest + TALL + 60; below++)
                assertNull(tracker.line(below - origin), "seed " + seed + ": no box or status line below the text");
        }
    }

    @Test void aJumpOfMoreThanAScreenKeepsTheTextSeenBefore() {
        var lines = transcript(new java.util.Random(5), 200);
        ScrollTracker tracker = new ScrollTracker();
        for (int at : new int[] {20, 23, 26}) tracker.frame(WIDE, TALL, claude(lines, at, 0));
        tracker.scrolling(1);
        ScrollTracker.Track away = tracker.frame(WIDE, TALL, claude(lines, 120, 0));
        assertTrue(away.top() > 6 + TALL, "a new part, after the one before");
        for (int line = 20; line < 26 + VIEW - 1; line++) assertEquals(lines.get(line), row(tracker.line(line - 20)));
        tracker.scrolling(-1);
        assertEquals(4, tracker.frame(WIDE, TALL, claude(lines, 24, 0)).top(), "back in the part seen before");
    }
}
