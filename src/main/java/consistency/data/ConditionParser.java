package consistency.data;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import consistency.data.Condition.And;
import consistency.data.Condition.Comparison;
import consistency.data.Condition.Const;
import consistency.data.Condition.Not;
import consistency.data.Condition.Operator;
import consistency.data.Condition.Or;

/**
 * Parser for the data conditions of .decl files, ported from the provided
 * {@code java/formula/FormulaParser} (same grammar and keywords). Unlike the original it builds the
 * {@link Condition} directly: {@code is}, {@code in}, {@code implies}, {@code iff}, {@code xor},
 * {@code nand} and {@code nor} are rewritten with and/or/not, and plain variables are rejected.
 *
 * <pre>
 *   iff      := implies (("iff" | "&lt;-&gt;") implies)*
 *   implies  := disj (("implies" | "-&gt;") implies)?          right-associative
 *   disj     := xor (("or" | "|" | "||" | "nor") xor)*
 *   xor      := conj ("xor" conj)*
 *   conj     := unary (("and" | "&amp;" | "&amp;&amp;" | "nand") unary)*
 *   unary    := ("not" | "!" | "~") unary | primary
 *   primary  := "(" iff ")" | ("nand" | "nor") "(" iff ("," iff)* ")" | "true" | "false" | atom
 *   atom     := ATTR cmp value | ATTR "is" ["not"] value | ATTR ["not"] "in" list
 *   ATTR     := ("A" | "T") "." IDENT
 *   cmp      := "&gt;" | "&gt;=" | "&lt;" | "&lt;=" | "=" | "==" | "!=" | "&lt;&gt;"
 *   list     := "(" value ("," value)* ")" | value ("," value)*
 * </pre>
 *
 * In a .decl line "|" separates the fields, so there conditions use the words and/or/not.
 */
public final class ConditionParser {

  private static final Pattern TOKEN_PATTERN = Pattern.compile(
      "(?<ws>\\s+)"
      + "|(?<attr>[A-Za-z_][A-Za-z0-9_]*\\.[A-Za-z_][A-Za-z0-9_]*)"
      + "|(?<number>-?\\d+(?:\\.\\d+)?)"
      + "|(?<op><->|->|<=|>=|!=|<>|==|&&|\\|\\||[=<>&|!~(),])"
      + "|(?<ident>[A-Za-z_][A-Za-z0-9_]*)");

  private static final Set<String> KEYWORDS = Set.of(
      "and", "or", "not", "xor", "nand", "nor", "implies", "iff", "is", "in", "true", "false");
  private static final Map<String, Operator> COMPARISON_OPERATORS = Map.of(
      ">", Operator.GT, ">=", Operator.GE, "<", Operator.LT, "<=", Operator.LE,
      "=", Operator.EQ, "==", Operator.EQ, "!=", Operator.NE, "<>", Operator.NE);

  private record Token(String kind, String text, int position) {
    /** Lower-case text for words, so "AND" and "and" are the same keyword; null for everything else. */
    String word() {
      return kind.equals("ident") ? text.toLowerCase(Locale.ROOT) : null;
    }
  }

  private final String text;
  private final String scope;
  private final List<Token> tokens;
  private int index = 0;

  private ConditionParser(String text, String scope) {
    this.text = text;
    this.scope = scope;
    this.tokens = tokenize(text);
  }

  /**
   * Parses a condition whose attributes all belong to one event.
   *
   * @param scope the prefix every attribute must have: {@code A} (activation) or {@code T} (target)
   * @throws ConditionParseException on syntax errors and on attributes with another prefix
   */
  public static Condition parse(String text, String scope) {
    return new ConditionParser(text, scope.toUpperCase(Locale.ROOT)).parseAll();
  }

  private static List<Token> tokenize(String text) {
    List<Token> tokens = new ArrayList<>();
    Matcher matcher = TOKEN_PATTERN.matcher(text);
    int position = 0;
    while (position < text.length()) {
      matcher.region(position, text.length());
      if (!matcher.lookingAt()) {
        throw new ConditionParseException("unexpected character '" + text.charAt(position) + "' at position "
            + position + " in '" + text + "'");
      }
      for (String kind : List.of("attr", "number", "op", "ident")) {
        if (matcher.group(kind) != null) {
          tokens.add(new Token(kind, matcher.group(), position));
        }
      }
      position = matcher.end();
    }
    tokens.add(new Token("end", "", text.length()));
    return tokens;
  }

  // --- token helpers -------------------------------------------------------------------------

  private Token peek(int offset) {
    return tokens.get(Math.min(index + offset, tokens.size() - 1));
  }

  private Token peek() {
    return peek(0);
  }

  private Token advance() {
    Token token = peek();
    index++;
    return token;
  }

  private boolean atKeyword(int offset, String... words) {
    String word = peek(offset).word();
    return word != null && List.of(words).contains(word);
  }

  private boolean atKeyword(String... words) {
    return atKeyword(0, words);
  }

  private boolean atOp(int offset, String... ops) {
    Token token = peek(offset);
    return token.kind().equals("op") && List.of(ops).contains(token.text());
  }

  private boolean atOp(String... ops) {
    return atOp(0, ops);
  }

  private void expectOp(String op) {
    if (!atOp(op)) {
      throw error("expected '" + op + "'");
    }
    advance();
  }

  private ConditionParseException error(String message) {
    Token token = peek();
    String found = token.text().isEmpty() ? "end of input" : token.text();
    return new ConditionParseException(message + ", found '" + found + "' at position " + token.position()
        + " in '" + text + "'");
  }

  // --- grammar -------------------------------------------------------------------------------

  private Condition parseAll() {
    Condition condition = parseIff();
    if (!peek().kind().equals("end")) {
      throw error("unexpected trailing input");
    }
    return condition;
  }

  private Condition parseIff() {
    Condition left = parseImplies();
    while (atKeyword("iff") || atOp("<->")) {
      advance();
      Condition right = parseImplies();
      left = or(and(left, right), and(not(left), not(right)));
    }
    return left;
  }

  private Condition parseImplies() {
    Condition left = parseDisj();
    if (atKeyword("implies") || atOp("->")) {
      advance();
      return or(not(left), parseImplies());
    }
    return left;
  }

  private Condition parseDisj() {
    Condition left = parseXor();
    while (atKeyword("or", "nor") || atOp("|", "||")) {
      boolean isNor = atKeyword("nor");
      advance();
      Condition right = parseXor();
      left = isNor ? not(or(left, right)) : or(left, right);
    }
    return left;
  }

  private Condition parseXor() {
    Condition left = parseConj();
    while (atKeyword("xor")) {
      advance();
      Condition right = parseConj();
      left = or(and(left, not(right)), and(not(left), right));
    }
    return left;
  }

  private Condition parseConj() {
    Condition left = parseUnary();
    // With a left operand already there, "nand" is the infix one, even when "(" follows it.
    while (atKeyword("and", "nand") || atOp("&", "&&")) {
      boolean isNand = atKeyword("nand");
      advance();
      Condition right = parseUnary();
      left = isNand ? not(and(left, right)) : and(left, right);
    }
    return left;
  }

  private Condition parseUnary() {
    if (atKeyword("not") || atOp("!", "~")) {
      advance();
      return not(parseUnary());
    }
    return parsePrimary();
  }

  private Condition parsePrimary() {
    Token token = peek();
    if (atOp("(")) {
      advance();
      Condition condition = parseIff();
      expectOp(")");
      return condition;
    }
    if (atKeyword("nand", "nor") && atOp(1, "(")) {
      boolean isNand = token.word().equals("nand");
      advance();
      advance();
      List<Condition> operands = new ArrayList<>();
      operands.add(parseIff());
      while (atOp(",")) {
        advance();
        operands.add(parseIff());
      }
      expectOp(")");
      return not(isNand ? new And(operands) : new Or(operands));
    }
    if (atKeyword("true", "false")) {
      advance();
      return new Const(token.word().equals("true"));
    }
    if (token.kind().equals("attr")) {
      return parseComparison();
    }
    if (token.kind().equals("ident") && !KEYWORDS.contains(token.word())) {
      throw error("expected " + scope + ".<attribute>");
    }
    throw error("expected a condition or '('");
  }

  private Condition parseComparison() {
    Token token = advance();
    String[] parts = token.text().split("\\.", 2);
    if (!parts[0].equalsIgnoreCase(scope)) {
      throw new ConditionParseException("'" + token.text() + "' in '" + text + "': this condition can only use "
          + scope + ".<attribute> (" + (scope.equals("A") ? "the activation" : "the target") + " event)"
          + (parts[0].equalsIgnoreCase("A") || parts[0].equalsIgnoreCase("T")
              ? "; conditions relating the activation and the target are not supported" : ""));
    }
    String attribute = parts[1];

    if (peek().kind().equals("op") && COMPARISON_OPERATORS.containsKey(peek().text())) {
      Operator operator = COMPARISON_OPERATORS.get(advance().text());
      return new Comparison(attribute, operator, parseValue());
    }
    if (atKeyword("is")) {
      advance();
      Operator operator = Operator.EQ;
      if (atKeyword("not")) {
        advance();
        operator = Operator.NE;
      }
      return new Comparison(attribute, operator, parseValue());
    }
    if (atKeyword("in") || (atKeyword("not") && atKeyword(1, "in"))) {
      boolean in = true;
      if (atKeyword("not")) {
        advance();
        in = false;
      }
      advance();
      // in (v1, v2) is v1 or v2; not in (v1, v2) is neither v1 nor v2
      List<Condition> perValue = new ArrayList<>();
      for (Value v : parseList()) {
        perValue.add(new Comparison(attribute, in ? Operator.EQ : Operator.NE, v));
      }
      return in ? or(perValue) : and(perValue);
    }
    throw error("expected a comparison after " + token.text());
  }

  private Value parseValue() {
    Token token = peek();
    if (token.kind().equals("number")) {
      advance();
      return Value.of(new BigDecimal(token.text()));
    }
    if (token.kind().equals("ident") && !KEYWORDS.contains(token.word())) {
      advance();
      return Value.of(token.text());
    }
    throw error("expected a value");
  }

  private boolean atListValue(int offset) {
    Token token = peek(offset);
    return token.kind().equals("number") || (token.kind().equals("ident") && !KEYWORDS.contains(token.word()));
  }

  private List<Value> parseList() {
    Set<Value> values = new LinkedHashSet<>();
    if (atOp("(")) {
      advance();
      values.add(parseValue());
      while (atOp(",")) {
        advance();
        values.add(parseValue());
      }
      expectOp(")");
    } else {
      values.add(parseValue());
      while (atOp(",") && atListValue(1)) {
        advance();
        values.add(parseValue());
      }
    }
    return List.copyOf(values);
  }

  // --- builders ------------------------------------------------------------------------------

  private static Condition not(Condition c) {
    if (c instanceof Not n) {
      return n.operand();
    }
    if (c instanceof Const k) {
      return new Const(!k.value());
    }
    return new Not(c);
  }

  private static Condition and(Condition... cs) {
    return and(List.of(cs));
  }

  private static Condition and(List<Condition> cs) {
    List<Condition> operands = new ArrayList<>();
    for (Condition c : cs) {
      if (c instanceof And a) {
        operands.addAll(a.operands());
      } else {
        operands.add(c);
      }
    }
    return operands.size() == 1 ? operands.get(0) : new And(operands);
  }

  private static Condition or(Condition... cs) {
    return or(List.of(cs));
  }

  private static Condition or(List<Condition> cs) {
    List<Condition> operands = new ArrayList<>();
    for (Condition c : cs) {
      if (c instanceof Or o) {
        operands.addAll(o.operands());
      } else {
        operands.add(c);
      }
    }
    return operands.size() == 1 ? operands.get(0) : new Or(operands);
  }
}
