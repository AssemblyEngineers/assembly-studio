package org.assemblyengine.studio.lsp;

final class LspValues {
  private LspValues() {}

  // JSON decimals are distinct from integers even when their numeric values are equal.
  static int integer(Object value) {
    if (!(value instanceof Long number) || number < Integer.MIN_VALUE || number > Integer.MAX_VALUE)
      throw new IllegalArgumentException("Invalid integer");
    return number.intValue();
  }
}
