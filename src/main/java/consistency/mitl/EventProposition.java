package consistency.mitl;

/**
 * The event "activity starts on resource" (with data of a given class), which then occupies the
 * trace for {@code duration} hours.
 *
 * @param name proposition name used in formulas, e.g. {@code ActivityA_R0} or {@code ActivityA_R0_v2}
 * @param data example attribute values of the event's data class, e.g. {@code x=6, y=c1}; empty if
 *     the activity has no data conditions
 */
public record EventProposition(String name, String activity, String resource, long duration, String data) {

  public EventProposition {
    data = data == null ? "" : data;
  }

  public EventProposition(String name, String activity, String resource, long duration) {
    this(name, activity, resource, duration, "");
  }

  @Override
  public String toString() {
    return name + " (d=" + duration + (data.isEmpty() ? "" : "; " + data) + ")";
  }
}
