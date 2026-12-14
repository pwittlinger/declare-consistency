package consistency.grouping;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import consistency.data.Condition;
import consistency.data.DataCondition;
import consistency.data.Value;
import consistency.declare.Attribute;

class DataClassesTest {

  private static final Map<String, Attribute> DOMAINS = Map.of(
      "n", Attribute.numeric("n", Attribute.Type.INTEGER, 0, 100),
      "f", Attribute.numeric("f", Attribute.Type.FLOAT, 0, 1),
      "cat", Attribute.enumeration("cat", List.of("c1", "c2", "c3")));

  private static DataCondition c(String text) {
    return DataCondition.parse(text, "A");
  }

  private static DataClasses classes(DataCondition... conditions) {
    return DataClasses.of("X", java.util.Arrays.stream(conditions).map(DataCondition::formula).toList(),
        List.of("n", "f", "cat"), DOMAINS);
  }

  private static List<String> values(Attribute a, String... constants) {
    Set<BigDecimal> cs = new java.util.TreeSet<>();
    for (String k : constants) {
      cs.add(new BigDecimal(k));
    }
    return DataClasses.representatives(a, cs).stream().map(Value::toString).toList();
  }

  @Test
  void representativesCoverEveryPieceOfTheDomain() {
    assertEquals(List.of("0", "1", "5", "6", "100"), values(DOMAINS.get("n"), "5"));
    // non-integer constants split an integer domain without being values themselves
    assertEquals(List.of("0", "1", "3", "8", "100"), values(DOMAINS.get("n"), "2.5", "7.5"));
    // nothing fits strictly between 5 and 6 for integers
    assertEquals(List.of("0", "1", "5", "6", "7", "100"), values(DOMAINS.get("n"), "5", "6"));
    // constants outside the domain do not matter
    assertEquals(List.of("0", "1", "100"), values(DOMAINS.get("n"), "-3", "200"));
    assertEquals(List.of("0", "0.25", "0.5", "0.55", "0.6", "0.8", "1"), values(DOMAINS.get("f"), "0.5", "0.6"));
    assertEquals(List.of("c1", "c2", "c3"), values(DOMAINS.get("cat")));
  }

  @Test
  void classesSeparateEveryCombinationOfOutcomes() {
    DataCondition big = c("A.n > 50");
    DataCondition c1 = c("A.cat is c1");
    DataClasses dc = classes(big, c1);
    assertEquals(4, dc.size());
    for (DataClasses.DataClass k : dc.classes()) {
      assertEquals(Set.of("n", "cat"), k.example().keySet());
    }
    assertEquals(2, dc.where(big).cardinality());
    assertEquals(4, dc.where(null).cardinality());
  }

  @Test
  void equivalenceAndImplicationWithinTheDomain() {
    DataCondition gt5 = c("A.n > 5");
    DataCondition ge6 = c("A.n >= 6");
    DataCondition between = c("A.n > 2.5 and A.n < 3.5");
    DataCondition three = c("A.n = 3");
    DataCondition all = c("A.n >= 0 or A.f > 0.5");
    DataCondition none = c("A.n > 100");
    DataCondition inSet = c("A.cat in (c1, c2)");
    DataCondition notC3 = c("A.cat is not c3");
    DataClasses dc = classes(gt5, ge6, between, three, all, none, inSet, notC3);

    assertEquals(dc.where(gt5), dc.where(ge6));
    assertEquals(dc.where(between), dc.where(three));
    assertEquals(dc.where(inSet), dc.where(notC3));
    assertTrue(dc.alwaysHolds(all));
    assertTrue(dc.where(none).isEmpty());
  }

  @Test
  void activityWithoutConditionsHasOneClass() {
    DataClasses dc = DataClasses.of("X", List.<Condition>of(), List.of("n"), DOMAINS);
    assertEquals(1, dc.size());
    assertEquals("", dc.classes().get(0).exampleText());
  }
}
