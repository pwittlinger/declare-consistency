package consistency.assignment;

/** One way of executing an activity: on {@code resource}, taking {@code duration} hours. */
public record ResourceOption(String resource, long duration) {

  public ResourceOption {
    if (duration < 0) {
      throw new IllegalArgumentException("Negative duration " + duration + " for resource " + resource);
    }
  }
}
