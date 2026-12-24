package org.assemblyengine.studio.kits;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.assemblyengine.studio.kits.SourceBlocks.Block;
import org.assemblyengine.studio.kits.SourceBlocks.Value;

/// The elements of a site's design files that name a section of a kit, so a builder who renames or
/// removes it hears which of them will no longer find it.
///
/// A design names a section by the word of a member called `section` or `bay`, or one ending so,
/// which can stand in a record or a list of an element. The element, or a type it is, names the
/// kit. Studio reads this from the text, because no engine request says it, so it can't see a
/// section or a kit that a component picks by itself.
public final class KitUses {
  /// A design file and its text, or empty when it could not be read.
  public record Source(Path file, Optional<String> text) {}

  /// An element that names the section.
  ///
  /// @param usedBy the elements whose `type` it is, when it names no kit itself
  /// @param kitUnknown whether it, or one of `usedBy`, names no kit, and so may take this one
  public record Use(String type, String name, Path file, List<String> usedBy, boolean kitUnknown) {
    public Use {
      usedBy = List.copyOf(usedBy);
    }
  }

  /// @param unread the design files that could not be read, or do not read as blocks
  public record Found(List<Use> uses, List<Path> unread) {
    public Found {
      uses = List.copyOf(uses);
      unread = List.copyOf(unread);
    }
  }

  private record Placed(Block block, Path file) {}

  private KitUses() {}

  /// @param designs the design files of the site
  /// @param kit the kit as a design names it, which is its path under `data/`
  public static Found of(List<Source> designs, String kit, String section) {
    var blocks = new ArrayList<Placed>();
    var unread = new ArrayList<Path>();
    for (var design : designs) {
      var parsed = design.text().flatMap(SourceBlocks::parse);
      if (parsed.isEmpty()) unread.add(design.file());
      else parsed.get().forEach(block -> blocks.add(new Placed(block, design.file())));
    }
    var uses = new ArrayList<Use>();
    for (var placed : blocks) {
      if (!names(placed.block().body(), "", section)) continue;
      var users = new ArrayList<String>();
      var kits = kits(placed.block(), blocks, kit, users, new HashSet<>());
      if (!kits.known().isEmpty() && !kits.known().contains(kit) && !kits.unknown()) continue;
      uses.add(
          new Use(
              placed.block().type(),
              placed.block().name(),
              placed.file(),
              users,
              !kits.known().contains(kit)));
    }
    return new Found(uses, unread);
  }

  /// The kits an element draws from, and whether it or one of those that use it names none.
  private record Kits(Set<String> known, boolean unknown) {}

  /// The kits of `block`, adding to `users` those whose type it is and that may take `kit`.
  private static Kits kits(
      Block block, List<Placed> blocks, String kit, List<String> users, Set<Block> followed) {
    var own = strings(block.body()).filter(text -> text.endsWith(".aekit")).toList();
    if (!own.isEmpty()) return new Kits(Set.copyOf(own), false);
    var known = new HashSet<String>();
    boolean unknown = false;
    boolean used = false;
    followed.add(block);
    for (var placed : blocks) {
      var other = placed.block();
      if (followed.contains(other) || !isOfType(other, block.name())) continue;
      used = true;
      var its = kits(other, blocks, kit, new ArrayList<>(), followed);
      // One that names another kit is not touched.
      if (its.known().contains(kit) || its.unknown()) users.add(other.name());
      known.addAll(its.known());
      unknown |= its.unknown();
    }
    return new Kits(known, unknown || !used);
  }

  private static boolean isOfType(Block block, String type) {
    return block.body().members().stream()
        .anyMatch(member ->
            (member.name().equals("type") || member.name().endsWith("_type"))
                && member.value() instanceof SourceBlocks.Scalar word
                && word.text().equals(type));
  }

  /// Whether `value`, the value of the member `name`, holds the word `section` where one names a
  /// section.
  private static boolean names(Value value, String name, String section) {
    return switch (value) {
      case SourceBlocks.Scalar word -> holdsSections(name) && word.text().equals(section);
      case SourceBlocks.Items items ->
          items.values().stream().anyMatch(each -> names(each, name, section));
      case SourceBlocks.Fields fields ->
          fields.members().stream()
              .anyMatch(member -> names(member.value(), member.name(), section));
      case SourceBlocks.Quoted quoted -> false;
    };
  }

  private static boolean holdsSections(String member) {
    return Stream.of("section", "bay")
        .anyMatch(word ->
            member.equals(word)
                || member.equals(word + "s")
                || member.endsWith("_" + word)
                || member.endsWith("_" + word + "s"));
  }

  private static Stream<String> strings(Value value) {
    return switch (value) {
      case SourceBlocks.Quoted quoted -> Stream.of(quoted.text());
      case SourceBlocks.Items items -> items.values().stream().flatMap(KitUses::strings);
      case SourceBlocks.Fields fields ->
          fields.members().stream().flatMap(member -> strings(member.value()));
      case SourceBlocks.Scalar word -> Stream.empty();
    };
  }
}
