package consistency.check;

import java.util.ArrayList;
import java.util.List;

import consistency.mitl.ControlFlow;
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

  /**
   * The word with each gap event of a control flow replaced by the activities it stands for, back
   * to back from its start; unchanged if the control flow does not accept it.
   */
  public TimedWord expand(ControlFlow controlFlow) {
    int[] path = controlFlow.run(entries.stream().map(e -> e.event().name()).toList());
    if (path == null) {
      return this;
    }
    List<Entry> result = new ArrayList<>();
    for (int i = 0; i < entries.size(); i++) {
      Entry e = entries.get(i);
      ControlFlow.Edge edge = controlFlow.edge(path[i], path[i + 1], e.event().name());
      if (edge == null || !edge.isGap()) {
        result.add(e);
        continue;
      }
      Rational t = e.start();
      for (ControlFlow.HiddenEvent h : edge.hidden()) {
        String resource = h.resource() == null ? "-" : h.resource();
        result.add(new Entry(new EventProposition(h.activity() + "_" + resource, h.activity(), resource, h.duration()), t));
        t = t.add(Rational.of(h.duration()));
      }
    }
    return new TimedWord(result);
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
