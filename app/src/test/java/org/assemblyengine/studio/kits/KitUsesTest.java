package org.assemblyengine.studio.kits;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class KitUsesTest {
  private static final Path BRIDGES = Path.of("bridges.ae");
  private static final Path TYPES = Path.of("types.ae");

  private static KitUses.Found uses(String section, String bridges, String types) {
    return KitUses.of(
        List.of(
            new KitUses.Source(BRIDGES, Optional.of(bridges)),
            new KitUses.Source(TYPES, Optional.of(types))),
        "kits/brick.aekit",
        section);
  }

  private static KitUses.Use use(
      String type, String name, Path file, List<String> usedBy, boolean kitUnknown) {
    return new KitUses.Use(type, name, file, usedBy, kitUnknown);
  }

  @Test
  void anElementThatNamesTheKitAndTheSectionIsFound() {
    var bridges =
        """
        structure main_span { kit = "kits/brick.aekit" section = wide }
        structure other { kit = "kits/steel.aekit" section = wide }
        structure shared { kit = "halls:kits/brick.aekit" section = wide }
        structure narrow { kit = "kits/brick.aekit" section = slim }
        structure worded { kit = "kits/brick.aekit" note = wide }
        structure quoted { kit = "kits/brick.aekit" section = "wide" }
        """;

    assertEquals(
        List.of(use("structure", "main_span", BRIDGES, List.of(), false)),
        uses("wide", bridges, "").uses());
  }

  @Test
  void anElementThatDrawsFromAnotherKitIsNotAmongThoseThatUseAType() {
    var types = "bridge_type beam { sections = [{ section = wide }] }";
    var bridges =
        """
        bridge one { kit = "kits/brick.aekit" type = beam }
        bridge two { kit = "kits/steel.aekit" type = beam }
        bridge three { type = beam }
        """;

    assertEquals(
        List.of(use("bridge_type", "beam", TYPES, List.of("one", "three"), false)),
        uses("wide", bridges, types).uses());
  }

  @Test
  void aTypeTakesTheKitsOfTheElementsThatAreIt() {
    var types =
        """
        bridge_type beam { sections = [{ section = wide up = 1 }, { section = slim }] }
        bridge_type arch { sections = [{ section = wide }] }
        bridge_type spare { deck_bay = wide }
        """;
    var bridges =
        """
        structure one { kit = "kits/brick.aekit" type = beam }
        structure two { kit = "kits/steel.aekit" type = arch }
        structure three { type = beam }
        """;

    assertEquals(
        List.of(
            use("bridge_type", "beam", TYPES, List.of("one", "three"), false),
            use("bridge_type", "spare", TYPES, List.of(), true)),
        uses("wide", bridges, types).uses());
  }

  @Test
  void anElementWhoseKitCannotBeToldIsListedAndSaidToNameNone() {
    var types = "bridge_type beam { bays = [wide, slim] }\n";
    var bridges = "structure one { type = beam }\nstructure two { pier_section = wide }\n";

    assertEquals(
        List.of(
            use("structure", "two", BRIDGES, List.of(), true),
            use("bridge_type", "beam", TYPES, List.of("one"), true)),
        uses("wide", bridges, types).uses());
  }

  @Test
  void elementsThatAreEachOthersTypeEndTheSearch() {
    var bridges = "a one { type = two section = wide }\na two { type = one }\n";

    assertEquals(
        List.of(use("a", "one", BRIDGES, List.of("two"), true)), uses("wide", bridges, "").uses());
  }

  @Test
  void aDesignFileThatDoesNotReadIsSaidToBeLeftOut() {
    var found =
        KitUses.of(
            List.of(
                new KitUses.Source(BRIDGES, Optional.of("structure one {")),
                new KitUses.Source(TYPES, Optional.empty())),
            "kits/brick.aekit",
            "wide");

    assertEquals(List.of(BRIDGES, TYPES), found.unread());
    assertEquals(List.of(), found.uses());
  }
}
