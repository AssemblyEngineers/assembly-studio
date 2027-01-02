package org.assemblyengine.studio.workspace.inspector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import org.assemblyengine.studio.forms.MemberPresentation;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.ServeError;
import org.junit.jupiter.api.Test;

/// A refused value names the field whose id the engine could not read.
class MalformedIdTest {
  @Test
  void namesTheRowAndTheFieldOfTheFirstMalformedId() {
    assertEquals(
        "Extra 2: Block must be a resource id, such as minecraft:stone.",
        inRows("minecraft:stone", "Oak Planks", "stone"));
    assertEquals("Extra 1: Block must be a resource id, such as minecraft:stone.", inRows("stone"));
  }

  @Test
  void saysNothingAboutWellFormedIds() {
    assertNull(inRows("minecraft:stone", "other:no_such_block"));
  }

  @Test
  void speaksOfTheSettingItselfWhenThatIsTheId() {
    assertEquals(
        "It must be a resource id, such as minecraft:stone.",
        MalformedId.in(
            text("Stone"), member(MemberType.RESOURCE_ID), MemberPresentation::fallback));
  }

  @Test
  void leavesTextOfAnotherTypeAlone() {
    assertNull(
        MalformedId.in(text("Stone"), member(MemberType.SLOT), MemberPresentation::fallback));
  }

  @Test
  void explainsOnlyARefusedValue() {
    var refused = ServeError.of(new ServeRefusal(-32602, "Invalid value", Map.of()));
    var explained =
        assertInstanceOf(
            MalformedId.class, MalformedId.explain(new CompletionException(refused), "Why."));
    assertEquals("Why.", explained.sentence());
    assertSame(refused, explained.refusal());

    var modified = ServeError.of(new ServeRefusal(-32801, "Content modified", Map.of()));
    assertSame(modified, MalformedId.explain(modified, "Why."));
  }

  private static String inRows(String... blocks) {
    var rows = new ArrayList<Map<String, MemberValue>>();
    for (var block : blocks) rows.add(Map.of("block", text(block), "note", text("Any Text")));
    return MalformedId.in(
        new MemberValue.RecordsValue(rows),
        member(MemberType.RECORDS),
        MemberPresentation::fallback);
  }

  private static MemberValue text(String text) {
    return new MemberValue.TextValue(text);
  }

  private static Member member(MemberType type) {
    var fields =
        type == MemberType.RECORDS
            ? List.of(
                new Member.Field("note", MemberType.SLOT, false, List.of()),
                new Member.Field("block", MemberType.RESOURCE_ID, true, List.of()))
            : List.<Member.Field>of();
    return new Member("extras", type, false, List.of(), fields, Optional.empty());
  }
}
