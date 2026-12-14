package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.stream.Stream;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class CanonicalJsonTest {
  @ParameterizedTest
  @MethodSource("canonicalValues")
  void acceptsCanonicalValues(String text) {
    assertDoesNotThrow(() -> CanonicalJson.requireCanonical(text, Json.parse(text)));
  }

  static Stream<String> canonicalValues() {
    return Stream.of(
        "null",
        "[-9223372036854775808,0,9223372036854775807,true,false]",
        "{\"\\n\":0,\"A\":1,\"｡\":2,\"😀\":3}",
        "{\"é\":1,\"é\":2,\"\ufdd0\":3}",
        "\"\\\"\\\\\\b\\t\\n\\f\\r\\u0000\\u001f/\u007f\u2028\u2029\"");
  }

  @ParameterizedTest
  @MethodSource("refusedValues")
  void refusesNoncanonicalOrInvalidValues(String text) {
    assertThrows(
        IllegalArgumentException.class,
        () -> CanonicalJson.requireCanonical(text, Json.parse(text)));
  }

  static Stream<String> refusedValues() {
    return Stream.of(
        " 0",
        "0\n",
        "-0",
        "1.0",
        "1e2",
        "9223372036854775808",
        "{\"😀\":1,\"｡\":2}",
        "{\"a\":1,\"a\":2}",
        "\"\\u0061\"",
        "\"\\/\"",
        "\"\\u000A\"",
        "\"\\u001F\"",
        "\"\\ud800\"",
        "\"\\udc00\"",
        "\"\\ud83d\\ude00\"");
  }
}
