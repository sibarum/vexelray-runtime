package dev.vexelray.runtime.core;

import dev.vexelray.runtime.api.Stability;

import java.time.Duration;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How a daemon paces its work (clean-slate plan Q20): how often it may take a batch, how much one batch may hold, and
 * how long it may work before the watchdog reports it.
 *
 * <ul>
 *   <li><b>{@link #frame}</b>: after every batch the daemon parks until the next frame, so a message that arrives while
 *       it works waits for that frame. A daemon that had a quiet frame wakes on a message at once. {@link #BACK_TO_BACK}
 *       (zero) takes the next batch at once, as a daemon did before Q20. A frame shorter than a millisecond is waited for
 *       awake, on a processor, as no park is that short; an idle daemon parks all the same.</li>
 *   <li><b>{@link #batch}</b>: the most deliveries one batch takes; what is left is the next frame's, first.
 *       {@link #MAILBOXES} is no limit beyond what the daemon's mailboxes hold, which is finite.</li>
 *   <li><b>{@link #stall}</b>: how long one batch may run before the watchdog reports the daemon.</li>
 *   <li><b>{@link #busy}</b>: how long a daemon may find work waiting at every frame before the watchdog reports it: a
 *       paced loop is found, not silently tolerated.</li>
 * </ul>
 *
 * <p>Every daemon has its own clock: its next frame is a frame after its last batch began. A runtime has one shared
 * default ({@link Daemons#pacing()}) and each {@code @Daemon} may change any part of it.
 */
@Stability(Stability.Level.EXPERIMENTAL)
public record Pacing(Duration frame, int batch, Duration stall, Duration busy) {

    /** A {@link #frame} of zero: the next batch at once, with no frame between. */
    public static final Duration BACK_TO_BACK = Duration.ZERO;

    /** A {@link #batch} of no limit beyond what the daemon's mailboxes hold. */
    public static final int MAILBOXES = -1;

    /** The headless default (Q20, ruled): a 30 Hz frame, no batch limit beyond the mailboxes, 10 s and 30 s. */
    public static final Pacing HEADLESS = new Pacing(Duration.ofNanos(1_000_000_000L / 30), MAILBOXES,
            Duration.ofSeconds(10), Duration.ofSeconds(30));

    private static final Pattern DURATION = Pattern.compile("(\\d+)(ns|us|ms|s|m)");

    public Pacing {
        Objects.requireNonNull(frame, "frame");
        Objects.requireNonNull(stall, "stall");
        Objects.requireNonNull(busy, "busy");
        if (frame.isNegative()) {
            throw new IllegalArgumentException("a frame is zero or longer, not " + frame);
        }
        if (batch < 1 && batch != MAILBOXES) {
            throw new IllegalArgumentException("a batch is at least one delivery, or MAILBOXES, not " + batch);
        }
        if (!stall.isPositive() || !busy.isPositive()) {
            throw new IllegalArgumentException("the watchdog's timeouts are longer than zero: " + stall + ", " + busy);
        }
    }

    /** This, with {@code frame} written as {@code @Daemon} writes it; empty keeps this one's. */
    public Pacing frame(String frame) {
        return frame.isEmpty() ? this : new Pacing(duration(frame), batch, stall, busy);
    }

    /** This, with {@code batch}; {@link #MAILBOXES} for no limit beyond the mailboxes. */
    public Pacing batch(int batch) {
        return new Pacing(frame, batch, stall, busy);
    }

    /** This, with {@code stall} written as {@code @Daemon} writes it; empty keeps this one's. */
    public Pacing stall(String stall) {
        return stall.isEmpty() ? this : new Pacing(frame, batch, duration(stall), busy);
    }

    /** This, with {@code busy} written as {@code @Daemon} writes it; empty keeps this one's. */
    public Pacing busy(String busy) {
        return busy.isEmpty() ? this : new Pacing(frame, batch, stall, duration(busy));
    }

    /** Whether batches follow one another at once. */
    public boolean backToBack() {
        return frame.isZero();
    }

    /** The most one batch delivers, as atchung's {@code Pump.drain} takes it. */
    int drainLimit() {
        return batch == MAILBOXES ? Integer.MAX_VALUE : batch;
    }

    /**
     * A duration as {@code @Daemon} and the settings write one: a whole number and a unit, {@code ns}, {@code us},
     * {@code ms}, {@code s} or {@code m}, such as {@code "50ms"} or {@code "2s"}. {@code "0"} is zero.
     *
     * @throws IllegalArgumentException for anything else
     */
    public static Duration duration(String text) {
        if (text.equals("0")) {
            return Duration.ZERO;
        }
        Matcher m = DURATION.matcher(text);
        if (!m.matches()) {
            throw new IllegalArgumentException("a duration is a whole number and a unit (ns, us, ms, s or m), such as"
                    + " 50ms or 2s, not '" + text + "'");
        }
        long n = Long.parseLong(m.group(1));
        return switch (m.group(2)) {
            case "ns" -> Duration.ofNanos(n);
            case "us" -> Duration.ofNanos(n * 1_000);
            case "ms" -> Duration.ofMillis(n);
            case "s" -> Duration.ofSeconds(n);
            default -> Duration.ofMinutes(n);
        };
    }
}
