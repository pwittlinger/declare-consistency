package consistency.structure;

import java.util.Arrays;

/**
 * A small package of reduced ordered binary decision diagrams (BDDs), for the symbolic search of
 * {@link StructuralChecker}. Variables are numbered 0..n-1 and tested in that order; node 0 is
 * false and node 1 is true. Nodes are not freed one by one: {@link #compact} copies the nodes still
 * in use into a fresh manager.
 */
final class Bdd {

  static final int FALSE = 0;
  static final int TRUE = 1;

  /** Thrown when an operation would need more than the allowed number of nodes. */
  static final class TooLarge extends RuntimeException {
    TooLarge() {
      super(null, null, false, false);
    }
  }

  private static final int AND = 0;
  private static final int OR = 1;
  private static final int NOT = 2;
  /** Operation codes from here on are maps, one per letter. */
  private static final int MAP = 3;

  private final int variables;
  private final int maxNodes;
  private int[] var;
  private int[] low;
  private int[] high;
  private int size;
  /** Open addressing over (var, low, high): 0 = free, else the node. */
  private int[] unique;
  /** Lossy cache of operation results. */
  private final int[] cacheOp;
  private final int[] cacheA;
  private final int[] cacheB;
  private final int[] cacheResult;

  Bdd(int variables, int maxNodes) {
    this.variables = variables;
    this.maxNodes = maxNodes;
    var = new int[1 << 12];
    low = new int[var.length];
    high = new int[var.length];
    var[FALSE] = variables;
    var[TRUE] = variables;
    size = 2;
    unique = new int[1 << 13];
    int cache = 1 << Math.min(18, 10 + variables);
    cacheOp = new int[cache];
    Arrays.fill(cacheOp, -1);
    cacheA = new int[cache];
    cacheB = new int[cache];
    cacheResult = new int[cache];
  }

  /** Nodes created so far, including those no longer in use. */
  int nodes() {
    return size;
  }

  /** The node testing variable v with the given children (whose variables come after v). */
  int mk(int v, int lo, int hi) {
    if (lo == hi) {
      return lo;
    }
    int mask = unique.length - 1;
    int slot = hash(v, lo, hi) & mask;
    for (int n = unique[slot]; n != 0; n = unique[slot]) {
      if (var[n] == v && low[n] == lo && high[n] == hi) {
        return n;
      }
      slot = (slot + 1) & mask;
    }
    if (size >= maxNodes) {
      throw new TooLarge();
    }
    if (size == var.length) {
      var = Arrays.copyOf(var, size * 2);
      low = Arrays.copyOf(low, size * 2);
      high = Arrays.copyOf(high, size * 2);
    }
    int n = size++;
    var[n] = v;
    low[n] = lo;
    high[n] = hi;
    unique[slot] = n;
    if (size * 2 > unique.length) {
      rehash();
    }
    return n;
  }

  int and(int a, int b) {
    if (a == FALSE || b == FALSE) {
      return FALSE;
    }
    if (a == TRUE || a == b) {
      return b;
    }
    if (b == TRUE) {
      return a;
    }
    if (a > b) {
      int t = a;
      a = b;
      b = t;
    }
    int cached = lookup(AND, a, b);
    if (cached >= 0) {
      return cached;
    }
    int v = Math.min(var[a], var[b]);
    int r = mk(v, and(var[a] == v ? low[a] : a, var[b] == v ? low[b] : b),
        and(var[a] == v ? high[a] : a, var[b] == v ? high[b] : b));
    store(AND, a, b, r);
    return r;
  }

  int or(int a, int b) {
    if (a == TRUE || b == TRUE) {
      return TRUE;
    }
    if (a == FALSE || a == b) {
      return b;
    }
    if (b == FALSE) {
      return a;
    }
    if (a > b) {
      int t = a;
      a = b;
      b = t;
    }
    int cached = lookup(OR, a, b);
    if (cached >= 0) {
      return cached;
    }
    int v = Math.min(var[a], var[b]);
    int r = mk(v, or(var[a] == v ? low[a] : a, var[b] == v ? low[b] : b),
        or(var[a] == v ? high[a] : a, var[b] == v ? high[b] : b));
    store(OR, a, b, r);
    return r;
  }

  int not(int a) {
    if (a <= TRUE) {
      return 1 - a;
    }
    int cached = lookup(NOT, a, 0);
    if (cached >= 0) {
      return cached;
    }
    int r = mk(var[a], not(low[a]), not(high[a]));
    store(NOT, a, 0, r);
    return r;
  }

  /**
   * The image of a set of assignments under a map that changes each variable on its own: where
   * variable v has value 0 it gets {@code to0[v]}, where it has value 1 it gets {@code to1[v]}, and
   * -1 drops the assignment. Unchanged variables have {@code to0[v] = 0, to1[v] = 1}.
   *
   * @param next for each v, the first changed variable at or after v ({@code variables} if none)
   * @param id distinguishes maps in the operation cache
   */
  int map(int set, int[] to0, int[] to1, int[] next, int id) {
    return map(set, 0, to0, to1, next, MAP + id);
  }

  private int map(int a, int from, int[] to0, int[] to1, int[] next, int op) {
    int j = next[from];
    if (a == FALSE || j == variables) {
      return a;
    }
    int cached = lookup(op, a, j);
    if (cached >= 0) {
      return cached;
    }
    int v = var[a];
    int r;
    if (v < j) {
      // a first tests an unchanged variable
      r = mk(v, map(low[a], v + 1, to0, to1, next, op), map(high[a], v + 1, to0, to1, next, op));
    } else {
      // variable j changes; a tests it (v == j) or allows both values (v > j)
      int from0 = to0[j] < 0 ? FALSE : map(v == j ? low[a] : a, j + 1, to0, to1, next, op);
      int from1 = to1[j] < 0 ? FALSE : map(v == j ? high[a] : a, j + 1, to0, to1, next, op);
      r = mk(j, or(to0[j] == 0 ? from0 : FALSE, to1[j] == 0 ? from1 : FALSE),
          or(to0[j] == 1 ? from0 : FALSE, to1[j] == 1 ? from1 : FALSE));
    }
    store(op, a, j, r);
    return r;
  }

  /**
   * One assignment that satisfies a (which must not be false): {@code result[v]} is the value of
   * variable v. Variables the path does not test are 0.
   */
  int[] anySat(int a) {
    if (a == FALSE) {
      throw new IllegalArgumentException("unsatisfiable");
    }
    int[] result = new int[variables];
    while (a != TRUE) {
      if (low[a] != FALSE) {
        a = low[a];
      } else {
        result[var[a]] = 1;
        a = high[a];
      }
    }
    return result;
  }

  /**
   * A fresh manager with copies of the given BDDs and nothing else; {@code roots} is updated to
   * the copies.
   */
  Bdd compact(int[] roots) {
    Bdd target = new Bdd(variables, maxNodes);
    int[] copied = new int[size];
    Arrays.fill(copied, -1);
    copied[FALSE] = FALSE;
    copied[TRUE] = TRUE;
    for (int i = 0; i < roots.length; i++) {
      roots[i] = copy(roots[i], target, copied);
    }
    return target;
  }

  private int copy(int a, Bdd target, int[] copied) {
    if (copied[a] < 0) {
      copied[a] = target.mk(var[a], copy(low[a], target, copied), copy(high[a], target, copied));
    }
    return copied[a];
  }

  private int lookup(int op, int a, int b) {
    int slot = hash(op, a, b) & (cacheOp.length - 1);
    return cacheOp[slot] == op && cacheA[slot] == a && cacheB[slot] == b ? cacheResult[slot] : -1;
  }

  private void store(int op, int a, int b, int result) {
    int slot = hash(op, a, b) & (cacheOp.length - 1);
    cacheOp[slot] = op;
    cacheA[slot] = a;
    cacheB[slot] = b;
    cacheResult[slot] = result;
  }

  private void rehash() {
    unique = new int[unique.length * 2];
    int mask = unique.length - 1;
    for (int n = 2; n < size; n++) {
      int slot = hash(var[n], low[n], high[n]) & mask;
      while (unique[slot] != 0) {
        slot = (slot + 1) & mask;
      }
      unique[slot] = n;
    }
  }

  private static int hash(int a, int b, int c) {
    long h = a * 0x9E3779B97F4A7C15L + b * 0xC2B2AE3D27D4EB4FL + c * 0x165667B19E3779F9L;
    h ^= h >>> 29;
    h *= 0xBF58476D1CE4E5B9L;
    return (int) (h ^ (h >>> 32));
  }
}
