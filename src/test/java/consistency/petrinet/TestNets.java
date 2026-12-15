package consistency.petrinet;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/** Small Petri nets for tests, written as PNML. */
public final class TestNets {

  private TestNets() {}

  /**
   * A net from transitions such as {@code "A: p0 -> p1"} or {@code "A: p1, p2 -> p3"}; {@code ~}
   * as the activity makes a silent transition. One token in {@code initial}; the final marking is
   * one token in {@code fin} (none if null).
   */
  public static String pnml(String initial, String fin, String... transitions) {
    Set<String> places = new LinkedHashSet<>(List.of(initial));
    List<String[]> parsed = new ArrayList<>();
    for (String t : transitions) {
      String[] parts = t.split(":", 2);
      String[] sides = parts[1].split("->");
      parsed.add(new String[] {parts[0].strip(), sides[0].strip(), sides[1].strip()});
      for (int side = 1; side <= 2; side++) {
        for (String p : parsed.get(parsed.size() - 1)[side].split(",")) {
          if (!p.isBlank()) {
            places.add(p.strip());
          }
        }
      }
    }
    if (fin != null) {
      places.add(fin);
    }
    StringBuilder sb = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<pnml><net id=\"net\"><page id=\"page\">\n");
    for (String p : places) {
      sb.append("<place id=\"").append(p).append("\"><name><text>").append(p).append("</text></name>");
      if (p.equals(initial)) {
        sb.append("<initialMarking><text>1</text></initialMarking>");
      }
      if (p.equals(fin)) {
        sb.append("<finalMarking><text>1</text></finalMarking>");
      }
      sb.append("</place>\n");
    }
    int arc = 0;
    for (int i = 0; i < parsed.size(); i++) {
      String[] t = parsed.get(i);
      String id = "t" + i;
      boolean silent = t[0].equals("~");
      sb.append("<transition id=\"").append(id).append("\"><name><text>").append(silent ? "tau" + i : t[0])
          .append("</text></name><toolspecific tool=\"ProM\" version=\"6.4\" activity=\"")
          .append(silent ? "$invisible$" : t[0]).append("\"/></transition>\n");
      for (String p : t[1].split(",")) {
        if (!p.isBlank()) {
          sb.append("<arc id=\"a").append(arc++).append("\" source=\"").append(p.strip()).append("\" target=\"").append(id)
              .append("\"><name><text>1</text></name><arctype><text>normal</text></arctype></arc>\n");
        }
      }
      for (String p : t[2].split(",")) {
        if (!p.isBlank()) {
          sb.append("<arc id=\"a").append(arc++).append("\" source=\"").append(id).append("\" target=\"").append(p.strip())
              .append("\"><name><text>1</text></name><arctype><text>normal</text></arctype></arc>\n");
        }
      }
    }
    return sb.append("</page></net></pnml>\n").toString();
  }

  public static PetriNet net(String initial, String fin, String... transitions) {
    return PnmlParser.parse(pnml(initial, fin, transitions), "test");
  }

  /**
   * A random state machine over places p0..p{places-1} from p0 to the last place: each transition
   * moves the token from one place to another, labelled with one of the activities or (sometimes)
   * silent. With {@code acyclic}, tokens only move to higher places.
   */
  public static PetriNet random(Random random, int places, int transitions, List<String> activities, boolean acyclic) {
    List<String> ts = new ArrayList<>();
    // A path through all places, so that the last one is reachable.
    for (int p = 0; p + 1 < places; p++) {
      ts.add(label(random, activities) + ": p" + p + " -> p" + (p + 1));
    }
    for (int i = ts.size(); i < transitions; i++) {
      int from = random.nextInt(places - 1);
      int to = acyclic ? from + 1 + random.nextInt(places - 1 - from) : random.nextInt(places);
      ts.add(label(random, activities) + ": p" + from + " -> p" + to);
    }
    return net("p0", "p" + (places - 1), ts.toArray(new String[0]));
  }

  private static String label(Random random, List<String> activities) {
    return random.nextInt(8) == 0 ? "~" : activities.get(random.nextInt(activities.size()));
  }
}
