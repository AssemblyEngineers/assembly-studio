package fixture.kits;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.MemberPresentation.Declaration;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;

/// Contract fixture for elements that a kit edit leaves out of date: a `test_panel` is built from a
/// kit and solved against its bytes.
public final class Entry implements Component {
  static final Name KIT = new Name("kit");
  static final Name SOLUTION = new Name("solution");

  @Override
  public void register(Registry registry) {
    var kit =
        new Declaration(
            Member.optional(Member.kitFile(KIT)),
            MemberPresentation.builder()
                .label("Kit")
                .defaultDataFile("fixture.kits:kits/plain.aekit")
                .build(),
            List.of());
    registry.elementKind(
        new ElementKind(
            new Name("test_panel"),
            List.of(kit.member(), Member.solvedDataFile(SOLUTION)),
            List.of(),
            List.of(),
            new FollowKit(kit.member()),
            new MemberPresentation.Kind(List.of(kit), List.of())));
  }

  /// Refuses until the solved file holds the kit's own bytes, as the `panel` solver writes them.
  public static final class FollowKit implements Lowerer {
    private final Member kit;

    FollowKit(Member kit) {
      this.kit = kit;
    }

    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      var expected = element.dataFileOrDefault(kit);
      java.nio.ByteBuffer solved;
      try {
        solved = element.dataFile(SOLUTION);
      } catch (IllegalStateException absent) {
        throw new LoweringRefusal("missing_solution");
      }
      if (solved.remaining() != expected.remaining()) throw new LoweringRefusal("stale_solution");
      for (int at = 0; at < expected.remaining(); at++)
        if (solved.get(at) != expected.get(at)) throw new LoweringRefusal("stale_solution");
      return List.of();
    }
  }
}
