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
    registry.elementKind(piece());
    registry.elementKind(link());
    registry.elementKind(span());
    registry.elementKind(deck());
    var block = new Member(new Name("block"), Member.Type.RESOURCE_ID);
    var edge = new Member(new Name("edge"), Member.Type.RESOURCE_ID);
    registry.settings(
        new SettingsDeclaration(
            new Name("test_settings"),
            List.of(
                Member.number(new Name("scale")),
                Member.choice(new Name("finish"), "rough", "smooth"),
                // A row of these lists is not valid until each of its members has a value.
                Member.optional(Member.records(new Name("extras"), block)),
                Member.optional(Member.records(new Name("trims"), block, edge)))));
  }

  private static ElementKind piece() {
    var placement = new Name("placement");
    var supportDetails = new Name("support_details");
    var mode = routeType(placement);
    var clearance = clearance(placement);
    var supports = supports(supportDetails);
    var presentation =
        new MemberPresentation.Kind(
            List.of(mode, clearance, supports),
            List.of(new Group(placement, "Placement"), new Group(supportDetails, "Supports")));
    return new ElementKind(
        new Name("test_piece"),
        List.of(
            new Member(new Name("box"), Member.Type.BOX),
            new Member(new Name("points"), Member.Type.POSITIONS),
            mode.member(),
            Member.number(new Name("grade")),
            supports.member(),
            clearance.member(),
            Member.solvedDataFile(new Name("solution"))),
        List.of(),
        List.of(),
        new ClearBox(),
        presentation);
  }

  private static Declaration routeType(Name placement) {
    return new Declaration(
        Member.choice(new Name("mode"), "surface", "tunnel", "bridge"),
        MemberPresentation.builder()
            .label("Route type")
            .group(placement)
            .choice("surface", "At ground level", "Follow the surface.")
            .choice("tunnel", "In a tunnel", "Run below the surface.")
            .choice("bridge", "On a bridge", "Run above the surface.")
            .build(),
        List.of());
  }

  private static Declaration clearance(Name placement) {
    return new Declaration(
        Member.optional(new Name("clearance"), Member.Type.INTEGER),
        MemberPresentation.builder()
            .label("Clearance below")
            .description("Space to leave below the route.")
            .unit("blocks")
            .defaultValue(4)
            .minimum(0)
            .maximum(24)
            .group(placement)
            .build(),
        List.of());
  }

  private static Declaration supports(Name group) {
    var height = new Member(new Name("height"), Member.Type.INTEGER);
    var style = Member.choice(new Name("style"), "plain", "ribbed");
    var depth = Member.optional(new Name("depth"), Member.Type.INTEGER);
    return new Declaration(
        Member.records(new Name("supports"), height, style, depth),
        MemberPresentation.builder()
            .label("Support rows")
            .singular("Support post")
            .group(group)
            .build(),
        List.of(
            new Declaration(
                height, MemberPresentation.builder().label("Post height").build(), List.of()),
            new Declaration(
                style, MemberPresentation.builder().label("Post finish").build(), List.of()),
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
                List.of())));
  }

  /// Digest dependencies make `ae solve --stale` follow a chain in order and stop at a cycle. The
  /// optional hold time in seconds gives clients a chance to observe and cancel the solve. The
  /// optional guard box has the solve propose a protection, a design edit to review.
  private static ElementKind link() {
    return new ElementKind(
        new Name("test_link"),
        List.of(
            Member.optional(new Name("from"), Member.Type.ELEMENT),
            Member.optional(new Name("hold"), Member.Type.INTEGER),
            Member.optional(new Name("guard"), Member.Type.BOX),
            Member.solvedDataFile(new Name("solution"))),
        List.of(),
        List.of(new Read.OfDigest(new Name("from"))),
        new FollowLink());
  }

  /// What the `span` tool writes: the piece that carries it and the two stations it runs between.
  private static ElementKind span() {
    return new ElementKind(
        new Name("test_span"),
        List.of(
            Member.optional(new Name("carries"), Member.Type.ELEMENT),
            Member.optional(new Name("from"), Member.Type.INTEGER),
            Member.optional(new Name("to"), Member.Type.INTEGER)),
        List.of(),
        List.of(),
        new NoForms());
  }

  /// A kind with a kit member, declared as a structure declares its own: optional, with the plain
  /// kit of the component's library when the design names none.
  private static ElementKind deck() {
    var kit =
        new Declaration(
            Member.optional(Member.kitFile(new Name("kit"))),
            MemberPresentation.builder()
                .label("Kit")
                .description("The kit that gives the deck its blocks.")
                .defaultDataFile("fixture.test:kits/plain.aekit")
                .build(),
            List.of());
    return new ElementKind(
        new Name("test_deck"),
        List.of(kit.member()),
        List.of(),
        List.of(),
        new NoForms(),
        new MemberPresentation.Kind(List.of(kit), List.of()));
  }

  public static final class NoForms implements Lowerer {
    @Override
    public List<Form> lower(Element element) {
      return List.of();
    }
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
