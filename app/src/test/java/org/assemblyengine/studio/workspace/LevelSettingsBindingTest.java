package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.api.Jobs.Box;
import org.assemblyengine.studio.api.Jobs.Cell;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.shapes.AddressFixtures;
import org.junit.jupiter.api.Test;

class LevelSettingsBindingTest {
  private static final Retained CURRENT = new Retained(5, "w5", Map.of("grade.ae", 7), false);
  private static final List<Box> PROTECTIONS =
      List.of(new Box(new Cell(1, -7, 2), new Cell(3, -5, 4)));

  @Test
  void theSelectedComponentGetsEffectiveScalarsInTheirOriginalSpelling() {
    var binding = new LevelSettingsBinding();
    var selected = members();
    var settings = settings(CURRENT);
    var bound = binding.resolve("terrain", "grade", selected, settings).orElseThrow();
    assertEquals(Map.of("height", "15", "slope", "2/7", "shore", "hold"), bound.members());
    assertEquals(Map.of("grading", Map.of("interval", "3")), bound.groups());
    assertEquals(Optional.empty(), bound.protections());
    assertSame(bound, binding.resolve("terrain", "grade", selected, settings).orElseThrow());
    assertTrue(binding.resolve("road", "grade", selected, settings).isEmpty());
    assertTrue(binding.resolve("terrain", "other", selected, settings).isEmpty());
  }

  @Test
  void aLaterReplyMustMatchTheCompileSnapshotAndTextRevisions() {
    var binding = new LevelSettingsBinding();
    var selected = members();
    assertEquals(
        Optional.of(PROTECTIONS),
        binding
            .resolve("terrain", "grade", selected, settings(CURRENT, PROTECTIONS))
            .orElseThrow()
            .protections());
    for (var other :
        List.of(
            new Retained(6, "w5", CURRENT.versions(), false),
            new Retained(5, "w6", CURRENT.versions(), false),
            new Retained(5, "w5", Map.of("grade.ae", 8), false))) {
      assertTrue(
          binding.resolve("terrain", "grade", selected, settings(other, PROTECTIONS)).isEmpty());
    }
  }

  @Test
  void freshMatchingRepliesCanEstablishKnownAbsence() {
    var binding = new LevelSettingsBinding();
    var bound = binding.resolve("terrain", "grade", members(), settings(CURRENT, List.of()));
    assertEquals(Optional.of(List.of()), bound.orElseThrow().protections());
  }

  @Test
  void stalenessOfEitherReplyMakesProtectionsUnknownEvenAtTheSameRevision() {
    var stale = new Retained(CURRENT.compile(), CURRENT.snapshot(), CURRENT.versions(), true);
    var binding = new LevelSettingsBinding();
    var fresh =
        binding
            .resolve("terrain", "grade", members(), settings(CURRENT, PROTECTIONS))
            .orElseThrow();
    var staleSite =
        binding.resolve("terrain", "grade", members(), settings(stale, PROTECTIONS)).orElseThrow();
    var staleMembers =
        binding
            .resolve("terrain", "grade", members(stale), settings(CURRENT, List.of()))
            .orElseThrow();
    assertEquals(Optional.empty(), staleSite.protections());
    assertEquals(Optional.empty(), staleMembers.protections());
    assertEquals(fresh.groups(), staleSite.groups());
    assertEquals(fresh.members(), staleMembers.members());
  }

  private static WorkspaceClient.Members members() {
    return members(CURRENT);
  }

  private static WorkspaceClient.Members members(Retained revision) {
    return new WorkspaceClient.Members(
        revision,
        new WorkspaceClient.ElementRef("grade", "pad", "terrain"),
        List.of(
            AddressFixtures.height(15),
            AddressFixtures.areas(),
            unset("slope", MemberType.NUMBER),
            unset("shore", MemberType.CHOICE),
            unset("other", MemberType.INTEGER)),
        Map.of(),
        Map.of(
            "height", facts(new MemberValue.IntegerValue(1), new MemberValue.IntegerValue(10)),
            "slope", facts(new MemberValue.NumberValue("1/4"), new MemberValue.NumberValue("2/7")),
            "shore", facts(new MemberValue.TextValue("hold"), null)),
        List.of());
  }

  private static Member unset(String name, MemberType type) {
    return new Member(name, type, false, List.of(), List.of(), Optional.empty());
  }

  private static WorkspaceClient.MemberFacts facts(MemberValue fallback, MemberValue inherited) {
    var none = Optional.<String>empty();
    return new WorkspaceClient.MemberFacts(
        none,
        none,
        none,
        none,
        Optional.of(fallback),
        none,
        Optional.empty(),
        Optional.empty(),
        List.of(),
        Map.of(),
        none,
        none,
        Optional.ofNullable(inherited),
        Optional.empty(),
        Optional.empty(),
        false);
  }

  private static WorkspaceClient.Settings settings(Retained revision) {
    return new WorkspaceClient.Settings(
        revision, List.of(group("grading", "terrain"), group("road", "road")));
  }

  private static WorkspaceClient.Settings settings(Retained revision, List<Box> protections) {
    return new WorkspaceClient.Settings(
        revision, settings(revision).groups(), Optional.of(protections));
  }

  private static WorkspaceClient.SettingsGroup group(String name, String component) {
    var interval =
        new WorkspaceClient.SettingValue(
            Optional.of(new MemberValue.IntegerValue(3)), WorkspaceClient.ValueSource.DEFAULT);
    return new WorkspaceClient.SettingsGroup(
        name,
        component,
        List.of(),
        Optional.empty(),
        Map.of(),
        List.of(),
        Map.of("interval", interval),
        true);
  }
}
