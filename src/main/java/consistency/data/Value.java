package consistency.data;

import java.math.BigDecimal;

/**
 * A data value: a number (integer and float attributes) or a symbol (enumeration attributes).
 *
 * @param number the number, or null for a symbol
 * @param symbol the symbol, or null for a number
 */
public record Value(BigDecimal number, String symbol) {

  public Value {
    if ((number == null) == (symbol == null)) {
      throw new IllegalArgumentException("a value is either a number or a symbol");
    }
  }

  public static Value of(BigDecimal number) {
    return new Value(number, null);
  }

  public static Value of(String symbol) {
    return new Value(null, symbol);
  }

  public boolean isNumber() {
    return number != null;
  }

  @Override
  public String toString() {
    return isNumber() ? number.stripTrailingZeros().toPlainString() : symbol;
  }
}
