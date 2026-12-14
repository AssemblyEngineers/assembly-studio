package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.MemberValue;
import org.junit.jupiter.api.Test;

/// The text of a list of whole numbers, as a builder types it into the Inspector. The field sends a
/// JSON array of integers, whose entries the engine and the extension judge, not the field.
class IntegersFieldTest {
  private static MemberValue.IntegersValue list(Long... values) {
    return new MemberValue.IntegersValue(List.of(values));
  }

  // Plant: requiring the brackets refuses "3, 0"; dropping the sign refuses "-1".
  @Test
  void readsAListWithOrWithoutItsBrackets() {
    assertEquals(list(3L, 0L, 5L), ValueControl.integers("[3, 0, 5]"));
    assertEquals(list(3L, 0L), ValueControl.integers(" 3,0 "));
    assertEquals(list(), ValueControl.integers("[]"));
    assertEquals(list(), ValueControl.integers(""));
    // A negative entry is a whole number; the extension's stop says why it cannot be used.
    assertEquals(list(-1L), ValueControl.integers("[-1]"));
    assertEquals(list(Long.MAX_VALUE), ValueControl.integers("[" + Long.MAX_VALUE + "]"));
  }

  // Plant: accepting anything Long.parseLong takes lets "+3" through; skipping the overflow catch
  // throws instead of refusing.
  @Test
  void refusesWhatIsNotAListOfWholeNumbers() {
    for (var text :
        List.of(
            "[3, x]", "[3,]", "[,3]", "[1.5]", "[+3]", "[3", "3]", "[[3]]", "9223372036854775808"))
      assertNull(ValueControl.integers(text), text);
  }

  // Plant: printing the list as text sends a string the engine refuses.
  @Test
  void printsAsAJsonArrayOfIntegers() {
    assertEquals("[2,3]", Json.encode(list(2L, 3L).toJson()));
  }
}
