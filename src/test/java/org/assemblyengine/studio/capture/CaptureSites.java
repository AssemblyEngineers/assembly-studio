package org.assemblyengine.studio.capture;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.StringJoiner;

/// Writes the synthetic local sites that no recording covers.
final class CaptureSites {
  private static final String SITE =
      """
      site %s {
        language = 1
        dimension = "minecraft:overworld"
        bounds = { min = [0, -64, 0] max = [255, 319, 255] }
      }
      """;

  private CaptureSites() {}

  static Path empty(Path folder) throws IOException {
    return site(folder, "harbor_quarter");
  }

  /// A copy a scenario can hand to an agent, so nothing it starts ever sees the checkout's files.
  static Path copy(Path source, Path folder) throws IOException {
    var site =
        Files.createDirectories(folder.resolve("sites").resolve(source.getFileName().toString()));
    try (var files = Files.list(source)) {
      for (var file : files.filter(Files::isRegularFile).toList())
        Files.copy(file, site.resolve(file.getFileName().toString()));
    }
    return site;
  }

  /// A copy of the checkout's test extension site, with the builder's permission for its component
  /// written under `state`. The piece only clears air, so the copy gets a wall behind it, and a
  /// world snapshot of one chunk of flat ground with the sample's block list, so the views have
  /// blocks to draw around the overlays.
  static Path extension(Path root, Path state) throws IOException {
    var source = root.resolve("fixtures/test-extension/site");
    var site = state.resolve("sites").resolve("test-extension");
    var consent = Files.createDirectories(state.resolve("extension-consent"));
    try (var files = Files.walk(source)) {
      for (var file : files.toList()) {
        var copy = site.resolve(source.relativize(file));
        if (Files.isDirectory(file)) Files.createDirectories(copy);
        else Files.copy(file, copy);
        var name = file.getFileName().toString();
        if (name.endsWith(".jar"))
          Files.writeString(consent.resolve(name.replace(".jar", ".decision")), "allowed\n");
      }
    }
    Files.writeString(
        site.resolve("context.ae"),
        """
        cells back_wall {
          box = { min = [0, 3, 0] max = [11, 7, 0] }
          block = "minecraft:smooth_sandstone"
        }
        """);
    blockLists(root, site);
    // Ground up to the floor of the test piece, at y 3, across the chunk at the origin.
    snapshot(site.resolve(".ae/snapshots"), new Chunks(0, 0, 1, 1), 64 + 3);
    return site;
  }

  /// The test extension's site with an element for its `span` tool to write. It is a copy of its
  /// own, so that the other captures of the extension keep their site tree.
  static Path span(Path root, Path state) throws IOException {
    var site = extension(root, state);
    Files.writeString(site.resolve("span.ae"), "test_span crossing {}\n");
    return site;
  }

  // Blocks of the sample's block list, so the site's world has them.
  private static final String DECK_KIT =
      """
      kit %s {
        version = 1
        roles = { stone = "minecraft:stone" edge = "minecraft:polished_andesite" }
        legend = { s = stone e = edge }
      }

      section walk {
        bay = 1
        at = [0, 0]
        rows = [ "e...e", "essse" ]
      }
      """;

  /// The test extension's site with one deck for each state a kit setting can be in. Every kit a
  /// deck names is there at first, since the engine lists no element of a design that names a
  /// missing file when the site opens.
  static Path kitSettings(Path root, Path state) throws IOException {
    var site = extension(root, state);
    var kits = Files.createDirectories(site.resolve("data/kits"));
    for (var name : List.of("yard", "broken", "gone"))
      Files.writeString(kits.resolve(name + ".aekit"), DECK_KIT.formatted(name));
    Files.writeString(
        Files.createDirectories(site.resolve("data/tables")).resolve("rows.csv"), "a\n");
    Files.writeString(
        site.resolve("deck.ae"),
        """
        test_deck plain_deck {}

        test_deck yard_deck {
          kit = "kits/yard.aekit"
        }

        test_deck broken_deck {
          kit = "kits/broken.aekit"
        }

        test_deck gone_deck {
          kit = "kits/gone.aekit"
        }
        """);
    return site;
  }

  /// The test extension's site with a link that has not been solved, and whose solve asks for a box
  /// beside the piece to be kept clear.
  static Path link(Path root, Path state) throws IOException {
    var site = extension(root, state);
    Files.writeString(
        site.resolve("links.ae"),
        """
        test_link a {
          guard = { min = [10, 4, 2] max = [14, 6, 5] }
        }
        """);
    return site;
  }

  /// A run of cells 200 blocks long whose top is 25 blocks under flat ground. No recorded site
  /// buries anything so long, and a new one would change every capture of a site that did.
  static Path tunnel(Path root, Path folder) throws IOException {
    var site = site(folder, "buried_run");
    Files.writeString(
        site.resolve("tunnel.ae"),
        """
        cells rail_tunnel {
          box = { min = [28, 34, 29] max = [227, 38, 33] }
          block = "minecraft:dark_prismarine"
        }
        """);
    blockLists(root, site);
    // Grass at y 63, far enough around the run that a view of it sees ground and no edge.
    snapshot(site.resolve(".ae/snapshots"), new Chunks(-8, -12, 32, 24), 64 + 64);
    return site;
  }

  private static void blockLists(Path root, Path site) throws IOException {
    var lists = Files.createDirectories(site.resolve(".ae/registry"));
    try (var files = Files.list(root.resolve("demo/starter/block-lists/pavilion"))) {
      for (var list : files.toList()) Files.copy(list, lists.resolve(list.getFileName()));
    }
  }

  // The chunks a snapshot covers, from its first one.
  private record Chunks(int x, int z, int countX, int countZ) {}

  // A world of polished andesite `layers` blocks deep from y -64, whose last layer is grass. A
  // snapshot is stored under the hash of its bytes.
  private static void snapshot(Path snapshots, Chunks box, int layers) throws IOException {
    int section = 16 * 16;
    var chunks = new StringJoiner(",");
    // The engine takes chunks by z, then x.
    for (int z = box.z(); z < box.z() + box.countZ(); z++)
      for (int x = box.x(); x < box.x() + box.countX(); x++)
        chunks.add(
            """
            {"chunk":[%d,%d],"palette":[{"block":"minecraft:polished_andesite","properties":{}},\
            {"block":"minecraft:grass_block","properties":{}},\
            {"block":"minecraft:air","properties":{}}],"runs":[0,%d,1,%d,2,%d],"status":"ok"}\
            """
                .formatted(x, z, section * (layers - 1), section, section * (384 - layers)));
    var text =
        """
        {"box":{"count_x":%d,"count_z":%d,"cx":%d,"cz":%d},"chunks":[%s],\
        "dimension":"minecraft:overworld","height":384,"min_y":-64,"tick":800}\
        """
            .formatted(box.countX(), box.countZ(), box.x(), box.z(), chunks);
    var bytes = text.getBytes(StandardCharsets.UTF_8);
    try {
      var name = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
      Files.write(Files.createDirectories(snapshots).resolve(name + ".json"), bytes);
    } catch (NoSuchAlgorithmException missing) {
      throw new IllegalStateException(missing);
    }
  }

  private static final String WALL_KIT =
      """
      # A low stone wall with a lantern on its middle post.
      kit wall {
        version = 1
        roles = {
          body = "minecraft:stone_bricks"
          cap = "minecraft:smooth_stone_slab"
          moss = "minecraft:mossy_stone_bricks"
          lamp = "minecraft:lantern"
        }
        legend = {
          b = body
          c = cap
          m = moss
          l = lamp
        }
      }

      brace web {
        flat = "minecraft:stone_bricks"
        gentle = "minecraft:stone_brick_slab"
        diagonal = "minecraft:stone_brick_stairs[facing=east]"
        steep = "minecraft:stone_brick_wall"
      }

      section wall {
        bay = 4
        at = [0, 0]
        rows = [
          "....l....",
          "ccccccccc",
          "bbbmbbbbb",
          "mbbbbbbmb"
        ]
      }

      section gate {
        bay = 200
        at = [0, 0]
        rows = [
          "b...b",
          "b...b"
        ]
      }
      """;

  // The legend names a role the kit lacks, and the rows differ in width.
  private static final String BROKEN_KIT =
      """
      kit arch {
        version = 1
        roles = { stone = "minecraft:stone" }
        legend = { s = stone q = quartz }
      }

      section low {
        bay = 1
        at = [0, 0]
        rows = [ "sss", "ss" ]
      }
      """;

  private static final String LIBRARY = "{\"uses\": []}\n";

  private static final String LIBRARY_KIT =
      """
      kit deck {
        version = 1
        roles = { top = "minecraft:stone" edge = "minecraft:stone_bricks" }
        legend = { t = top e = edge }
      }

      section walk {
        bay = 1
        at = [0, 0]
        rows = [ "e...e", "ettte" ]
      }
      """;

  // Twenty-six roles, each with its own letter, and every one of them in a cell.
  private static final String[] MANY_ROLES = {
    "deck",
    "curb",
    "parapet",
    "gate",
    "pier",
    "footing",
    "leg",
    "cap",
    "beam",
    "bearing",
    "springing",
    "rib",
    "chord",
    "tower",
    "anchorage",
    "cable",
    "wall",
    "band",
    "plinth",
    "coping",
    "lining",
    "invert",
    "tunnel_rib",
    "lamp_light",
    "portal",
    "bollard"
  };

  // A lamp post and a light with no letter, a brace whose block changes with the slope and one
  // whose block does not.
  private static final String LAMP_KIT =
      """
      kit lamps {
        version = 1
        roles = {
          deck = "minecraft:smooth_stone"
          parapet = "minecraft:stone_brick_wall"
          lamp_post = "minecraft:stone_brick_wall"
          lamp_light = "minecraft:lantern[hanging=false]"
        }
        legend = { p = parapet d = deck }
      }

      brace web {
        flat = "minecraft:stone_bricks"
        gentle = "minecraft:stone_brick_slab"
        diagonal = "minecraft:stone_brick_stairs[facing=east]"
        steep = "minecraft:stone_brick_wall"
      }

      brace tie {
        flat = "minecraft:iron_bars"
        gentle = "minecraft:iron_bars"
        diagonal = "minecraft:iron_bars"
        steep = "minecraft:iron_bars"
      }

      section footway {
        bay = 4
        at = [2, 2]
        rows = [
          "p...p",
          "p...p",
          "ddddd"
        ]
      }
      """;

  /// A site with a kit of 26 roles, one with paints that have no letter and one whose legend has a
  /// single letter left for two of them.
  static Path kitPaints(Path folder) throws IOException {
    var site = site(folder, "paint_yard");
    var own = Files.createDirectories(site.resolve("data/kits"));
    Files.writeString(own.resolve("many.aekit"), manyKit());
    Files.writeString(own.resolve("lamps.aekit"), LAMP_KIT);
    Files.writeString(own.resolve("full.aekit"), fullKit());
    return site;
  }

  private static String manyKit() {
    var roles = new StringBuilder();
    var legend = new StringBuilder();
    for (int i = 0; i < MANY_ROLES.length; i++) {
      roles.append("    ").append(MANY_ROLES[i]).append(" = \"minecraft:stone_bricks\"\n");
      legend
          .append("    ")
          .append((char) ('a' + i))
          .append(" = ")
          .append(MANY_ROLES[i])
          .append('\n');
    }
    return """
    kit many {
      version = 1
      roles = {
    %s  }
      legend = {
    %s  }
    }

    section portal {
      bay = 4
      at = [6, 1]
      rows = [
        "abcdefghijklm",
        "nopqrstuvwxyz"
      ]
    }
    """
        .formatted(roles, legend);
  }

  // Twenty-five letters are taken by two roles, so only one of the other two can have a letter.
  private static String fullKit() {
    var legend = new StringBuilder();
    for (char letter = 'a'; letter < 'z'; letter++)
      legend.append("    ").append(letter).append(letter % 2 == 0 ? " = stone\n" : " = moss\n");
    return """
    kit full {
      version = 1
      roles = {
        stone = "minecraft:stone"
        moss = "minecraft:moss_block"
        lamp = "minecraft:lantern"
        rail = "minecraft:iron_bars"
      }
      legend = {
    %s  }
    }

    section wall {
      bay = 1
      at = [0, 1]
      rows = [
        ".....",
        "bbabb"
      ]
    }
    """
        .formatted(legend);
  }

  /// A site with two kits of its own and one in a locked library, stored under the fingerprint its
  /// files have.
  static Path kits(Path folder) throws IOException {
    var site = site(folder, "kit_yard");
    var own = Files.createDirectories(site.resolve("data/kits"));
    Files.writeString(own.resolve("wall.aekit"), WALL_KIT);
    Files.writeString(own.resolve("arch.aekit"), BROKEN_KIT);
    var fingerprint = libraryFingerprint();
    var store = site.resolve(".ae/libraries").resolve(fingerprint);
    Files.createDirectories(store.resolve("data/kits"));
    Files.writeString(store.resolve("library.json"), LIBRARY);
    Files.writeString(store.resolve("data/kits/deck.aekit"), LIBRARY_KIT);
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{},\"libraries\":{\"fixture.halls\":\"sha256:%s\"}}\n"
            .formatted(fingerprint));
    return site;
  }

  /// The locked library's kit after the Engine converts the site [#kits] writes.
  static Path libraryKit() {
    return Path.of(".ae-world/libraries", libraryFingerprint(), "data/kits/deck.aekit");
  }

  private static String libraryFingerprint() {
    return digest(
        "[[\"data/kits/deck.aekit\",\"sha256:%s\"],[\"library.json\",\"sha256:%s\"]]"
            .formatted(digest(LIBRARY_KIT), digest(LIBRARY)));
  }

  private static String digest(String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException missing) {
      throw new IllegalStateException(missing);
    }
  }

  static Path deep(Path folder) throws IOException {
    var site = site(folder, "northern_harbor_regeneration_masterplan");
    var nested = Path.of("districts", "waterfront", "phase_two", "public_realm", "planting");
    for (var parent = nested; parent != null; parent = parent.getParent())
      cells(
          site.resolve(parent).resolve(parent.getFileName() + "_layout.ae"),
          parent.getFileName() + "_primary_structure",
          12);
    cells(
        site.resolve("districts/waterfront/pedestrian_promenade_with_seasonal_market_stalls.ae"),
        "pedestrian_promenade_seasonal_market_stall_foundation",
        30);
    return site;
  }

  /// A saved plan that can be applied, a servers file with one sandbox, and a stand-in for `ae`
  /// whose apply prints one of the engine's recorded refusals. It connects to nothing.
  record Refusal(Path site, Path ae, Path servers, String plan) {}

  /// The site keeps the record of the change `r-000000000001`, which a recording can name as one an
  /// earlier command cut off.
  ///
  /// @param recording a stream under the app's `cli/mutation` test resources
  /// @param cells what stands in for the recording's two cells, so that they can lie on the
  ///   recorded railway
  static Refusal refusal(Path root, Path folder, String recording, String cells)
      throws IOException {
    var plan = "p-e97e74ba688be2ce";
    var saved =
        root.resolve("app/src/test/resources/contracts/plan-directory/staged/.ae/plans/" + plan);
    var site = site(folder, "refused-apply");
    var copy = site.resolve(".ae/plans/" + plan);
    Files.createDirectories(copy);
    try (var files = Files.walk(saved)) {
      for (var file : files.toList()) {
        var target = copy.resolve(saved.relativize(file).toString());
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
    var receipt = "receipts/r-000000000001";
    Files.createDirectories(site.resolve(receipt));
    for (var file : List.of("receipt.json", "request.json"))
      Files.copy(
          root.resolve(
                  "app/src/test/resources/contracts/receipt-store/failed-not-put-back/" + receipt)
              .resolve(file),
          site.resolve(receipt).resolve(file));
    var events =
        Files.writeString(
            folder.resolve("events.jsonl"),
            Files.readString(
                    root.resolve("app/src/test/resources/cli/mutation/" + recording + ".jsonl"))
                .replace("p-fa33de085ac59a25", plan)
                .replace("[[1,0,0],[2,0,0]]", cells));
    var ae = standIn(folder, events, 1);
    var servers =
        Files.writeString(
            folder.resolve("servers.json"),
            """
            {"sandbox": {"sites": ["%s"], "sandbox": true, "port": 25580,
              "key": "d2Fsa3Rocm91Z2gtcGxhY2Vob2xkZXI="}}
            """
                .formatted(site.toRealPath()));
    return new Refusal(site.toRealPath(), ae, servers.toRealPath(), plan);
  }

  /// A site holding a recorded applied change and the request saved with it, and a stand-in for
  /// `ae` whose check prints the engine's recorded answer that it could not judge that change.
  record Unchecked(Path site, Path ae) {}

  static Unchecked unchecked(Path root, Path folder) throws IOException {
    var site = site(folder, "unchecked-change");
    var receipt = "receipts/r-000000000001";
    Files.createDirectories(site.resolve(receipt));
    for (var file : List.of("receipt.json", "request.json"))
      Files.copy(
          root.resolve("app/src/test/resources/contracts/receipt-store/applied/" + receipt)
              .resolve(file),
          site.resolve(receipt).resolve(file));
    var events =
        root.resolve(
            "app/src/test/resources/cli/check/check-not-checked-failed-not-put-back-capped.jsonl");
    return new Unchecked(site.toRealPath(), standIn(folder, events, 0));
  }

  private static Path standIn(Path folder, Path events, int exit) throws IOException {
    var ae =
        Files.writeString(
            folder.resolve("ae"), "#!/bin/sh\ncat \"" + events + "\"\nexit " + exit + "\n");
    if (!ae.toFile().setExecutable(true)) throw new IOException("Could not make " + ae + " run");
    return ae.toRealPath();
  }

  private static Path site(Path folder, String name) throws IOException {
    var site = Files.createDirectories(folder.resolve("sites").resolve(name));
    Files.writeString(site.resolve("site.ae"), SITE.formatted(name));
    return site;
  }

  private static void cells(Path file, String prefix, int count) throws IOException {
    var text = new StringBuilder();
    for (int index = 1; index <= count; index++)
      text.append(
          """
          cells %s_%d {
            box = { min = [%d, 64, 8] max = [%d, 64, 12] }
            block = "minecraft:stone_bricks"
          }

          """
              .formatted(prefix, index, 6 * index, 6 * index + 4));
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }
}
