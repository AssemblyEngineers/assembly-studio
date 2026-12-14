package org.assemblyengine.studio.shapes;

import static org.assemblyengine.studio.shapes.AddressFixtures.areas;
import static org.assemblyengine.studio.shapes.AddressFixtures.height;
import static org.assemblyengine.studio.shapes.AddressFixtures.reply;
import static org.assemblyengine.studio.shapes.AddressFixtures.span;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.junit.jupiter.api.Test;

class AddressChangesOrderTest {
  @Test
  void currentMembersAppearInDeclarationOrderBeforeRemovedMembers() {
    var obsolete =
        new Member(
            "obsolete", MemberType.INTEGER, false, List.of(), List.of(), height(3).written());
    var before = reply("grade", areas(span(4, 10)), obsolete, height(1));
    var after = reply("grade", height(2), areas(span(5, 11)));
    var changes =
        AddressChanges.compare(Map.of("grade", before), Map.of("grade", after), name -> true);

    assertEquals(
        List.of("Height", "Area 1", "Obsolete"),
        changes.stream().map(AddressChanges.Change::address).toList());
    assertEquals(
        List.of(
            AddressChanges.Kind.CHANGED, AddressChanges.Kind.CHANGED, AddressChanges.Kind.REMOVED),
        changes.stream().map(AddressChanges.Change::kind).toList());
  }
}
