package consistency.data;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.util.Map;

import org.junit.jupiter.api.Test;

class ConditionParserTest {

  private static boolean holds(String condition, int x, String cat) {
    return ConditionParser.parse(condition, "A")
        .holds(Map.of("x", Value.of(BigDecimal.valueOf(x)), "cat", Value.of(cat)));
  }

  @Test
  void comparisonsAndSetOperators() {
    assertTrue(holds("A.x > 5", 6, "c1"));
    assertFalse(holds("A.x > 5", 5, "c1"));
    assertTrue(holds("A.x >= 5 and A.x <= 5", 5, "c1"));
    assertTrue(holds("A.x == 5", 5, "c1"));
    assertTrue(holds("A.x <> 5", 4, "c1"));
    assertTrue(holds("A.cat is c2", 0, "c2"));
    assertTrue(holds("A.cat is not c2", 0, "c1"));
    assertTrue(holds("A.cat in (c1, c3)", 0, "c3"));
    assertFalse(holds("A.cat not in (c1, c3)", 0, "c3"));
    assertTrue(holds("A.cat in c1, c2", 0, "c2"));
  }

  @Test
  void booleanStructureAndPrecedence() {
    // and binds tighter than or
    assertTrue(holds("A.x > 50 or A.x < 10 and A.cat is c1", 60, "c2"));
    assertFalse(holds("(A.x > 50 or A.x < 10) and A.cat is c1", 60, "c2"));
    assertTrue(holds("not A.x > 50", 10, "c1"));
    assertTrue(holds("A.x > 50 implies A.cat is c1", 10, "c2"));
    assertFalse(holds("A.x > 50 -> A.cat is c1", 60, "c2"));
    assertTrue(holds("A.x > 50 xor A.cat is c1", 60, "c2"));
    assertFalse(holds("A.x > 50 iff A.cat is c1", 60, "c2"));
    assertFalse(holds("nand(A.x > 50, A.cat is c1)", 60, "c1"));
    assertTrue(holds("A.x > 50 NOR A.cat is c1", 10, "c2"));
    assertTrue(holds("true", 0, "c1"));
  }

  @Test
  void attributesMustUseTheScopeOfTheField() {
    assertNotNull(ConditionParser.parse("T.x > 1", "T"));
    ConditionParseException e = assertThrows(ConditionParseException.class, () -> ConditionParser.parse("T.x > 1", "A"));
    assertTrue(e.getMessage().contains("A.<attribute>"), e.getMessage());
    assertThrows(ConditionParseException.class, () -> ConditionParser.parse("ActivityA.x > 1", "A"));
    assertThrows(ConditionParseException.class, () -> ConditionParser.parse("x > 1", "A"));
  }

  @Test
  void syntaxErrors() {
    for (String bad : new String[] {"A.x >", "A.x > 5 and", "(A.x > 5", "A.x 5", "A.x > 5 5", "A.x in ()", "A.x > 5 ; "}) {
      assertThrows(ConditionParseException.class, () -> ConditionParser.parse(bad, "A"), bad);
    }
  }

  @Test
  void displayDropsThePrefixes() {
    assertEquals("x > 5 and cat in (c1, c2)", DataCondition.parse("A.x > 5 and A.cat in (c1, c2)", "A").display());
    assertEquals("x <= 2", DataCondition.parse(" T.x <= 2 ", "T").display());
  }
}
