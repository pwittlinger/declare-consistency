package consistency.check;

import java.util.List;

import consistency.mitl.EventProposition;
import consistency.mitl.Rational;

/** A finite timed word: one event (activity start on a resource) per position. */
public record TimedWord(List<Entry> entries) {

  public record Entry(EventProposition event, Rational start) {
    public Rational end() {
      return start.add(Rational.of(event.duration()));
    }
  }

  public TimedWord {
    entries = List.copyOf(entries);
  }

  public int length() {
    return entries.size();
  }

  public Entry get(int i) {
    return entries.get(i);
  }

  /** The word as a table; with data conditions, a column gives values for each event's data class. */
  public String toTable() {
    boolean data = entries.stream().anyMatch(e -> !e.event().data().isEmpty());
    StringBuilder sb = new StringBuilder();
    sb.append(String.format("  %3s  %-12s %-12s %-22s %-10s%s%n", "#", "start (h)", "end (h)", "activity", "resource",
        data ? " data (example values)" : "").stripTrailing()).append('\n');
    for (int i = 0; i < entries.size(); i++) {
      Entry e = entries.get(i);
      sb.append(String.format("  %3d  %-12s %-12s %-22s %-10s %s", i, e.start(), e.end(), e.event().activity(),
          e.event().resource(), e.event().data()).stripTrailing()).append('\n');
    }
    return sb.toString();
  }
}
