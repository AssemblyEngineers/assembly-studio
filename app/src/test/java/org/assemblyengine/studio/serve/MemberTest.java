package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

final class MemberTest {
  @Test
  void writtenValueAndRangeDoNotDefineTheDeclaration() {
    var original = level(3, 2);
    assertTrue(original.sameDeclarationAs(level(8, 2)));
    assertTrue(original.sameDeclarationAs(level(3, 7)));
    assertTrue(
        original.sameDeclarationAs(
            new Member("level", MemberType.INTEGER, true, List.of(), List.of(), Optional.empty())));
  }

  @Test
  void nameTypePresenceAndChoiceOrderDefineTheDeclaration() {
    var words = List.of("high", "low");
    var original = new Member("limit", MemberType.CHOICE, true, words, List.of(), Optional.empty());
    assertFalse(
        original.sameDeclarationAs(
            new Member("bound", MemberType.CHOICE, true, words, List.of(), Optional.empty())));
    assertFalse(
        level(3, 2)
            .sameDeclarationAs(
                new Member(
                    "level", MemberType.NUMBER, true, List.of(), List.of(), Optional.empty())));
    assertFalse(
        original.sameDeclarationAs(
            new Member("limit", MemberType.CHOICE, false, words, List.of(), Optional.empty())));
    assertFalse(
        original.sameDeclarationAs(
            new Member(
                "limit", MemberType.CHOICE, true, words.reversed(), List.of(), Optional.empty())));
  }

  @Test
  void recordFieldsAndTheirOrderDefineTheDeclaration() {
    var low = new Member.Field("low", MemberType.INTEGER, true, List.of());
    var high = new Member.Field("high", MemberType.INTEGER, true, List.of());
    var fields = List.of(low, high);
    var original = limits(fields);
    assertTrue(original.sameDeclarationAs(limits(fields)));
    assertFalse(original.sameDeclarationAs(limits(fields.reversed())));
    assertFalse(
        original.sameDeclarationAs(
            limits(List.of(low, new Member.Field("high", MemberType.INTEGER, false, List.of())))));
  }

  private static Member level(int value, int line) {
    var range =
        new WorkspaceEdit.Range(
            new WorkspaceEdit.Position(line, 8), new WorkspaceEdit.Position(line, 9));
    return new Member(
        "level",
        MemberType.INTEGER,
        true,
        List.of(),
        List.of(),
        Optional.of(new Member.Written(new MemberValue.IntegerValue(value), range)));
  }

  private static Member limits(List<Member.Field> fields) {
    return new Member("limits", MemberType.RECORDS, false, List.of(), fields, Optional.empty());
  }
}
