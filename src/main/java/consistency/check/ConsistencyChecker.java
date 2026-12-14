package consistency.check;

import consistency.mitl.Specification;

/** A back-end that decides (or semi-decides) satisfiability of a {@link Specification}. */
public interface ConsistencyChecker {

  String name();

  /** Looks for a non-empty finite timed word satisfying {@code spec}. */
  CheckResult check(Specification spec);
}
