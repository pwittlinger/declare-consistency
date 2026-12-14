package consistency.declare;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

class DeclParserTest {

  private static DeclareModel parse(String... lines) {
    return DeclParser.parse(List.of(lines));
  }

  @Test
  void parsesSampleModel() throws Exception {
    DeclareModel model = DeclParser.parse(Path.of("input/declare/a20g6_7_timed_parsed.decl"));
    assertEquals(13, model.activities().size());
    assertEquals(7, model.constraints().size());
    assertEquals(List.of("categorical"), model.bindings().get("ActivityO"));
    assertEquals(Attribute.Type.INTEGER, model.attributes().get("integer").type());
    assertEquals(List.of("c1", "c2", "c3"), model.attributes().get("categorical").values());

    // Line 34: the activity names in the window suffix (F/O) are not N/T and are ignored.
    DeclareConstraint last = model.constraints().get(6);
    assertEquals(DeclareTemplate.RESPONSE, last.template());
    assertEquals("ActivityN", last.activation());
    assertEquals("ActivityT", last.target());
    assertEquals(new TimeWindow(0, 100), last.activationWindow());
    assertEquals(new TimeWindow(2, 5), last.targetWindow());
  }

  @Test
  void shortFormatGivesTargetWindowOnly() {
    // Regression: the original assignTimeConditions crashed on "2,5,h" (parsed "h" as a number).
    DeclareConstraint c = parse("activity A", "activity B", "Response[A, B] | | | 2,5,h").constraints().get(0);
    assertNull(c.activationWindow());
    assertEquals(new TimeWindow(2, 5), c.targetWindow());
  }

  @Test
  void shortFormatWithoutSpaceAndLongSingleSegment() {
    DeclareModel m = parse("activity A", "activity B",
        "Not Response[A, B] | | |2,5,h",
        "Response[A, B] | | | B,1,3,h");
    assertEquals(new TimeWindow(2, 5), m.constraints().get(0).targetWindow());
    assertEquals(new TimeWindow(1, 3), m.constraints().get(1).targetWindow());
    assertNull(m.constraints().get(1).activationWindow());
  }

  @Test
  void untimedAndUnaryConstraints() {
    DeclareModel m = parse("activity A", "activity B",
        "Response[A, B] | | |",
        "Response[A, B]",
        "Existence[A] | | A,0,100,h",
        "Absence[B] | |");
    assertNull(m.constraints().get(0).targetWindow());
    assertNull(m.constraints().get(1).targetWindow());
    assertEquals(new TimeWindow(0, 100), m.constraints().get(2).activationWindow());
    assertNull(m.constraints().get(3).activationWindow());
  }

  @Test
  void precedenceIsActivatedBySecondArgument() {
    DeclareConstraint c = parse("activity F", "activity O", "Precedence[F, O] | | | 2,5,h").constraints().get(0);
    assertEquals("O", c.activation());
    assertEquals("F", c.target());
  }

  private static final String[] DATA_HEADER = {"activity A", "bind A: x", "activity B", "bind B: x, cat",
      "x: integer between 0 and 100", "cat: c1, c2, c3"};

  private static DeclareModel parseWithData(String... constraints) {
    List<String> lines = new java.util.ArrayList<>(List.of(DATA_HEADER));
    lines.addAll(List.of(constraints));
    return DeclParser.parse(lines);
  }

  @Test
  void parsesDataConditions() {
    DeclareConstraint c = parseWithData("Response[A, B] |A.x > 3 |T.cat in (c1, c2) and T.x <= 7 | 2,5,h")
        .constraints().get(0);
    assertEquals("A.x > 3", c.activationCondition().text());
    assertEquals("x > 3", c.activationCondition().display());
    assertEquals("cat in (c1, c2) and x <= 7", c.targetCondition().display());
    assertTrue(c.hasDataConditions());
    assertEquals(new TimeWindow(2, 5), c.targetWindow());

    // Precedence[B, A] is activated by A: the first condition is about A, the second about B.
    DeclareConstraint p = parseWithData("Precedence[B, A] |A.x < 3 |T.cat is c2 |").constraints().get(0);
    assertEquals("A", p.activation());
    assertEquals("cat is c2", p.targetCondition().display());

    DeclareConstraint unary = parseWithData("Existence[B] |A.cat is not c3 | 0,10,h").constraints().get(0);
    assertEquals("cat is not c3", unary.activationCondition().display());
    assertNull(unary.targetCondition());
  }

  @Test
  void rejectsConditionsThatDoNotFitTheModel() {
    String[] bad = {
        "Response[A, B] |A.cat is c1 | |",           // cat is not bound to A
        "Response[A, B] |A.y > 1 | |",               // unknown attribute
        "Response[B, A] |A.cat is c4 | |",           // not a value of cat
        "Response[B, A] |A.cat < c2 | |",            // order on an enumeration
        "Response[B, A] |A.x is c1 | |",             // symbol for a number
        "Response[A, B] |T.x > 1 | |",               // the activation condition must use A.
        "Response[A, B] | |T.x > A.x |",             // relating activation and target is not supported
        "Response[A, B] |A.x > | |",                 // syntax
        "Response[A, B] |x > 3 | |"};                // missing prefix
    for (String line : bad) {
      assertThrows(DeclParseException.class, () -> parseWithData(line), line);
    }
  }

  @Test
  void rejectsBadInput() {
    assertThrows(DeclParseException.class, () -> parse("activity A", "Response[A, B] | | | 2,5,h"));
    assertThrows(DeclParseException.class, () -> parse("activity A", "activity B", "Reponse[A, B] | | | 2,5,h"));
    assertThrows(DeclParseException.class, () -> parse("activity A", "activity B", "Response[A, B] | | | 2,5,min"));
    assertThrows(DeclParseException.class, () -> parse("activity A", "activity B", "Response[A, B] | | | 5,2,h"));
    assertThrows(DeclParseException.class, () -> parse("activity A", "Existence[A, A] | |"));
    assertThrows(DeclParseException.class, () -> parse("activity A", "something odd"));
  }
}
