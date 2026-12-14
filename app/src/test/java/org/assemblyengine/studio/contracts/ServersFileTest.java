package org.assemblyengine.studio.contracts;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.stream.Stream;
import org.assemblyengine.studio.contracts.ServerConfiguration.Server;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ServersFileTest {
  // Synthetic keys, in the shape the schema gives a key.
  private static final String MAIN_KEY = "bWFpbi1rZXktZm9yLXRlc3RzLW9ubHk=";
  private static final String SANDBOX_KEY = "c2FuZGJveC1rZXktZm9yLXRlc3RzLW9ubHk=";
  private static final String NEW_KEY = "bmV3LWtleS1mb3ItdGVzdHMtb25seQ==";

  @TempDir Path directory;

  private static final String PRETTY =
      """
      {
        "main": {
          "key": "%s",
          "port": 25575,
          "sandbox": false,
          "sites": [
            "/home/maintainer/sites/harbor",
            "/home/maintainer/sites/rail-yard"
          ]
        },
        "sandbox-1": {"sites": ["/home/maintainer/sites/harbor"], "sandbox": true, "port": 25580, "key": "%s"}
      }
      """
          .formatted(MAIN_KEY, SANDBOX_KEY);

  private Path file(String content) throws IOException {
    var path = directory.resolve("servers.json");
    Files.writeString(path, content, StandardCharsets.UTF_8);
    return path;
  }

  private static Server server(
      String name, int port, boolean sandbox, String key, String... sites) {
    return new Server(name, port, sandbox, List.of(sites), new ServerKey(key));
  }

  private static String after(ServersFile.Plan plan, Path path) throws IOException {
    plan.write();
    return Files.readString(path, StandardCharsets.UTF_8);
  }

  @Test
  void aKeyPrintsAsHiddenInEveryValueThatHoldsIt() throws Exception {
    var file = ServersFile.open(file(PRETTY));
    var main = file.configuration().servers().get(0);
    assertEquals(MAIN_KEY, main.key().reveal());
    for (var text :
        List.of(
            main.toString(),
            main.key().toString(),
            file.configuration().toString(),
            file.toString())) {
      assertFalse(text.contains(MAIN_KEY), text);
      assertFalse(text.contains(SANDBOX_KEY), text);
    }
    assertTrue(main.toString().contains("ServerKey[hidden]"));
  }

  @Test
  void changingOneValueLeavesEveryOtherByteOfTheFileAlone() throws Exception {
    var path = file(PRETTY);
    var file = ServersFile.open(path);
    var plan =
        file.replace(
            "main",
            server(
                "main",
                25600,
                false,
                MAIN_KEY,
                "/home/maintainer/sites/harbor",
                "/home/maintainer/sites/rail-yard"));
    assertTrue(plan.valid(), plan.problems().toString());
    assertEquals(PRETTY.replace("25575", "25600"), after(plan, path));
  }

  @Test
  void keepsMemberOrderOddSpacingAndEscapesOfWhatItDoesNotChange() throws Exception {
    var text =
        "{\t\"main\" :\t{ \"sites\":[\"/a/\\u00e9\",\r\n\t\"/b\"], \"key\" : \""
            + MAIN_KEY
            + "\",\r\n \"sandbox\":false,\"port\":1 },\r\n\"other\":{\"key\":\""
            + SANDBOX_KEY
            + "\",\"port\":2,\"sandbox\":true,\"sites\":[\"/c\"]}\r\n}\r\n";
    var path = file(text);
    var plan =
        ServersFile.open(path)
            .replace("main", server("main", 1, true, MAIN_KEY, "/a/\u00e9", "/b", "/d"));
    assertTrue(plan.valid(), plan.problems().toString());
    var written = after(plan, path);
    // Only the sandbox flag and the list of sites differ, and the site that stays keeps its escape.
    assertTrue(written.contains("\"sandbox\":true,\"port\":1 },"), written);
    assertTrue(written.contains("\"/a/\\u00e9\",\r\n\t\"/b\",\r\n\t\"/d\""), written);
    assertEquals(
        text.substring(text.indexOf("\r\n\"other\"")),
        written.substring(written.indexOf("\r\n\"other\"")));
    assertEquals(
        List.of("main", "other"),
        ServerConfiguration.read(path).servers().stream().map(Server::name).toList());
  }

  @Test
  void aFileWithAMemberTheSchemaDoesNotKnowIsRefusedAsTheEngineRefusesIt() throws Exception {
    // `additionalProperties` is false for a server, and a reader refuses exactly a file that does
    // not validate, so Studio has no unknown member to carry through an edit.
    var path =
        file(
            "{\"a\":{\"key\":\"k\",\"port\":1,\"sandbox\":true,\"sites\":[\"/x\"],\"host\":\"h\"}}");
    var failure =
        assertThrows(ServerConfiguration.ReadException.class, () -> ServersFile.open(path));
    assertEquals(ServerConfiguration.Reason.INVALID_SCHEMA, failure.reason());
  }

  @Test
  void addsAServerInTheLayoutTheFileHas() throws Exception {
    var path = file(PRETTY);
    var plan = ServersFile.open(path).add(server("second", 25581, true, NEW_KEY, "/sites/new"));
    assertTrue(plan.valid(), plan.problems().toString());
    var written = after(plan, path);
    // The old text is kept up to the closing brace, then the new entry follows in its style.
    var old = PRETTY.substring(0, PRETTY.lastIndexOf("}\n"));
    assertTrue(written.startsWith(old.stripTrailing()), written);
    assertTrue(
        written.contains(
            ",\n  \"second\": {\n    \"key\": \""
                + NEW_KEY
                + "\",\n    \"port\": 25581,\n    \"sandbox\": true,\n    \"sites\": ["),
        written);
    assertTrue(written.endsWith("}\n"));
    var second = ServerConfiguration.read(path).servers();
    assertEquals(3, second.size());
    assertEquals(
        server("second", 25581, true, NEW_KEY, "/sites/new"),
        second.stream().filter(s -> s.name().equals("second")).findFirst().orElseThrow());
  }

  @Test
  void addsToAnEmptyFileAndToACompactOne() throws Exception {
    var path = file("{}\n");
    var plan = ServersFile.open(path).add(server("a", 1, false, MAIN_KEY, "/a"));
    assertEquals(
        "{\n  \"a\": {\n    \"key\": \""
            + MAIN_KEY
            + "\",\n    \"port\": 1,\n    \"sandbox\": false,\n    \"sites\": [\n      \"/a\"\n    ]\n  }\n}\n",
        after(plan, path));

    var compact =
        file(
            "{\"a\":{\"key\":\""
                + MAIN_KEY
                + "\",\"port\":1,\"sandbox\":false,\"sites\":[\"/a\"]}}");
    var added = ServersFile.open(compact).add(server("b", 2, true, NEW_KEY, "/b", "/c"));
    assertEquals(
        "{\"a\":{\"key\":\""
            + MAIN_KEY
            + "\",\"port\":1,\"sandbox\":false,\"sites\":[\"/a\"]},\"b\":{\"key\":\""
            + NEW_KEY
            + "\",\"port\":2,\"sandbox\":true,\"sites\":[\"/b\",\"/c\"]}}",
        after(added, compact));
  }

  @Test
  void writesTheShapeOfThePinnedEngineFixtureBackThroughTheContractReader() throws Exception {
    Path fixture = directory.resolve("fixture.json");
    try (var input = getClass().getResourceAsStream("/contracts/servers/servers.json")) {
      assertNotNull(input);
      Files.copy(input, fixture);
    }
    var original = Files.readString(fixture);
    var plan =
        ServersFile.open(fixture).add(server("harbor-test", 25590, true, NEW_KEY, "/sites/harbor"));
    assertTrue(plan.valid(), plan.problems().toString());
    var written = after(plan, fixture);
    assertTrue(
        written.startsWith(original.substring(0, original.lastIndexOf('}')).stripTrailing()));
    assertEquals(3, ServerConfiguration.read(fixture).servers().size());
  }

  @Test
  void editsEveryMemberAndRenamesAServer() throws Exception {
    var path = file(PRETTY);
    var plan =
        ServersFile.open(path)
            .replace(
                "sandbox-1",
                server(
                    "scratch", 25999, false, NEW_KEY, "/sites/one", "/sites/two", "/sites/three"));
    assertTrue(plan.valid(), plan.problems().toString());
    after(plan, path);
    var servers = ServerConfiguration.read(path).servers();
    assertEquals(List.of("main", "scratch"), servers.stream().map(Server::name).toList());
    assertEquals(
        server("scratch", 25999, false, NEW_KEY, "/sites/one", "/sites/two", "/sites/three"),
        servers.get(1));
    assertEquals(
        server(
            "main",
            25575,
            false,
            MAIN_KEY,
            "/home/maintainer/sites/harbor",
            "/home/maintainer/sites/rail-yard"),
        servers.get(0));
  }

  @Test
  void addsASiteToAnInlineListAndToAListOnSeveralLines() throws Exception {
    var path = file(PRETTY);
    var inline = ServersFile.open(path).addSite("sandbox-1", "/sites/extra");
    assertTrue(inline.valid(), inline.problems().toString());
    var multi = ServersFile.open(path).addSite("main", "/sites/extra");
    assertTrue(multi.valid(), multi.problems().toString());
    var written = after(multi, path);
    assertTrue(
        written.contains("\"/home/maintainer/sites/rail-yard\",\n      \"/sites/extra\"\n    ]"),
        written);
    var again = ServersFile.open(path).addSite("sandbox-1", "/sites/extra");
    assertEquals(
        PRETTY
            .replace(
                "\"/home/maintainer/sites/rail-yard\"\n",
                "\"/home/maintainer/sites/rail-yard\",\n      \"/sites/extra\"\n")
            .replace(
                "[\"/home/maintainer/sites/harbor\"], \"sandbox\"",
                "[\"/home/maintainer/sites/harbor\", \"/sites/extra\"], \"sandbox\""),
        after(again, path));
  }

  @Test
  void refusesInvalidChangesAndSaysWhy() throws Exception {
    var path = file(PRETTY);
    var file = ServersFile.open(path);
    record Case(ServersFile.Plan plan, String says) {}
    for (var refused :
        List.of(
            new Case(file.add(server("a", 0, false, NEW_KEY, "/a")), "port is a whole number"),
            new Case(file.add(server("a", 65536, false, NEW_KEY, "/a")), "port is a whole number"),
            new Case(file.add(server("main", 9, false, NEW_KEY, "/a")), "already exists"),
            new Case(file.add(server("Main", 9, false, NEW_KEY, "/a")), "lowercase letter"),
            new Case(file.add(server("", 9, false, NEW_KEY, "/a")), "lowercase letter"),
            new Case(file.add(server("a", 9, false, "bad key", "/a")), "The key may hold"),
            new Case(file.add(server("a", 9, false, "", "/a")), "The key may hold"),
            new Case(file.add(server("a", 9, false, NEW_KEY)), "at least one site"),
            new Case(file.add(server("a", 9, false, NEW_KEY, "relative/dir")), "not an absolute"),
            new Case(file.add(server("a", 25575, false, NEW_KEY, "/a")), "already used by main"),
            new Case(file.add(server("a", 9, false, NEW_KEY, "/a", "/a")), "already listed"),
            new Case(
                file.add(server("a", 9, false, NEW_KEY, "/a/b", "/a/c/../b")), "already listed"),
            new Case(file.addSite("main", "/home/maintainer/sites/harbor"), "already lists"),
            new Case(file.addSite("main", "/home/maintainer/sites/./harbor/"), "already lists"),
            new Case(file.addSite("nobody", "/x"), "no server named nobody"),
            new Case(
                file.replace("nobody", server("nobody", 9, false, NEW_KEY, "/x")),
                "no server named nobody"),
            new Case(
                file.replace("main", server("sandbox-1", 25575, false, MAIN_KEY, "/x")),
                "already exists"))) {
      assertFalse(refused.plan().valid(), refused.says());
      assertTrue(
          refused.plan().problems().stream().anyMatch(p -> p.contains(refused.says())),
          refused.says() + " in " + refused.plan().problems());
      assertThrows(IllegalStateException.class, refused.plan()::maskedAfter);
      assertThrows(IllegalStateException.class, refused.plan()::write);
    }
    assertEquals(PRETTY, Files.readString(path), "a refused plan writes nothing");
  }

  @Test
  void aServerKeepsItsOwnPortWhenOnlyAnotherMemberChanges() throws Exception {
    var plan =
        ServersFile.open(file(PRETTY))
            .replace(
                "main",
                server(
                    "main",
                    25575,
                    true,
                    MAIN_KEY,
                    "/home/maintainer/sites/harbor",
                    "/home/maintainer/sites/rail-yard"));
    assertTrue(plan.valid(), plan.problems().toString());
  }

  @Test
  void planningWritesNothingAndOnlyWriteChangesTheFile() throws Exception {
    var path = file(PRETTY);
    var before = Files.readAllBytes(path);
    var plan = ServersFile.open(path).add(server("a", 9, false, NEW_KEY, "/a"));
    assertTrue(plan.valid());
    plan.maskedBefore();
    plan.maskedAfter();
    assertArrayEquals(before, Files.readAllBytes(path));
    try (Stream<Path> files = Files.list(directory)) {
      assertEquals(1, files.count());
    }
  }

  @Test
  void aKeyNeverReachesTheMaskedTextsTheSummaryOrAProblem() throws Exception {
    var plan =
        ServersFile.open(file(PRETTY))
            .replace(
                "main", server("main", 25575, false, NEW_KEY, "/home/maintainer/sites/harbor"));
    assertTrue(plan.valid(), plan.problems().toString());
    for (var shown :
        List.of(plan.maskedBefore(), plan.maskedAfter(), plan.summary(), plan.toString())) {
      for (var key : List.of(MAIN_KEY, SANDBOX_KEY, NEW_KEY))
        assertFalse(shown.contains(key), shown);
    }
    // A key that changes shows as changed even though neither side shows it.
    assertTrue(plan.maskedBefore().contains("(old key hidden)"));
    assertTrue(plan.maskedAfter().contains("(new key hidden)"));
    assertTrue(plan.maskedBefore().contains("(key hidden)"), "another entry's key is still hidden");

    var refused = ServersFile.open(file(PRETTY)).add(server("a", 0, false, NEW_KEY, "/a"));
    assertFalse(refused.problems().toString().contains(NEW_KEY));
    assertFalse(refused.toString().contains(NEW_KEY));
  }

  @Test
  void anUnchangedKeyShowsTheSameOnBothSides() throws Exception {
    var plan = ServersFile.open(file(PRETTY)).addSite("main", "/sites/x");
    assertFalse(plan.maskedBefore().contains("old key"));
    assertFalse(plan.maskedAfter().contains("new key"));
    assertTrue(plan.maskedAfter().contains("/sites/x"));
  }

  @Test
  void keepsTheFilesPermissionsAndLeavesNoTemporaryFile() throws Exception {
    var path = file(PRETTY);
    var mode = PosixFilePermissions.fromString("rw-r-----");
    Files.setPosixFilePermissions(path, mode);
    var plan = ServersFile.open(path).add(server("a", 9, false, NEW_KEY, "/a"));
    plan.write();
    assertEquals(mode, Files.getPosixFilePermissions(path));
    try (Stream<Path> files = Files.list(directory)) {
      assertEquals(List.of(path), files.toList());
    }
    var private_ = PosixFilePermissions.fromString("rw-------");
    Files.setPosixFilePermissions(path, private_);
    ServersFile.open(path).add(server("b", 10, false, NEW_KEY, "/b")).write();
    assertEquals(private_, Files.getPosixFilePermissions(path));
  }

  @Test
  void warnsWhenOthersCanReadTheFileAndWhenASiteGoesThroughALink() throws Exception {
    var path = file(PRETTY);
    Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-r--r--"));
    var real = Files.createDirectories(directory.resolve("real"));
    var link = Files.createSymbolicLink(directory.resolve("link"), real);
    var plan =
        ServersFile.open(path)
            .add(
                server(
                    "a", 9, false, NEW_KEY, link.toString(), directory.resolve("gone").toString()));
    assertTrue(plan.valid(), plan.problems().toString());
    var warnings = String.join("\n", plan.warnings());
    assertTrue(warnings.contains("Other users on this machine can read this file"), warnings);
    assertTrue(warnings.contains("symbolic link"), warnings);
    assertTrue(warnings.contains(real.toRealPath().toString()), warnings);
    assertTrue(warnings.contains("is not a folder on this machine"), warnings);
  }

  @Test
  void refusesToWriteOverAFileThatChangedAfterThePlanWasMade() throws Exception {
    var path = file(PRETTY);
    var plan = ServersFile.open(path).add(server("a", 9, false, NEW_KEY, "/a"));
    var elsewhere = PRETTY.replace("25575", "25576");
    Files.writeString(path, elsewhere);
    assertThrows(ServersFile.ChangedException.class, plan::write);
    assertEquals(elsewhere, Files.readString(path));
  }

  @Test
  void aFailedWriteSaysNothingAboutTheKeyAndLeavesTheFile() throws Exception {
    var path = file(PRETTY);
    var plan = ServersFile.open(path).add(server("a", 9, false, NEW_KEY, "/a"));
    var readOnly = PosixFilePermissions.fromString("r-xr-xr-x");
    Files.setPosixFilePermissions(directory, readOnly);
    try {
      var failure = assertThrows(IOException.class, plan::write);
      assertFalse(failure.getMessage().contains(NEW_KEY));
      var detail = failure.getCause().getMessage();
      assertTrue(detail.endsWith("Exception"), detail);
      assertFalse(detail.contains(NEW_KEY));
      assertFalse(failure.getMessage().contains(detail));
    } finally {
      Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwxr-xr-x"));
    }
    assertEquals(PRETTY, Files.readString(path));
    try (Stream<Path> files = Files.list(directory)) {
      assertEquals(1, files.count());
    }
  }

  @Test
  void unreadableInputKeepsTheExactReasonOutOfTheHeadline() throws Exception {
    var path = file(PRETTY);
    var plan = ServersFile.open(path).add(server("a", 9, false, NEW_KEY, "/a"));
    Files.delete(path);
    Files.createDirectory(path);

    var failure = assertThrows(IOException.class, plan::write);
    var reason = ServerConfiguration.Reason.NOT_REGULAR.name();
    assertEquals(reason, failure.getCause().getMessage());
    assertFalse(failure.getMessage().contains(reason));
    assertTrue(Files.isDirectory(path));
  }

  @Test
  void aSymbolicLinkOrMissingFileCannotBeOpenedForEditing() throws Exception {
    var path = file(PRETTY);
    var link = Files.createSymbolicLink(directory.resolve("link.json"), path);
    assertEquals(
        ServerConfiguration.Reason.NOT_REGULAR,
        assertThrows(ServerConfiguration.ReadException.class, () -> ServersFile.open(link))
            .reason());
    assertThrows(
        ServerConfiguration.ReadException.class,
        () -> ServersFile.open(directory.resolve("missing.json")));
  }

  @Test
  void escapesQuotesAndBackslashesInSitePathsAndReadsThemBack() throws Exception {
    var path = file("{}");
    var site = "C:\\sites\\\"odd\"";
    var plan = ServersFile.open(path).add(server("win", 9, false, NEW_KEY, site));
    assertTrue(plan.valid(), plan.problems().toString());
    after(plan, path);
    assertEquals(List.of(site), ServerConfiguration.read(path).servers().get(0).sites());
  }
}
