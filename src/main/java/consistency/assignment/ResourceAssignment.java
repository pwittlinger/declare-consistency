package consistency.assignment;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The resource assignment file: which resources can execute which activity, and how long it takes.
 *
 * <pre>
 * [ { "task": "ActivityA", "resource": "R0", "duration": 2 }, ... ]
 * </pre>
 *
 * Durations are whole hours. Every execution of an activity picks one of its options independently.
 */
public final class ResourceAssignment {

  private final Map<String, List<ResourceOption>> options;

  public ResourceAssignment(Map<String, List<ResourceOption>> options) {
    this.options = new LinkedHashMap<>();
    options.forEach((task, list) -> this.options.put(task, List.copyOf(list)));
  }

  public static ResourceAssignment parse(Path file) throws IOException {
    return parse(Files.readString(file, StandardCharsets.UTF_8), file.toString());
  }

  public static ResourceAssignment parse(String json, String source) {
    String content = json.strip();
    if (!content.startsWith("[")) {
      content = "[" + content + "]"; // as in the provided JsonParser: a lone object is accepted
    }
    JSONArray array;
    try {
      array = new JSONArray(content);
    } catch (JSONException e) {
      throw new IllegalArgumentException(source + ": invalid JSON: " + e.getMessage(), e);
    }

    Map<String, List<ResourceOption>> options = new LinkedHashMap<>();
    for (int i = 0; i < array.length(); i++) {
      String where = source + ", entry " + (i + 1);
      JSONObject entry;
      String task;
      String resource;
      Number durationNumber;
      try {
        entry = array.getJSONObject(i);
        task = entry.getString("task").strip();
        resource = entry.getString("resource").strip();
        durationNumber = entry.getNumber("duration");
      } catch (JSONException e) {
        throw new IllegalArgumentException(where + ": " + e.getMessage(), e);
      }
      double duration = durationNumber.doubleValue();
      if (duration < 0 || duration != Math.rint(duration)) {
        throw new IllegalArgumentException(where + ": duration " + durationNumber
            + " must be a non-negative whole number of hours");
      }
      List<ResourceOption> list = options.computeIfAbsent(task, k -> new ArrayList<>());
      for (ResourceOption existing : list) {
        if (existing.resource().equals(resource)) {
          throw new IllegalArgumentException(where + ": " + task + " on " + resource + " is listed twice");
        }
      }
      list.add(new ResourceOption(resource, (long) duration));
    }
    return new ResourceAssignment(options);
  }

  /** Options of an activity, empty if the file does not mention it. */
  public List<ResourceOption> optionsFor(String activity) {
    return options.getOrDefault(activity, List.of());
  }

  public Set<String> activities() {
    return options.keySet();
  }
}
