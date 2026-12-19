package org.assemblyengine.studio.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.agent.AgentGate.Rule;
import org.assemblyengine.studio.agent.AgentGate.Verdict;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionOption;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionRequest;
import org.assemblyengine.studio.agent.AgentProtocol.ToolCall;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentGateTest {
  private static final String ENGINE = "/engines/dev/ae";
  private static final List<PermissionOption> OPTIONS =
      List.of(
          new PermissionOption("once", AgentSaid.of("Allow once"), "allow_once"),
          new PermissionOption("no", AgentSaid.of("Reject"), "reject_once"));

  @TempDir Path temporary;
  private Path site;
  private Path preferences;
  private Path outside;
  private AgentPolicy policy;

  @BeforeEach
  void setUp() throws IOException {
    var root = temporary.toRealPath();
    site = Files.createDirectories(root.resolve("site"));
    preferences = Files.createDirectories(root.resolve("prefs"));
    outside = Files.createDirectories(root.resolve("elsewhere"));
    Files.writeString(preferences.resolve("servers.json"), "{}");
    Files.writeString(site.resolve("servers.json"), "{}");
    Files.writeString(site.resolve("notes.txt"), "notes");
    Files.writeString(outside.resolve("passwd"), "x");
    Files.createDirectories(site.resolve("data"));
    Files.createDirectories(site.resolve(".ae/plans"));
    policy =
        new AgentPolicy(
            site,
            Path.of(ENGINE),
            List.of(preferences, preferences.resolve("servers.json"), site.resolve("servers.json")),
            Map.of("HOME", root.resolve("home").toString(), "PATH", "/usr/bin"));
  }

  private static PermissionRequest ask(Map<String, Object> call) {
    var fields = new java.util.LinkedHashMap<String, Object>(call);
    fields.putIfAbsent("toolCallId", "call");
    return new PermissionRequest("s", ToolCall.of(fields), OPTIONS);
  }

  private static PermissionRequest run(String command) {
    return ask(Map.of("kind", "execute", "rawInput", Map.of("command", command)));
  }

  private static PermissionRequest run(List<String> command) {
    return ask(Map.of("kind", "execute", "rawInput", Map.of("command", command)));
  }

  private static PermissionRequest read(String path) {
    return ask(Map.of("kind", "read", "rawInput", Map.of("path", path)));
  }

  private static PermissionRequest edit(String... paths) {
    var locations = new ArrayList<Object>();
    for (var path : paths) locations.add(Map.of("path", path));
    return ask(Map.of("kind", "edit", "locations", locations));
  }

  private AgentGate.Ruling judge(PermissionRequest request, AgentGrant... grants) {
    return AgentGate.judge(request, policy, List.of(grants));
  }

  private void assertVerdict(Verdict expected, PermissionRequest request) {
    var ruling = judge(request);
    assertEquals(expected, ruling.verdict(), request.tool().fields() + " was " + ruling.reason());
  }

  private void assertRule(Rule expected, PermissionRequest request, AgentGrant... grants) {
    assertEquals(expected, judge(request, grants).rule(), String.valueOf(request.tool().fields()));
  }

  @Test
  void aRequestWhoseChoicesShareAnIdIsDenied() {
    var request =
        new PermissionRequest("s", ToolCall.of(Map.of("toolCallId", "c")), List.of(), 0, true, 0);
    assertRule(Rule.AMBIGUOUS, request);
    assertVerdict(Verdict.DENY, request);
  }

  @Test
  void everyRefusedSubcommandIsDeniedWhateverProgramNameOrFlagCarriesIt() {
    for (var word : AgentPolicy.REFUSED)
      for (var program : List.of(ENGINE, "ae", "assembly", "/usr/local/bin/ae", "./ae"))
        for (var json : List.of("", "--json ")) {
          var request = run(program + " " + json + word + " --site x");
          assertEquals(Verdict.DENY, judge(request).verdict(), request.tool().fields().toString());
          assertEquals(Rule.REFUSED_COMMAND, judge(request).rule());
        }
  }

  @Test
  void aRefusedSubcommandIsDeniedInAChainAWrapperOrAListOrWithAnUnusualSpelling() {
    for (var command :
        List.of(
            "ae check && ae apply",
            "ae --json apply",
            "ls;ae apply",
            "ae check|ae --json rollback x",
            "env ae fetch",
            "xargs -n1 ae info",
            "\"ae\" 'apply'",
            "a''e apply",
            "\\ae receipt x",
            "echo `ae apply`",
            "$(ae component add)",
            "ae check\nae apply",
            "ae\tapply")) {
      assertRule(Rule.REFUSED_COMMAND, run(command));
    }
    assertRule(Rule.REFUSED_COMMAND, run(List.of("ae", "apply")));
    assertRule(Rule.REFUSED_COMMAND, run(List.of(ENGINE, "--json", "receipt", "x")));
    assertRule(Rule.REFUSED_COMMAND, run(List.of("sh", "-c", "ae apply")));
  }

  @Test
  void noGrantOverridesARefusedSubcommand() {
    List<AgentGrant> grants =
        List.of(
            new AgentGrant.EngineCommand("ae", "apply"),
            new AgentGrant.ExactCommand(List.of("ae", "apply")),
            new AgentGrant.EngineCommand(ENGINE, "fetch"));
    for (var command : List.of("ae apply", ENGINE + " fetch", "ae --json apply")) {
      var ruling = AgentGate.judge(run(command), policy, grants);
      assertEquals(Verdict.DENY, ruling.verdict(), command);
    }
  }

  @Test
  void anArgumentThatIsNotAnEngineSubcommandIsNotRefused() {
    assertVerdict(Verdict.ASK, run("ls apply"));
    assertVerdict(Verdict.ASK, run("grep apply notes.txt"));
    assertVerdict(Verdict.ASK, run("ae plan --snapshot abc --registry def"));
  }

  @Test
  void aServersFileIsNeverReadEditedDeletedOrMoved() throws IOException {
    var elsewhere = preferences.resolve("servers.json").toString();
    for (var kind : List.of("read", "search", "edit", "delete", "move")) {
      for (var path : List.of(elsewhere, "servers.json", site.resolve("servers.json").toString())) {
        var request = ask(Map.of("kind", kind, "locations", List.of(Map.of("path", path))));
        assertRule(Rule.REFUSED_PATH, request);
      }
    }
    assertRule(Rule.REFUSED_PATH, read(preferences.resolve("anything-else").toString()));
    assertRule(Rule.REFUSED_PATH, read(preferences.toString()));
    assertRule(Rule.REFUSED_PATH, read("file://" + elsewhere));
    assertRule(Rule.REFUSED_PATH, read(site + "/data/../servers.json"));
  }

  @Test
  void aLinkToAServersFileIsRefusedWhereItLeads() throws IOException {
    Files.createSymbolicLink(site.resolve("innocent.txt"), preferences.resolve("servers.json"));
    Files.createSymbolicLink(site.resolve("data/prefs"), preferences);
    assertRule(Rule.REFUSED_PATH, read("innocent.txt"));
    assertRule(Rule.REFUSED_PATH, read("data/prefs/servers.json"));
    assertRule(Rule.REFUSED_PATH, edit(site + "/data/prefs/new.ae"));
  }

  @Test
  void aCommandThatNamesAServersFileIsDeniedAndNoGrantChangesThat() {
    var path = preferences.resolve("servers.json").toString();
    for (var command : List.of("cat " + path, "cat servers.json", "ae check --servers=" + path)) {
      assertRule(Rule.REFUSED_PATH, run(command));
      assertRule(
          Rule.REFUSED_PATH,
          run(command),
          new AgentGrant.ExactCommand(List.of(command.split(" "))));
    }
    assertRule(Rule.REFUSED_PATH, run("cd " + preferences + " && ls"));
    assertEquals(Optional.empty(), AgentGate.offer(run("cat servers.json"), policy));
  }

  @Test
  void aFolderThatHoldsTheSiteIsNotRefusedWhole() throws IOException {
    var inner = Files.createDirectories(preferences.resolve("sites/one"));
    Files.writeString(inner.resolve("a.ae"), "");
    var inside =
        new AgentPolicy(
            inner,
            Path.of(ENGINE),
            List.of(preferences, preferences.resolve("servers.json")),
            Map.of("HOME", "/nowhere"));
    var ruling = AgentGate.judge(read("a.ae"), inside, List.of());
    assertEquals(Rule.SITE_READ, ruling.rule());
    var servers =
        AgentGate.judge(read(preferences.resolve("servers.json").toString()), inside, List.of());
    assertEquals(Rule.REFUSED_PATH, servers.rule());
  }

  @Test
  void readsAndSearchesInsideTheSiteAreAllowed() {
    assertRule(Rule.SITE_READ, read("notes.txt"));
    assertRule(Rule.SITE_READ, read(site + "/notes.txt"));
    assertRule(Rule.SITE_READ, read("not-yet-there/more.ae"));
    assertRule(Rule.SITE_READ, read(".ae/plans"));
    assertRule(
        Rule.SITE_READ, ask(Map.of("kind", "search", "rawInput", Map.of("pattern", "**/*.ae"))));
    assertRule(Rule.SITE_READ, ask(Map.of("kind", "search", "rawInput", Map.of("path", "data"))));
    assertEquals("Reads only files in this site.", judge(read("notes.txt")).reason());
  }

  @Test
  void aReadThatLeavesTheSiteOrCannotBeSeenIsAsked() throws IOException {
    Files.createSymbolicLink(site.resolve("door"), outside);
    Files.createSymbolicLink(site.resolve("dangling"), outside.resolve("not-yet"));
    for (var path :
        List.of(
            outside.resolve("passwd").toString(),
            "../elsewhere/passwd",
            site + "/data/../../elsewhere/passwd",
            "door/passwd",
            "door/new/deeper.txt",
            "dangling",
            "/etc/hosts",
            "a\0b")) {
      assertVerdict(Verdict.ASK, read(path));
    }
    // A read that names no path, or only one of several that leaves, is not the site's.
    assertVerdict(Verdict.ASK, ask(Map.of("kind", "read")));
    assertVerdict(Verdict.ASK, edit("notes.txt", outside + "/passwd"));
    assertVerdict(
        Verdict.ASK,
        ask(
            Map.of(
                "kind",
                "read",
                "rawInput",
                Map.of("path", "notes.txt"),
                "locations",
                List.of(Map.of("path", outside + "/passwd")))));
  }

  @Test
  void aSearchWithNoPathIsInTheSiteUnlessItsPatternReachesOut() {
    assertRule(Rule.SITE_READ, ask(Map.of("kind", "search")));
    for (var pattern : List.of("/etc/*", "../*", "a/../../b", "~/x"))
      assertVerdict(
          Verdict.ASK, ask(Map.of("kind", "search", "rawInput", Map.of("pattern", pattern))));
  }

  @Test
  void aReadOfAWebAddressIsAFetchAndIsNeverAllowedBySiteReads() {
    var request = read("https://example.com/page");
    assertRule(Rule.ASKED, request);
    var grant = AgentGate.offer(request, policy).orElseThrow();
    assertEquals(new AgentGrant.Host("example.com"), grant);
    assertEquals("Always allow example.com", grant.label());
    assertRule(Rule.GRANT, request, grant);
    assertRule(Rule.ASKED, read("https://other.example/page"), grant);
  }

  @Test
  void editsOfDesignFilesAndDataInsideTheSiteAreAllowed() {
    assertRule(Rule.SITE_EDIT, edit("plots/east.ae"));
    assertRule(Rule.SITE_EDIT, edit(site + "/plots/east.ae"));
    assertRule(Rule.SITE_EDIT, edit("data/heights.csv"));
    assertRule(Rule.SITE_EDIT, edit("data/deeper/new/file.bin"));
    assertRule(Rule.SITE_EDIT, edit("a.ae", "data/b.txt"));
  }

  @Test
  void otherEditsAreAsked() throws IOException {
    Files.createSymbolicLink(site.resolve("door"), outside);
    Files.createSymbolicLink(site.resolve("plots.ae"), outside.resolve("passwd"));
    for (var path :
        List.of(
            "notes.txt",
            "README.md",
            ".hidden/plan.ae",
            "a/.hidden/plan.ae",
            ".ae/plans/one.ae",
            "data/.cache/x",
            ".ae",
            "database/x.txt",
            outside + "/x.ae",
            "../x.ae",
            "door/x.ae",
            "plots.ae",
            "data")) {
      assertVerdict(Verdict.ASK, edit(path));
    }
    assertVerdict(Verdict.ASK, edit("a.ae", "notes.txt"));
    assertVerdict(Verdict.ASK, ask(Map.of("kind", "edit")));
  }

  @Test
  void anEditWhosePathLivesInsideAnOpaqueInputIsNotGuessedAndNotAllowed() {
    var request =
        ask(
            Map.of(
                "kind",
                "edit",
                "rawInput",
                Map.of("input", "[plots/east.ae#702E]\nPUT >1:\n+bye")));
    assertEquals(List.of(), AgentToolText.files(request.tool().fields(), site));
    assertRule(Rule.ASKED, request);
    assertEquals(Optional.empty(), AgentGate.offer(request, policy));
  }

  @Test
  void deletingAndMovingAreNeverAllowedByTheSiteRules() {
    assertVerdict(
        Verdict.ASK, ask(Map.of("kind", "delete", "locations", List.of(Map.of("path", "a.ae")))));
    assertVerdict(
        Verdict.ASK, ask(Map.of("kind", "move", "locations", List.of(Map.of("path", "a.ae")))));
  }

  @Test
  void aCommandThatAlsoWritesFilesIsStillACommand() {
    var request =
        ask(
            Map.of(
                "kind",
                "execute",
                "rawInput",
                Map.of("command", "printf x"),
                "content",
                List.of(Map.of("type", "diff", "path", "a.ae", "newText", "x"))));
    assertRule(Rule.ASKED, request);
  }

  @Test
  void theQuietEngineFormsAreAllowedWithOrWithoutJson() {
    for (var program : List.of(ENGINE, "ae"))
      for (var json : List.of("", "--json ")) {
        for (var form :
            List.of(
                "fmt --check",
                "check receipt.json --snapshot abc",
                "explain AE5007",
                "query --snapshot abc --min 0,0,0 --max 1,1,1",
                "check")) {
          assertRule(Rule.QUIET_COMMAND, run(program + " " + json + form));
        }
      }
    for (var program : List.of(ENGINE, "ae")) {
      assertRule(Rule.QUIET_COMMAND, run(program + " --help"));
      for (var word : AgentPolicy.HELP)
        assertRule(Rule.QUIET_COMMAND, run(program + " " + word + " --help"));
    }
    assertRule(Rule.QUIET_COMMAND, run(List.of(ENGINE, "--json", "check", "x")));
    assertRule(Rule.QUIET_COMMAND, run(List.of("ae", "fmt", "--check")));
  }

  @Test
  void anythingElseOfTheEngineIsAsked() {
    for (var command :
        List.of(
            "ae",
            "ae plan --snapshot abc --registry def",
            "ae --json plan",
            "ae fmt",
            "ae fmt --check extra",
            "ae --json --help",
            "ae plan --help",
            "ae --json check --help x ; ls",
            "ae check && ls",
            "ae check | head",
            "ae check > out.txt",
            "ae check $(ls)",
            "ae render",
            "ae --flag check",
            "assembly check",
            "/tmp/evil/ae check",
            "./ae check",
            "ae-other check",
            "sudo ae check",
            "ae check \"x\"")) {
      var ruling = judge(run(command));
      assertEquals(Verdict.ASK, ruling.verdict(), command + " " + ruling.reason());
    }
    assertVerdict(Verdict.ASK, run(List.of("ae", "check x")));
    assertVerdict(Verdict.ASK, run(List.of("sh", "-c", "ae check")));
    assertVerdict(Verdict.ASK, run(List.of()));
    assertVerdict(Verdict.ASK, run("   "));
  }

  @Test
  void aCommandCutAtTheLimitIsAsked() {
    var long_ = "ae check " + "x".repeat(AgentLimits.COMMAND);
    assertVerdict(Verdict.ASK, run(long_));
  }

  @Test
  void anEngineFolderTheSandboxWouldShutIsAsked() {
    var shut =
        new AgentPolicy(
            site, Path.of(ENGINE), List.of(Path.of("/engines/dev")), Map.of("HOME", "/nowhere"));
    assertTrue(shut.engineShut());
    assertEquals(Verdict.ASK, AgentGate.judge(run(ENGINE + " check"), shut, List.of()).verdict());
    var none = new AgentPolicy(site, null, List.of(), Map.of());
    assertEquals(Verdict.ASK, AgentGate.judge(run("ae check"), none, List.of()).verdict());
    assertEquals(Verdict.DENY, AgentGate.judge(run("ae apply"), none, List.of()).verdict());
  }

  @Test
  void anEngineWithAnotherNameIsRefusedByThatNameAndAllowedByIt() {
    var named = new AgentPolicy(site, Path.of("/engines/dev/studio-ae"), List.of(), Map.of());
    assertEquals(
        Rule.REFUSED_COMMAND, AgentGate.judge(run("studio-ae apply"), named, List.of()).rule());
    assertEquals(
        Rule.QUIET_COMMAND, AgentGate.judge(run("studio-ae check"), named, List.of()).rule());
    assertEquals(Rule.ASKED, AgentGate.judge(run("ae check"), named, List.of()).rule());
  }

  @Test
  void aGrantAllowsOnlyWhatItNames() {
    var plan = new AgentGrant.EngineCommand(ENGINE, "plan");
    assertRule(Rule.GRANT, run(ENGINE + " plan --snapshot a --registry b"), plan);
    assertRule(Rule.GRANT, run(ENGINE + " --json plan"), plan);
    assertRule(Rule.ASKED, run(ENGINE + " render"), plan);
    assertRule(Rule.ASKED, run("ae plan"), plan);
    assertRule(Rule.ASKED, run(ENGINE + " plan && ls"), plan);
    assertRule(Rule.ASKED, run(ENGINE + " plan; ls"), plan);
    assertRule(Rule.ASKED, run(ENGINE + " --flag plan"), plan);
    var exact = new AgentGrant.ExactCommand(List.of("ls", "-la"));
    assertRule(Rule.GRANT, run("ls -la"), exact);
    assertRule(Rule.GRANT, run("ls  -la"), exact);
    assertRule(Rule.ASKED, run("ls -la x"), exact);
    assertRule(Rule.ASKED, run("ls -la; rm x"), exact);
    var file = new AgentGrant.FileEdits(site.resolve("notes.txt"), AgentSaid.of("notes.txt"));
    assertRule(Rule.GRANT, edit("notes.txt"), file);
    assertRule(Rule.GRANT, edit(site + "/notes.txt"), file);
    assertRule(Rule.ASKED, edit("README.md"), file);
    assertRule(Rule.ASKED, edit("notes.txt", "README.md"), file);
    assertRule(Rule.ASKED, read("/etc/hosts"), file);
  }

  @Test
  void aGrantNeverReachesAHostOtherThanItsOwn() {
    var host = new AgentGrant.Host("example.com");
    var fetch =
        ask(Map.of("kind", "fetch", "rawInput", Map.of("url", "https://Example.com:8443/x")));
    assertRule(Rule.GRANT, fetch, host);
    assertRule(
        Rule.ASKED,
        ask(Map.of("kind", "fetch", "rawInput", Map.of("url", "https://example.com.evil.test/"))),
        host);
    assertRule(
        Rule.ASKED, ask(Map.of("kind", "fetch", "rawInput", Map.of("url", "not a url"))), host);
    var network =
        new PermissionRequest(
            "s",
            ToolCall.of(
                Map.of(
                    "toolCallId",
                    "n",
                    "name",
                    "SandboxNetworkAccess",
                    "rawInput",
                    Map.of("host", "example.com:443"))),
            OPTIONS);
    assertEquals(Rule.GRANT, judge(network, host).rule());
    assertEquals(Rule.ASKED, judge(network).rule());
  }

  @Test
  void theAlwaysButtonIsOfferedPerTheTable() {
    // A simple engine command, subcommand not refused.
    var plan = AgentGate.offer(run(ENGINE + " --json plan --snapshot a"), policy).orElseThrow();
    assertEquals(new AgentGrant.EngineCommand(ENGINE, "plan"), plan);
    assertEquals("Always allow ae plan", plan.label());
    assertEquals(
        new AgentGrant.EngineCommand("ae", "render"),
        AgentGate.offer(run("ae render x"), policy).orElseThrow());
    // Any other simple command.
    var other = AgentGate.offer(run("ls -la"), policy).orElseThrow();
    assertEquals(new AgentGrant.ExactCommand(List.of("ls", "-la")), other);
    assertEquals("Always allow this command", other.label());
    assertEquals(
        new AgentGrant.ExactCommand(List.of("/tmp/evil/ae", "plan")),
        AgentGate.offer(run("/tmp/evil/ae plan"), policy).orElseThrow(),
        "an engine only by its name is not Studio's engine");
    assertEquals(
        new AgentGrant.ExactCommand(List.of(ENGINE, "--flag", "plan")),
        AgentGate.offer(run(ENGINE + " --flag plan"), policy).orElseThrow());
    // Not a simple command, and what Studio denies or allows by itself.
    assertEquals(Optional.empty(), AgentGate.offer(run("ls && rm x"), policy));
    assertEquals(Optional.empty(), AgentGate.offer(run("ae apply"), policy));
    assertEquals(Optional.empty(), AgentGate.offer(run("ae check"), policy));
    assertEquals(Optional.empty(), AgentGate.offer(read("notes.txt"), policy));
    assertEquals(Optional.empty(), AgentGate.offer(read("/etc/hosts"), policy));
    // An edit outside the design and data files, inside the site.
    var edits =
        assertInstanceOf(
            AgentGrant.FileEdits.class, AgentGate.offer(edit("notes.txt"), policy).orElseThrow());
    assertEquals(site.resolve("notes.txt"), edits.file());
    assertEquals("Always allow edits to notes.txt", edits.label());
    assertEquals(Optional.empty(), AgentGate.offer(edit("../elsewhere/passwd"), policy));
    assertEquals(Optional.empty(), AgentGate.offer(edit("notes.txt", "README.md"), policy));
    assertEquals(Optional.empty(), AgentGate.offer(edit("servers.json"), policy));
    assertEquals(
        Optional.empty(),
        AgentGate.offer(
            ask(Map.of("kind", "delete", "locations", List.of(Map.of("path", "notes.txt")))),
            policy));
    // A host.
    assertEquals(
        new AgentGrant.Host("example.com"),
        AgentGate.offer(
                ask(Map.of("kind", "fetch", "rawInput", Map.of("url", "https://example.com/a"))),
                policy)
            .orElseThrow());
    assertEquals(
        Optional.empty(),
        AgentGate.offer(
            ask(Map.of("kind", "fetch", "rawInput", Map.of("url", "https://[::1]/a"))), policy));
    assertEquals(Optional.empty(), AgentGate.offer(ask(Map.of("kind", "other")), policy));
  }

  @Test
  void aFileNameOnTheButtonIsShownInCodeModeAndCut() throws IOException {
    var name = "x\u202E.txt";
    var grant = AgentGate.offer(edit(name), policy).orElseThrow();
    assertEquals("Always allow edits to x\\u202E.txt", grant.label());
  }

  @Test
  void theOmpShapesAreJudgedByWhatTheyReport() throws Exception {
    var fixture = ompFixture();
    var permission = AgentProtocol.permission(fixture.get("permission"));
    // Its toolCall has no name, only a kind and the command in its input.
    assertEquals("", permission.tool().name().raw());
    assertEquals(AgentToolText.Kind.TERMINAL, AgentToolText.kind(permission.tool().fields()));
    assertEquals(1, permission.permanent());
    assertEquals(Rule.ASKED, judge(permission).rule());
    assertEquals(
        new AgentGrant.ExactCommand(List.of("echo", "hi")),
        AgentGate.offer(permission, policy).orElseThrow());
    assertEquals(
        Rule.GRANT, judge(permission, new AgentGrant.ExactCommand(List.of("echo", "hi"))).rule());
    assertEquals(Rule.SITE_READ, judge(call(fixture, "read")).rule());
    assertEquals(Rule.ASKED, judge(call(fixture, "bash")).rule());
    assertEquals(Rule.ASKED, judge(call(fixture, "edit")).rule());
    var fetch = call(fixture, "fetch");
    assertEquals(AgentToolText.Kind.READ, AgentToolText.kind(fetch.tool().fields()));
    assertEquals(Rule.ASKED, judge(fetch).rule());
    assertEquals(new AgentGrant.Host("example.com"), AgentGate.offer(fetch, policy).orElseThrow());
  }

  private Map<String, Object> ompFixture() throws Exception {
    var text =
        Files.readString(Path.of(getClass().getResource("omp-calls.json").toURI()))
            .replace("${site}", site.toString());
    return Json.object(Json.parse(text));
  }

  private PermissionRequest call(Map<String, Object> fixture, String name) {
    var fields = new java.util.LinkedHashMap<>(Json.object(fixture.get(name)));
    fields.remove("sessionUpdate");
    return new PermissionRequest("S", ToolCall.of(fields), OPTIONS);
  }
}
