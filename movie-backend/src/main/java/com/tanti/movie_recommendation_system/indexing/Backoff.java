package com.tanti.movie_recommendation_system.indexing;

import java.util.Random;

public final class Backoff {

    private Backoff() {
    }

    /** Exponential backoff with equal jitter: attempt 1 -> ~base, attempt 2 -> ~2*base ... capped at max. */
    public static long delayMillis(int attempt, long baseMs, long maxMs, Random random) {
        long exp = Math.min(maxMs, baseMs * (1L << Math.min(attempt - 1, 20)));
        long half = exp / 2;
        return half + (half == 0 ? 0 : (long) (random.nextDouble() * half));
    }
}
