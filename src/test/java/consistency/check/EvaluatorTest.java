package consistency.check;

import static consistency.mitl.Formulas.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import consistency.mitl.EventProposition;
import consistency.mitl.Formula;
import consistency.mitl.Interval;
import consistency.mitl.Rational;

class EvaluatorTest {

  private static final EventProposition A = new EventProposition("a", "A", "R", 1);
  private static final EventProposition B = new EventProposition("b", "B", "R", 1);
  private static final EventProposition C = new EventProposition("c", "C", "R", 1);

  /** Word from alternating (event, time) pairs. */
  private static TimedWord word(Object... pairs) {
    List<TimedWord.Entry> entries = new ArrayList<>();
    for (int i = 0; i < pairs.length; i += 2) {
      entries.add(new TimedWord.Entry((EventProposition) pairs[i], Rational.of((Integer) pairs[i + 1])));
    }
    return new TimedWord(entries);
  }

  private static boolean holds(Formula f, int i, TimedWord w) {
    return new Evaluator(w).holds(f, i);
  }

  @Test
  void eventuallyIsStrictAndTimed() {
    TimedWord w = word(A, 0, C, 1, B, 4);
    assertTrue(holds(eventually(Interval.closed(2, 5), prop("b")), 0, w));
    assertFalse(holds(eventually(Interval.closed(5, 6), prop("b")), 0, w));
    assertFalse(holds(eventually(Interval.ALL, prop("a")), 0, w)); // strict: not the current position
    assertTrue(holds(eventually(Interval.closed(4, 4), prop("b")), 0, w)); // closed bound is inclusive
    assertFalse(holds(eventually(Interval.rightOpen(0, 4), prop("b")), 0, w));
  }

  @Test
  void nextAndPrevious() {
    TimedWord w = word(A, 0, B, 3);
    assertTrue(holds(next(Interval.closed(2, 3), prop("b")), 0, w));
    assertFalse(holds(next(Interval.closed(0, 2), prop("b")), 0, w));
    assertFalse(holds(next(Interval.ALL, TRUE), 1, w)); // strong next at the last position
    assertTrue(holds(prev(Interval.ALL, prop("a")), 1, w));
    assertTrue(holds(first(), 0, w));
    assertFalse(holds(first(), 1, w));
  }

  @Test
  void untilAndSince() {
    TimedWord w = word(A, 0, C, 1, A, 2, B, 3);
    assertFalse(holds(until(Interval.ALL, not(prop("a")), prop("b")), 0, w)); // second a in between
    assertTrue(holds(until(Interval.ALL, not(prop("a")), prop("b")), 2, w));
    assertTrue(holds(since(Interval.closed(1, 1), not(prop("a")), prop("a")), 3, w));
    assertFalse(holds(since(Interval.closed(3, 3), not(prop("a")), prop("a")), 3, w));
  }

  @Test
  void absoluteTime() {
    TimedWord w = word(A, 5, B, 7, C, 20);
    assertTrue(holds(atAbsoluteTime(Interval.closed(0, 2)), 1, w));  // 7 - 5 = 2
    assertFalse(holds(atAbsoluteTime(Interval.closed(0, 2)), 2, w));
    assertTrue(holds(atAbsoluteTime(Interval.closed(0, 2)), 0, w));
    assertFalse(holds(atAbsoluteTime(Interval.closed(1, 2)), 0, w));
  }
}
