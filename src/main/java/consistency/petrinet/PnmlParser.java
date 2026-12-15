package consistency.petrinet;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;

/**
 * Reads a Petri net from PNML (place/transition nets, as exported by ProM).
 *
 * <ul>
 *   <li>A transition is silent if ProM marks it {@code activity="$invisible$"} or it has no name;
 *       otherwise its name is the activity.</li>
 *   <li>Arc weights come from {@code <inscription>}, or from the arc's name as ProM writes it;
 *       default 1. Only normal arcs are supported (no reset, inhibitor or read arcs).</li>
 *   <li>Final markings come from the places' {@code <finalMarking>} and from the
 *       {@code <finalmarkings>} section. Markings without tokens are skipped: ProM writes such a
 *       marking next to the real one.</li>
 *   <li>Data (variables and guards of a data Petri net) is ignored, with a warning.</li>
 * </ul>
 */
public final class PnmlParser {

  private static final String INVISIBLE = "$invisible$";

  private final String source;
  private final List<String> warnings = new ArrayList<>();
  private final Map<String, Integer> placeIndex = new LinkedHashMap<>();
  private final Map<String, Integer> transitionIndex = new LinkedHashMap<>();
  private final List<PetriNet.Place> places = new ArrayList<>();
  private final List<PetriNet.Transition> transitions = new ArrayList<>();
  private final List<Element> arcs = new ArrayList<>();
  private final List<Integer> initial = new ArrayList<>();
  private final Map<Integer, Integer> finalOfPlace = new LinkedHashMap<>();
  private final List<Element> finalSections = new ArrayList<>();
  private boolean hasData;

  private PnmlParser(String source) {
    this.source = source;
  }

  public static PetriNet parse(Path file) throws IOException {
    return parse(Files.readString(file, StandardCharsets.UTF_8), file.getFileName().toString());
  }

  public static PetriNet parse(String xml, String source) {
    return new PnmlParser(source).read(xml);
  }

  private PetriNet read(String xml) {
    Element root = document(xml).getDocumentElement();
    List<Element> nets = children(root, "net");
    if (nets.isEmpty()) {
      throw error("no <net> element");
    }
    if (nets.size() > 1) {
      warnings.add("the file contains " + nets.size() + " nets; only the first one is read");
    }
    Element net = nets.get(0);
    collect(net);
    if (transitions.isEmpty()) {
      throw error("the net has no transitions");
    }

    int[][] pre = new int[transitions.size()][places.size()];
    int[][] post = new int[transitions.size()][places.size()];
    for (Element arc : arcs) {
      String from = arc.getAttribute("source");
      String to = arc.getAttribute("target");
      String type = text(child(arc, "arctype"));
      if (type != null && !type.equalsIgnoreCase("normal")) {
        throw error("arc " + arc.getAttribute("id") + " is a " + type + " arc; only normal arcs are supported");
      }
      int weight = weight(arc);
      if (placeIndex.containsKey(from) && transitionIndex.containsKey(to)) {
        pre[transitionIndex.get(to)][placeIndex.get(from)] += weight;
      } else if (transitionIndex.containsKey(from) && placeIndex.containsKey(to)) {
        post[transitionIndex.get(from)][placeIndex.get(to)] += weight;
      } else {
        throw error("arc " + arc.getAttribute("id") + " does not connect a place and a transition (" + from + " -> " + to + ")");
      }
    }

    int[] initialMarking = initial.stream().mapToInt(Integer::intValue).toArray();
    List<int[]> finals = new ArrayList<>();
    int[] fromPlaces = new int[places.size()];
    finalOfPlace.forEach((p, tokens) -> fromPlaces[p] = tokens);
    addMarking(finals, fromPlaces);
    for (Element section : finalSections) {
      for (Element marking : children(section, "marking")) {
        int[] m = new int[places.size()];
        for (Element place : children(marking, "place")) {
          Integer p = placeIndex.get(place.getAttribute("idref"));
          if (p == null) {
            throw error("final marking refers to unknown place " + place.getAttribute("idref"));
          }
          m[p] = tokens(text(place), "final marking of place " + place.getAttribute("idref"));
        }
        addMarking(finals, m);
      }
    }
    if (finals.isEmpty()) {
      warnings.add("the file names no final marking: a run is complete when no transition is enabled");
    }
    if (hasData) {
      warnings.add("the data of the net (variables and guards) is ignored");
    }
    String name = text(child(child(net, "name"), "text"));
    return new PetriNet(name == null || name.isBlank() ? source : name, places, transitions, pre, post,
        initialMarking, finals, warnings);
  }

  /** Places, transitions and arcs of the net and its (nested) pages. */
  private void collect(Element parent) {
    for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
      if (!(n instanceof Element e)) {
        continue;
      }
      switch (e.getTagName()) {
        case "page" -> collect(e);
        case "place" -> {
          String id = e.getAttribute("id");
          if (id.isEmpty() || placeIndex.containsKey(id) || transitionIndex.containsKey(id)) {
            throw error("place without a unique id");
          }
          placeIndex.put(id, places.size());
          String name = text(child(child(e, "name"), "text"));
          places.add(new PetriNet.Place(id, name == null || name.isBlank() ? id : name.strip()));
          String tokens = text(child(child(e, "initialMarking"), "text"));
          initial.add(tokens == null ? 0 : tokens(tokens, "initial marking of place " + id));
          String fin = text(child(child(e, "finalMarking"), "text"));
          if (fin != null) {
            finalOfPlace.put(places.size() - 1, tokens(fin, "final marking of place " + id));
          }
        }
        case "transition" -> {
          String id = e.getAttribute("id");
          if (id.isEmpty() || placeIndex.containsKey(id) || transitionIndex.containsKey(id)) {
            throw error("transition without a unique id");
          }
          transitionIndex.put(id, transitions.size());
          String name = text(child(child(e, "name"), "text"));
          boolean invisible = name == null || name.isBlank();
          for (Element tool : children(e, "toolspecific")) {
            invisible |= INVISIBLE.equals(tool.getAttribute("activity"));
            hasData |= tool.hasAttribute("guard");
          }
          hasData |= e.hasAttribute("guard") || child(e, "guard") != null;
          transitions.add(new PetriNet.Transition(id, invisible ? null : name.strip()));
        }
        case "arc" -> arcs.add(e);
        case "finalmarkings" -> finalSections.add(e);
        case "variables" -> hasData |= !children(e, "variable").isEmpty();
        default -> {
          // name, graphics, toolspecific, ...
        }
      }
    }
  }

  private void addMarking(List<int[]> finals, int[] marking) {
    if (Arrays.stream(marking).sum() > 0 && finals.stream().noneMatch(m -> Arrays.equals(m, marking))) {
      finals.add(marking);
    }
  }

  private int weight(Element arc) {
    String inscription = text(child(child(arc, "inscription"), "text"));
    if (inscription != null) {
      return positive(inscription, "weight of arc " + arc.getAttribute("id"));
    }
    String name = text(child(child(arc, "name"), "text"));
    if (name != null && name.strip().matches("\\d+")) {
      return positive(name, "weight of arc " + arc.getAttribute("id"));
    }
    return 1;
  }

  private int positive(String value, String what) {
    int n = tokens(value, what);
    if (n == 0) {
      throw error(what + " must be positive");
    }
    return n;
  }

  private int tokens(String value, String what) {
    try {
      int n = Integer.parseInt(value.strip());
      if (n < 0) {
        throw error(what + " is negative");
      }
      return n;
    } catch (NumberFormatException e) {
      throw error(what + " is not a number: '" + value.strip() + "'");
    }
  }

  private IllegalArgumentException error(String message) {
    return new IllegalArgumentException(source + ": " + message);
  }

  private Document document(String xml) {
    try {
      DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
      factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
      factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
      factory.setXIncludeAware(false);
      factory.setExpandEntityReferences(false);
      DocumentBuilder builder = factory.newDocumentBuilder();
      builder.setErrorHandler(new org.xml.sax.helpers.DefaultHandler() {
        @Override
        public void fatalError(org.xml.sax.SAXParseException e) throws SAXException {
          throw e; // instead of also printing "[Fatal Error]" to standard error
        }
      });
      return builder.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    } catch (ParserConfigurationException | IOException e) {
      throw new IllegalStateException(e);
    } catch (SAXException e) {
      throw error("not valid XML: " + e.getMessage());
    }
  }

  private static List<Element> children(Element parent, String tag) {
    List<Element> result = new ArrayList<>();
    if (parent == null) {
      return result;
    }
    for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
      if (n instanceof Element e && e.getTagName().equals(tag)) {
        result.add(e);
      }
    }
    return result;
  }

  private static Element child(Element parent, String tag) {
    List<Element> all = children(parent, tag);
    return all.isEmpty() ? null : all.get(0);
  }

  private static String text(Element e) {
    return e == null ? null : e.getTextContent().strip();
  }
}
