package consistency.check;

/**
 * Outcome of a consistency check.
 *
 * @param witness a satisfying trace when {@code status == CONSISTENT} and the back-end produces one, otherwise null
 * @param bound the largest trace length that was searched (bounded back-ends), otherwise 0
 */
public record CheckResult(Status status, TimedWord witness, int bound, String detail) {

  public enum Status {
    /** A satisfying timed trace (and resource choice) exists; {@code witness} shows one if available. */
    CONSISTENT,
    /** Proven: no satisfying trace of any length exists (complete back-ends only). */
    INCONSISTENT,
    /** No satisfying trace with at most {@code bound} events. Not a proof for longer traces. */
    NO_TRACE_WITHIN_BOUND,
    /** The solver gave up. */
    UNKNOWN
  }
}
