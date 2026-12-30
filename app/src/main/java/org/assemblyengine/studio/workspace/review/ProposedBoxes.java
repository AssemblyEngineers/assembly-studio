package org.assemblyengine.studio.workspace.review;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.proposal.SolverAcceptance.DesignText;
import org.jspecify.annotations.Nullable;

/// Where the elements and protections that design edits add will be.
///
/// Nothing is compiled from text that isn't saved, so only a box written as two whole-number
/// corners can be placed. A block is read by its shape, `kind name { ... }`, at the top level of
/// its file.
final class ProposedBoxes {
  /// A block the edits add or move.
  ///
  /// @param min the box's lowest cell, or null when the block has no box Studio can read
  /// @param max the box's highest cell, or null with `min`
  record Added(String kind, String name, @Nullable List<Integer> min, @Nullable List<Integer> max) {
    boolean placed() {
      return min != null;
    }

    boolean protection() {
      return kind.equals("protection");
    }
  }

  // A comment, a string, a number, a word or a mark. The string's characters are taken
  // possessively:
  // a group the engine may go back into is matched by recursion, which a long string overflows.
  private static final Pattern TOKEN =
      Pattern.compile("#[^\\n]*|\"(?:\\\\.|[^\"\\\\\\n])*+\"|-?\\d+|[A-Za-z_][\\w.:-]*|\\S");
  private static final Pattern WORD = Pattern.compile("[A-Za-z_][\\w.:-]*");

  private ProposedBoxes() {}

  static List<Added> added(List<DesignText> designs) {
    // A block that a later solve of a set moves again is shown once, where it ends up.
    var added = new LinkedHashMap<String, Added>();
    for (var design : designs) {
      if (!design.shown()) continue;
      var before = design.before() == null ? Map.<String, Added>of() : blocks(design.before());
      // Only a shown design gets here, and that means it has a text after.
      blocks(Objects.requireNonNull(design.after()))
          .forEach((key, block) -> {
            if (!Objects.equals(before.get(key), block))
              added.put(design.file() + " " + key, block);
          });
    }
    return List.copyOf(added.values());
  }

  /// The outlines of the placed blocks, or empty when there is none.
  static Optional<Viewport.Overlay> overlay(List<Added> added) {
    var primitives = new ArrayList<Viewport.Primitive>();
    var legend = new ArrayList<Viewport.LegendEntry>();
    for (var block : added) {
      if (!block.placed()) continue;
      var color = block.protection() ? "cad-protection" : "cad-selection";
      // A placed block has both corners.
      var low = Objects.requireNonNull(block.min());
      var high = Objects.requireNonNull(block.max());
      primitives.add(
          new Viewport.Outline(
              new Workspace.Point(low.get(0), low.get(1), low.get(2)),
              new Workspace.Point(high.get(0) + 1, high.get(1) + 1, high.get(2) + 1),
              color,
              "stroke-selection",
              Viewport.LineStyle.DASHED));
      primitives.add(
          new Viewport.Label(
              new Workspace.Point(
                  (low.get(0) + high.get(0) + 1) / 2.0,
                  high.get(1) + 1,
                  (low.get(2) + high.get(2) + 1) / 2.0),
              block.kind() + " " + block.name(),
              color,
              "ui-caption"));
      var entry =
          new Viewport.LegendEntry(
              block.protection() ? "Proposed protection" : "Proposed element", color);
      if (!legend.contains(entry)) legend.add(entry);
    }
    return primitives.isEmpty()
        ? Optional.empty()
        : Optional.of(new Viewport.Overlay(primitives, legend, ""));
  }

  private static Map<String, Added> blocks(String text) {
    var tokens =
        TOKEN
            .matcher(text)
            .results()
            .map(match -> match.group())
            .filter(token -> !token.startsWith("#"))
            .toList();
    var blocks = new LinkedHashMap<String, Added>();
    int depth = 0;
    for (int i = 0; i < tokens.size(); i++) {
      var token = tokens.get(i);
      if (token.equals("{") && depth == 0 && i >= 2) {
        var kind = tokens.get(i - 2);
        var name = tokens.get(i - 1);
        if (WORD.matcher(kind).matches() && WORD.matcher(name).matches())
          blocks.put(kind + " " + name, block(kind, name, tokens, i + 1));
      }
      if (token.equals("{") || token.equals("[")) depth++;
      else if (token.equals("}") || token.equals("]")) depth--;
    }
    return blocks;
  }

  // Looks among the block's own members, which start at `from`.
  private static Added block(String kind, String name, List<String> tokens, int from) {
    int depth = 0;
    for (int i = from; i < tokens.size() && depth >= 0; i++) {
      var token = tokens.get(i);
      if (depth == 0 && token.equals("box") && matches(tokens, i + 1, "=", "{")) {
        var min = corner(tokens, i + 3, "min");
        var max = corner(tokens, i + 3, "max");
        if (min != null && max != null) return new Added(kind, name, min, max);
      }
      if (token.equals("{") || token.equals("[")) depth++;
      else if (token.equals("}") || token.equals("]")) depth--;
    }
    return new Added(kind, name, null, null);
  }

  private static @Nullable List<Integer> corner(List<String> tokens, int from, String member) {
    for (int i = from; i < tokens.size() && !tokens.get(i).equals("}"); i++) {
      if (!tokens.get(i).equals(member) || !matches(tokens, i + 1, "=", "[")) continue;
      if (i + 8 >= tokens.size() || !matches(tokens, i + 4, ",")) return null;
      if (!matches(tokens, i + 6, ",") || !matches(tokens, i + 8, "]")) return null;
      try {
        return List.of(
            Integer.parseInt(tokens.get(i + 3)),
            Integer.parseInt(tokens.get(i + 5)),
            Integer.parseInt(tokens.get(i + 7)));
      } catch (NumberFormatException computed) {
        return null;
      }
    }
    return null;
  }

  private static boolean matches(List<String> tokens, int at, String... expected) {
    if (at + expected.length > tokens.size()) return false;
    return tokens.subList(at, at + expected.length).equals(List.of(expected));
  }
}
