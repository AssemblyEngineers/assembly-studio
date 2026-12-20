package org.assemblyengine.studio.findings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.findings.Findings.Source;
import org.junit.jupiter.api.Test;

class FindingsTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final Set<String> ALL = Set.of("error", "warning", "info");

  private static DemoSite site() {
    return DemoSite.open(ROOT.resolve("demo/sites/neotrains-east"));
  }

  private static List<String> codes(List<Finding> findings) {
    return findings.stream().map(Finding::code).toList();
  }

  @Test
  void diagnosticWithoutOptionalNameCanBeFiltered() {
    var finding =
        new Finding(
            "use.ae",
            "error",
            "AE3003",
            null,
            "unknown_read",
            "bust cannot be lowered: unknown_read.",
            "use.ae:1:8",
            null);
    assertEquals("", finding.name());
    assertEquals(List.of(finding), Findings.filter(List.of(finding), ALL, "bust"));
    assertTrue(Findings.filter(List.of(finding), ALL, "missing").isEmpty());
  }

  @Test
  void engineFindingsKeepContractFieldsAndOnlyOfferSafeLocations() {
    var valid =
        new org.assemblyengine.studio.contracts.EngineFinding(
            "AE1000", "blocked", "Problem", "plots/east.ae", 2L, 3L, "east");
    var mapped = Findings.fromEngine(List.of(valid)).getFirst();
    assertEquals(Findings.UNSPECIFIED, mapped.severity());
    assertEquals(
        new Findings.SourceLocation(Path.of("plots/east.ae"), 2, 3), mapped.sourceLocation());
    assertEquals(
        List.of(mapped), Findings.filter(List.of(mapped), Set.of(Findings.UNSPECIFIED), "problem"));
    assertTrue(Findings.filter(List.of(mapped), Set.of(Findings.ERROR), "").isEmpty());
    assertEquals(
        "{\"cause\":\"blocked\",\"code\":\"AE1000\",\"column\":3,\"line\":2,\"message\":\"Problem\",\"name\":\"east\",\"path\":\"plots/east.ae\"}",
        Findings.toJson(mapped));
    for (String path :
        List.of("../secret", "/tmp/secret", "a/../secret", "a\\secret", "C:/secret", "")) {
      var unsafe =
          new org.assemblyengine.studio.contracts.EngineFinding(
              "AE1000", "blocked", "Problem", path, 1L, 1L, null);
      assertEquals(null, Findings.fromEngine(List.of(unsafe)).getFirst().sourceLocation());
    }
    var overflow =
        new org.assemblyengine.studio.contracts.EngineFinding(
            "AE1000", "blocked", "Problem", "site.ae", Long.MAX_VALUE, 1L, null);
    assertEquals(null, Findings.fromEngine(List.of(overflow)).getFirst().sourceLocation());
    var absent =
        new org.assemblyengine.studio.contracts.EngineFinding(
            "AE1000", "blocked", "Problem", null, null, null, null);
    var withoutPlace = Findings.fromEngine(List.of(absent)).getFirst();
    assertEquals(null, withoutPlace.sourceLocation());
    assertEquals(
        "{\"cause\":\"blocked\",\"code\":\"AE1000\",\"message\":\"Problem\"}",
        Findings.toJson(withoutPlace));
  }

  @Test
  void groupsRetainTheirFindingsAfterTheSourceCollectionChanges() {
    var findings = new ArrayList<>(Findings.of(site(), Source.LIVE));
    var group = new Findings.Group("site.ae", "recorded diagnostics", findings);
    var expected = List.copyOf(findings);
    findings.clear();
    assertEquals(expected, group.findings());
    org.junit.jupiter.api.Assertions.assertThrows(
        UnsupportedOperationException.class, () -> group.findings().clear());
  }

  @Test
  void languageServerThenPlanInTheEnginesOrder() {
    var site = site();
    var all = Findings.of(site, Source.LIVE_AND_PLAN);
    assertEquals(List.of("AE3004", "AE4090", "AE7001"), codes(all));
    var groups = Findings.group(site, all);
    assertEquals(
        List.of("plots/approach.ae", "plots/yard.ae", "Saved plan"),
        groups.stream().map(Findings.Group::title).toList());
    assertEquals("1 · approach.ae", groups.getFirst().note());
    assertEquals("1 · yard.ae", groups.get(1).note());
    assertEquals("1 · saved plan result", groups.getLast().note());
    assertEquals("p-004b639a", groups.getLast().findings().getFirst().place());
  }

  @Test
  void aFileWithNoVersionIsNamedWithoutOne() {
    var members = Findings.of(site(), Source.LIVE);
    assertNotNull(members.getFirst().diagnostic());
    var title = members.getFirst().group();
    assertEquals(
        "1 · approach.ae",
        Findings.groupNote(title, List.of(members.getFirst()), java.util.Map.of()));
    assertEquals(
        "1 · approach.ae",
        Findings.groupNote(title, List.of(members.getFirst()), java.util.Map.of(title, 3)));
  }

  @Test
  void eachSourceGivesOnlyItsOwn() {
    var site = site();
    assertEquals(List.of("AE3004", "AE4090"), codes(Findings.of(site, Source.LIVE)));
    assertEquals(List.of("AE7001"), codes(Findings.of(site, Source.PLAN)));
    assertEquals("Saved plan", Findings.label(site, Source.PLAN));
    assertEquals("Live findings and saved plan", Findings.label(site, Source.LIVE_AND_PLAN));
    assertTrue(Findings.of(site, Source.CHECK).isEmpty(), "the demo check landed");
    assertEquals("Check of r-000000000001", Findings.label(site, Source.CHECK));
  }

  @Test
  void severityTogglesAndTheFilterNarrowTheList() {
    var all = Findings.of(site(), Source.LIVE_AND_PLAN);
    assertEquals(List.of("AE7001"), codes(Findings.filter(all, Set.of("warning"), "")));
    assertEquals(List.of("AE7001"), codes(Findings.filter(all, ALL, "render")));
    assertEquals(List.of("AE3004"), codes(Findings.filter(all, ALL, "compose")));
    assertTrue(Findings.filter(all, ALL, "no such text").isEmpty());
    assertEquals(List.of("AE4090"), codes(Findings.filter(all, ALL, "unsupported")));
    assertEquals(2, Findings.counts(all).get("error"));
    assertEquals(1, Findings.counts(all).get("warning"));
    assertEquals(0, Findings.counts(all).get("info"));
  }

  @Test
  void messagesAreTheEnginesWordForWord() {
    var conflict = Findings.of(site(), Source.LIVE).getFirst();
    assertEquals(
        "The element east_approach and another element set one cell, and they conflict: structure.",
        conflict.message());
    assertEquals("structure", conflict.cause());
    assertEquals("plots/approach.ae:2:6", conflict.place());
  }

  @Test
  void jsonKeepsTheEnginesKeyOrderAndPlace() {
    var site = site();
    var conflict = Findings.of(site, Source.LIVE).getFirst();
    assertEquals(
        "{\"cause\":\"structure\",\"code\":\"AE3004\",\"column\":6,\"line\":2,"
            + "\"message\":\"The element east_approach and another element set one cell, and they"
            + " conflict: structure.\",\"path\":\"plots/approach.ae\"}",
        Findings.toJson(conflict));
    var render = Findings.of(site, Source.PLAN).getFirst();
    assertEquals(
        "{\"cause\":\"no_cells\",\"code\":\"AE7001\",\"message\":\"The view iso cannot be"
            + " rendered: no_cells.\",\"place\":\"p-004b639a\"}",
        Findings.toJson(render));
  }

  @Test
  void jsonEscapesQuotesBackslashesAndControlCharacters() {
    var finding =
        new Finding("Plan p-1", "error", "AE0000", "x", null, "a \"b\" \\ c\nd\te", "p-1", null);

    assertEquals(
        "{\"code\":\"AE0000\",\"message\":\"a \\\"b\\\" \\\\ c\\u000ad\\u0009e\",\"place\":\"p-1\"}",
        Findings.toJson(finding));
  }

  @Test
  void baseNameIsThePartAfterTheLastSlash() {
    assertEquals("east.ae", Findings.baseName("plots/east.ae"));
    assertEquals("p-32948a7f", Findings.baseName("p-32948a7f"));
  }
}
