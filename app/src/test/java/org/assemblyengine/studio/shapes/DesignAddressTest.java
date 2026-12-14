package org.assemblyengine.studio.shapes;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.junit.jupiter.api.Test;

class DesignAddressTest {
  private static final String SOURCE =
      """
      earthwork grade {
        pads = [
          { box = { min = [0, -6, 0], max = [2, -3, 2] }, level = -5 },
          # bracket noise: }] {
          { label = "😀 } ]", box = { min = [3, -6, 3], max = [5, -3, 5] }, level = -4 }
        ]
        note = "before"
      }
      """
          .replace("\n", "\r\n");

  @Test
  void resolvesMemberRecordAndFieldWithoutMiscountingNestedValuesOrUtf16() {
    var members = members();
    assertEquals(
        new DesignAddress("grade", new ShapeId("pads", 0, "box")),
        DesignAddress.finding(members, text("-6"), SOURCE));
    assertEquals(
        new DesignAddress("grade", new ShapeId("pads", 1, "level")),
        DesignAddress.finding(members, text("-4"), SOURCE));
    assertEquals(
        new DesignAddress("grade", new ShapeId("pads", 1, null)),
        DesignAddress.finding(members, text("{ label"), SOURCE));
    assertEquals(
        new DesignAddress("grade", new ShapeId("pads", -1, null)),
        DesignAddress.finding(members, text("bracket noise"), SOURCE));
    assertEquals(
        new DesignAddress("grade", new ShapeId("note", -1, null)),
        DesignAddress.finding(members, text("before"), null));
    assertEquals(
        new DesignAddress("grade", null),
        DesignAddress.finding(members, text("earthwork"), SOURCE));
    assertEquals(new DesignAddress("grade", null), DesignAddress.finding(members, null, SOURCE));
    assertEquals("Pad 2", MemberNames.address(members, new ShapeId("pads", 1, "box")));
    assertEquals(
        "Pad 2 › Pad level", MemberNames.address(members, new ShapeId("pads", 1, "level")));
  }

  private static WorkspaceClient.Members members() {
    var pads =
        new Member(
            "pads",
            MemberType.RECORDS,
            true,
            List.of(),
            List.of(
                new Member.Field("box", MemberType.BOX, true, List.of()),
                new Member.Field("level", MemberType.INTEGER, true, List.of()),
                new Member.Field("label", MemberType.DATA_FILE, false, List.of())),
            Optional.of(
                new Member.Written(
                    new MemberValue.RecordsValue(List.of(Map.of(), Map.of())),
                    new Range(
                        position(SOURCE.indexOf('[')),
                        position(SOURCE.indexOf("]\r\n  note") + 1)))));
    var note =
        new Member(
            "note",
            MemberType.DATA_FILE,
            false,
            List.of(),
            List.of(),
            Optional.of(
                new Member.Written(new MemberValue.TextValue("before"), text("\"before\""))));
    var none = Optional.<String>empty();
    var number = Optional.<MemberValue>empty();
    var level =
        new WorkspaceClient.MemberFacts(
            Optional.of("Pad level"),
            none,
            none,
            none,
            number,
            none,
            number,
            number,
            List.of(),
            Map.of(),
            Optional.of("y"),
            none,
            number,
            Optional.empty(),
            Optional.empty(),
            false);
    var presentation =
        new WorkspaceClient.MemberFacts(
            Optional.of("Pads"),
            Optional.of("Pad"),
            none,
            none,
            number,
            none,
            number,
            number,
            List.of(),
            Map.of("level", level),
            none,
            none,
            number,
            Optional.empty(),
            Optional.empty(),
            false);
    return new WorkspaceClient.Members(
        null,
        new WorkspaceClient.ElementRef("grade", "earthwork", "earthworks"),
        List.of(pads, note),
        Map.of(),
        Map.of("pads", presentation),
        List.of());
  }

  private static Range text(String part) {
    int at = SOURCE.indexOf(part);
    return new Range(position(at), position(at + part.length()));
  }

  private static Position position(int index) {
    return new Position(
        SOURCE.substring(0, index).chars().filter(c -> c == '\n').count(),
        index - SOURCE.lastIndexOf('\n', index - 1) - 1);
  }
}
