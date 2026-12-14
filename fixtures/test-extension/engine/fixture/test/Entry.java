package fixture.test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.MemberPresentation.Declaration;
import org.assemblyengine.extension.api.MemberPresentation.Group;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.read.Read;

/// Contract fixture for generic Studio forms and handles, not a domain extension.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    var placement = new Name("placement");
    var supportDetails = new Name("support_details");
    var mode = Member.choice(new Name("mode"), "surface", "tunnel", "bridge");
    var clearance = Member.optional(new Name("clearance"), Member.Type.INTEGER);
    var height = new Member(new Name("height"), Member.Type.INTEGER);
    var style = Member.choice(new Name("style"), "plain", "ribbed");
    var depth = Member.optional(new Name("depth"), Member.Type.INTEGER);
    var supports = Member.records(new Name("supports"), height, style, depth);
    var presentation =
        new MemberPresentation.Kind(
            List.of(
                new Declaration(
                    mode,
                    MemberPresentation.builder()
                        .label("Route type")
                        .group(placement)
                        .choice("surface", "At ground level", "Follow the surface.")
                        .choice("tunnel", "In a tunnel", "Run below the surface.")
                        .choice("bridge", "On a bridge", "Run above the surface.")
                        .build(),
                    List.of()),
                new Declaration(
                    clearance,
                    MemberPresentation.builder()
                        .label("Clearance below")
                        .description("Space to leave below the route.")
                        .unit("blocks")
                        .defaultValue(4)
                        .minimum(0)
                        .maximum(24)
                        .group(placement)
                        .build(),
                    List.of()),
                new Declaration(
                    supports,
                    MemberPresentation.builder()
                        .label("Support rows")
                        .singular("Support post")
                        .group(supportDetails)
                        .build(),
                    List.of(
                        new Declaration(
                            height, MemberPresentation.builder().label("Post height").build(),
                            List.of()),
                        new Declaration(
                            style, MemberPresentation.builder().label("Post finish").build(),
                            List.of()),
                        new Declaration(
                            depth,
                            MemberPresentation.builder()
                                .label("Footing depth")
                                .description("How far the support extends below the surface.")
                                .unit("blocks")
                                .defaultValue(3)
                                .minimum(0)
                                .maximum(12)
                                .build(),
                            List.of())))),
            List.of(new Group(placement, "Placement"), new Group(supportDetails, "Supports")));
    registry.elementKind(
        new ElementKind(
            new Name("test_piece"),
            List.of(
                new Member(new Name("box"), Member.Type.BOX),
                new Member(new Name("points"), Member.Type.POSITIONS),
                mode,
                Member.number(new Name("grade")),
                supports,
                clearance,
                Member.solvedDataFile(new Name("solution"))),
            List.of(),
            List.of(),
            new ClearBox(),
            presentation));
    // A link reads the digest of the link it follows, so `ae solve --stale` solves a chain of
    // links in order and stops on a loop of them. `hold` keeps its solve running for that many
    // seconds, so a client can watch progress and cancel it.
    registry.elementKind(
        new ElementKind(
            new Name("test_link"),
            List.of(
                Member.optional(new Name("from"), Member.Type.ELEMENT),
                Member.optional(new Name("hold"), Member.Type.INTEGER),
                Member.solvedDataFile(new Name("solution"))),
            List.of(),
            List.of(new Read.OfDigest(new Name("from"))),
            new FollowLink()));
    registry.settings(
        new SettingsDeclaration(
            new Name("test_settings"),
            List.of(
                Member.number(new Name("scale")),
                Member.choice(new Name("finish"), "rough", "smooth"))));
  }

  /// Refuses until the link's solved file records its own digest and the digest of the link it
  /// follows, as the `link` solver writes it, so a link is out of date whenever either changes.
  public static final class FollowLink implements Lowerer {
    private static final Name FROM = new Name("from");

    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      var expected = new ArrayList<ByteBuffer>();
      expected.add(element.digest());
      if (element.has(FROM)) expected.add(element.digestOf(FROM));
      ByteBuffer file;
      try {
        file = element.dataFile(new Name("solution"));
      } catch (IllegalStateException absent) {
        throw new LoweringRefusal("missing_solution");
      }
      int used = 0;
      for (var part : expected) {
        // Only the methods the engine allows a lowerer, as its own chain fixture reads them.
        for (int at = 0; at < part.remaining(); at++) {
          if (used >= file.remaining() || file.get(used) != part.get(at))
            throw new LoweringRefusal("stale_solution");
          used++;
        }
      }
      if (used != file.remaining()) throw new LoweringRefusal("stale_solution");
      return List.of();
    }
  }

  public static final class ClearBox implements Lowerer {
    @Override
    public List<Form> lower(Element element) {
      return List.of(new Form.Clear(element.box(new Name("box"))));
    }
  }
}
