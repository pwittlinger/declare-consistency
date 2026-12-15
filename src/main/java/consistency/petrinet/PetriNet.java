package consistency.petrinet;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * A place/transition net with an initial marking and final markings, as read by {@link PnmlParser}.
 *
 * <p>Each visible transition is labelled with an activity; several transitions may share one.
 * Invisible (silent) transitions have no activity: firing them takes no time and leaves no event.
 *
 * @param pre {@code pre[t][p]}: tokens transition t takes from place p
 * @param post {@code post[t][p]}: tokens transition t puts into place p
 * @param finalMarkings the markings a complete run ends in; empty if the file names none (then a
 *     run is complete when no transition is enabled)
 * @param warnings parts of the file that are ignored
 */
public record PetriNet(String name, List<Place> places, List<Transition> transitions, int[][] pre, int[][] post,
    int[] initialMarking, List<int[]> finalMarkings, List<String> warnings) {

  public record Place(String id, String name) {}

  /** @param activity the label; null for a silent transition */
  public record Transition(String id, String activity) {
    public boolean silent() {
      return activity == null;
    }
  }

  public PetriNet {
    places = List.copyOf(places);
    transitions = List.copyOf(transitions);
    finalMarkings = List.copyOf(finalMarkings);
    warnings = List.copyOf(warnings);
  }

  /** The activities of the visible transitions, in file order, each once. */
  public List<String> activities() {
    Set<String> result = new LinkedHashSet<>();
    for (Transition t : transitions) {
      if (!t.silent()) {
        result.add(t.activity());
      }
    }
    return new ArrayList<>(result);
  }

  /** E.g. {@code [p1, p2]}, or {@code [p1 x2]} for two tokens; {@code []} if no place is marked. */
  public String markingLabel(int[] marking) {
    List<String> parts = new ArrayList<>();
    for (int p = 0; p < marking.length; p++) {
      if (marking[p] > 0) {
        parts.add(places.get(p).name() + (marking[p] > 1 ? " x" + marking[p] : ""));
      }
    }
    return "[" + String.join(", ", parts) + "]";
  }
}
