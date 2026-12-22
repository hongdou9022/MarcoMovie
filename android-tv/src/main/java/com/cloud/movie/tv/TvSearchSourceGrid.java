package com.cloud.movie.tv;

/** Index arithmetic for the TV source picker. The opened list stays stable during search. */
final class TvSearchSourceGrid {
    static final int COLUMNS = 4;
    static final int PAGE = COLUMNS * 4;

    static int pages(int count) {
        return (count + PAGE - 1) / PAGE;
    }

    static int turn(int index, int count, int delta) {
        int pages = pages(count);
        if (pages < 2) return index;
        int page = (index / PAGE + delta + pages) % pages;
        return Math.min(count - 1, page * PAGE + index % PAGE);
    }

    static int move(int index, int count, int step) {
        int slot = index % PAGE;
        if (step == -1 && slot % COLUMNS == 0) {
            return turn(index, count, -1);
        }
        if (step == 1 && (slot % COLUMNS == COLUMNS - 1 || index == count - 1)) {
            return turn(index, count, 1);
        }
        int target = index + step;
        if (target < 0) return index;
        if (target >= count) {
            // A short final row is reachable from every column of the preceding row.
            return index / COLUMNS < (count - 1) / COLUMNS ? count - 1 : index;
        }
        return target;
    }
}
