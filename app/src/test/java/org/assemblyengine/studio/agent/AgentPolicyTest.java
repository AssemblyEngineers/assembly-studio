package org.assemblyengine.studio.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentPolicyTest {
  private static final Map<String, String> SHELL =
      Map.of("PATH", "/opt/homebrew/bin:/usr/bin:/bin", "HOME", "/home/example");

  private static Map<String, Object> options(AgentPolicy policy) {
    return Json.object(Json.object(policy.meta().get("claudeCode")).get("options"));
  }

  private static Map<String, Object> permissions(AgentPolicy policy) {
    return Json.object(Json.object(options(policy).get("settings")).get("permissions"));
  }

  @Test
  void aWorldAgentGetsOnlyItsAssemblyAndProtectsTheWorldRecords(
      @org.junit.jupiter.api.io.TempDir Path folder) throws IOException {
    var root = folder.toRealPath();
    var declaration = root.resolve(WorldFormat.FORMAT);
    Files.createDirectories(declaration.getParent());
    Files.writeString(declaration, WorldFormat.newDeclaration("hall", "bay"));
    var world = WorldFormat.read(root, "hall", "bay");
    var policy = AgentPolicy.forSession(root, Path.of("/e/ae"), List.of(), world);
    var rules = permissions(policy);
    var named = "//" + AgentPolicy.gitignore(root.toString().substring(1));
    var allow = Json.array(rules.get("allow"));
    assertTrue(allow.contains("Edit(" + named + "/bay/**/*.ae)"));
    assertTrue(allow.contains("Edit(" + named + "/bay/data/**)"));
    assertFalse(allow.contains("Edit(" + named + "/**/*.ae)"));
    assertTrue(Json.array(rules.get("deny")).contains("Edit(" + named + "/.ae-world/**)"));
    assertTrue(
        Json.array(filesystem(policy).get("denyWrite"))
            .contains(root.resolve(".ae-world/reviews").toString()));
    assertTrue(
        policy
            .instructions()
            .contains("plan --snapshot <snapshot> --registry <registry> --assembly bay"));
    assertTrue(policy.instructions().contains(".ae-world/plans"));
    assertThrows(IOException.class, () -> AgentPolicy.forSession(root, null, List.of(), null));
  }

  @Test
  void bashDenialsMatchExecutablesAndNotAssemblyOptions(@TempDir Path folder) throws IOException {
    var root = folder.toRealPath();
    var declaration = root.resolve(WorldFormat.FORMAT);
    Files.createDirectories(declaration.getParent());
    for (var assembly : List.of("world", "apply")) {
      Files.writeString(declaration, WorldFormat.newDeclaration("hall", assembly));
      var world = WorldFormat.read(root, "hall", assembly);
      var rules = permissions(AgentPolicy.forSession(root, Path.of("/e/ae"), List.of(), world));
      for (var json : List.of("", "--json ")) {
        var plan = "/e/ae " + json + "plan --snapshot a --registry b --assembly " + assembly;
        assertFalse(matchesBash(rules.get("deny"), plan), plan);
        assertTrue(matchesBash(rules.get("ask"), plan), plan);
        for (var program : List.of("ae", "assembly", "./ae", "/opt/bin/assembly", "env ae")) {
          for (var command : List.of("world convert --assembly bay", "apply p-0000000000000000")) {
            var denied = program + " " + json + command;
            assertTrue(matchesBash(rules.get("deny"), denied), denied);
          }
        }
      }
    }
  }

  /// The generated Bash rules use only literal characters and stars, which also match spaces.
  private static boolean matchesBash(Object rules, String command) {
    for (var rule : Json.array(rules)) {
      var text = rule.toString();
      if (!text.startsWith("Bash(")) continue;
      var glob = text.substring(5, text.length() - 1);
      if (command.matches(Pattern.quote(glob).replace("*", "\\E.*\\Q"))) return true;
    }
    return false;
  }

  static AgentPolicy sample() {
    return new AgentPolicy(
        Path.of("/sites/harbor"),
        Path.of("/engines/dev/ae"),
        List.of(
            Path.of("/studio"), Path.of("/studio/servers.json"), Path.of("/config/servers.json")),
        SHELL);
  }

  /// The whole `_meta` for a sample site, as it goes on the wire, so any change to the policy is
  /// one a reviewer reads in `policy-meta.json`.
  @Test
  void aSampleSiteGetsExactlyThisMeta() throws Exception {
    var policy = sample();
    var expected =
        Files.readString(Path.of(getClass().getResource("policy-meta.json").toURI())).strip();
    assertEquals(expected, Json.encode(policy.meta()));
  }

  /// The keys the policy's safety rests on, read one by one from the sample, so a change to the
  /// golden file that weakens one fails here as well.
  @Test
  void theSampleKeepsEveryKeyItsSafetyRestsOn() {
    var policy = sample();
    var options = options(policy);
    assertEquals(List.of(), options.get("settingSources"));
    assertEquals(true, options.get("strictMcpConfig"));
    assertEquals(false, options.get("allowDangerouslySkipPermissions"));
    assertEquals(
        Map.of(
            "PATH",
            "/engines/dev:/opt/homebrew/bin:/usr/bin:/bin",
            "CLAUDE_BASH_MAINTAIN_PROJECT_WORKING_DIR",
            "1"),
        options.get("env"));
    var permissions = permissions(policy);
    assertEquals("default", permissions.get("defaultMode"));
    assertEquals("disable", permissions.get("disableBypassPermissionsMode"));
    assertEquals("disable", permissions.get("disableAutoMode"));
    assertEquals(true, permissions.get("blockReadsOutsideWorkingDirectories"));
    assertFalse(permissions.containsKey("additionalDirectories"), "no folder is added");
    for (var rule : Json.array(permissions.get("allow"))) {
      var text = rule.toString();
      assertTrue(
          text.startsWith("Read(//sites/harbor/")
              || text.startsWith("Edit(//sites/harbor/")
              || text.startsWith("Bash(/engines/dev/ae "),
          text);
      assertFalse(text.contains(" plan"), text);
      for (var command : AgentPolicy.REFUSED) assertFalse(text.contains(" " + command), text);
    }
    var deny = Json.array(permissions.get("deny"));
    for (var secret : List.of("//studio", "//studio/servers.json", "//config/servers.json"))
      for (var tool : List.of("Read", "Edit"))
        assertTrue(deny.contains(tool + "(" + secret + "/**)"), tool + " " + secret);
    var sandbox = Json.object(Json.object(options.get("settings")).get("sandbox"));
    assertEquals(true, sandbox.get("enabled"));
    assertEquals(true, sandbox.get("failIfUnavailable"));
    assertEquals(false, sandbox.get("allowUnsandboxedCommands"));
    assertEquals(false, sandbox.get("autoAllowBashIfSandboxed"));
    assertEquals(Map.of("allowedDomains", List.of()), sandbox.get("network"));
    var filesystem = filesystem(policy);
    assertEquals(
        List.of("~/", "/studio", "/studio/servers.json", "/config/servers.json"),
        filesystem.get("denyRead"));
    assertEquals(List.of("/sites/harbor", "/engines/dev"), filesystem.get("allowRead"));
    assertEquals(List.of("/sites/harbor/.ae/reviews"), filesystem.get("denyWrite"));
    assertFalse(filesystem.containsKey("allowWrite"), "commands write only where Claude Code lets");
  }

  @Test
  void noSettingsFileIsReadAndNoModeSkipsTheBuilder() {
    var options = options(new AgentPolicy(Path.of("/s"), Path.of("/e/ae"), SHELL));
    assertEquals(List.of(), options.get("settingSources"));
    assertEquals(true, options.get("strictMcpConfig"));
    assertEquals(false, options.get("allowDangerouslySkipPermissions"));
    var permissions = permissions(new AgentPolicy(Path.of("/s"), Path.of("/e/ae"), SHELL));
    assertEquals("default", permissions.get("defaultMode"));
    assertEquals("disable", permissions.get("disableBypassPermissionsMode"));
    assertEquals("disable", permissions.get("disableAutoMode"));
  }

  @Test
  void theSiteIsReadAndEditedByItsAbsolutePathAndTheEngineByItsOwn() {
    var permissions = permissions(new AgentPolicy(Path.of("/s"), Path.of("/e/ae"), SHELL));
    var allow = Json.array(permissions.get("allow"));
    assertEquals(
        List.of(
            "Read(//s/**)",
            "Edit(//s/**/*.ae)",
            "Edit(//s/data/**)",
            "Bash(/e/ae fmt --check)",
            "Bash(/e/ae check *)",
            "Bash(/e/ae explain *)",
            "Bash(/e/ae query *)",
            "Bash(/e/ae --json fmt --check)",
            "Bash(/e/ae --json check *)",
            "Bash(/e/ae --json explain *)",
            "Bash(/e/ae --json query *)",
            "Bash(/e/ae --help)",
            "Bash(/e/ae fmt --help)",
            "Bash(/e/ae fix --help)",
            "Bash(/e/ae prune --help)",
            "Bash(/e/ae check --help)",
            "Bash(/e/ae render --help)",
            "Bash(/e/ae query --help)",
            "Bash(/e/ae assets --help)",
            "Bash(/e/ae index --help)",
            "Bash(/e/ae explain --help)"),
        allow);
    assertEquals(
        List.of(
            "Edit(//s/.ae/**)",
            "Edit(//s/**/.*/**)",
            "Bash(/e/ae plan *)",
            "Bash(/e/ae --json plan *)"),
        permissions.get("ask"));
    var deny = Json.array(permissions.get("deny"));
    for (var command :
        List.of("apply", "rollback", "fetch", "info", "component", "receipt", "world"))
      for (var program : List.of("ae", "*/ae", "* ae", "assembly", "*/assembly", "* assembly")) {
        assertTrue(deny.contains("Bash(" + program + " " + command + "*)"), command);
        assertTrue(deny.contains("Bash(" + program + " --json " + command + "*)"), command);
      }
    assertEquals(84, deny.size());
    // Nothing the agent may run without asking reaches a server or writes a world.
    for (var rule : allow)
      for (var command : AgentPolicy.REFUSED)
        assertFalse(rule.toString().contains(" " + command), rule.toString());
  }

  private static Map<String, Object> filesystem(AgentPolicy policy) {
    var sandbox = Json.object(Json.object(options(policy).get("settings")).get("sandbox"));
    return Json.object(sandbox.get("filesystem"));
  }

  /// A servers file outside the home folder, such as `/config/servers.json`, is refused to the file
  /// tools, to commands Claude Code knows read files, such as cat, and to the sandbox. A read
  /// refused is never shown: one that asked could be allowed, and the keys would be in the pane.
  @Test
  void aServersFileAnywhereIsRefusedNotAsked(@TempDir Path temporary) throws Exception {
    var real = Files.createDirectories(temporary.resolve("config")).resolve("servers.json");
    Files.writeString(real, "{}");
    var link = Files.createSymbolicLink(temporary.resolve("servers-link.json"), real);
    var policy =
        new AgentPolicy(
            Path.of("/s"), Path.of("/e/ae"), List.of(Path.of("/config/servers.json"), link), SHELL);
    var permissions = permissions(policy);
    assertEquals(true, permissions.get("blockReadsOutsideWorkingDirectories"));
    var deny = Json.array(permissions.get("deny"));
    var hidden = Json.array(filesystem(policy).get("denyRead"));
    for (var path : List.of(Path.of("/config/servers.json"), link, real.toRealPath())) {
      var named = "//" + AgentPolicy.gitignore(path.toString().substring(1));
      for (var tool : List.of("Read", "Edit")) {
        assertTrue(deny.contains(tool + "(" + named + ")"), tool + " " + path);
        assertTrue(deny.contains(tool + "(" + named + "/**)"), tool + " " + path);
      }
      assertTrue(hidden.contains(path.toString()), path.toString());
      for (var rule : Json.array(permissions.get("allow")))
        assertFalse(rule.toString().contains(path.toString()), rule.toString());
      for (var rule : Json.array(permissions.get("ask")))
        assertFalse(rule.toString().contains(path.toString()), rule.toString());
    }
    assertEquals("~/", hidden.getFirst());
    assertFalse(policy.instructions().contains("servers"), "the agent is not told where they are");
  }

  /// Studio's preferences folder can't be refused whole when the site is in it, or the site could
  /// not be read. Its servers files still are.
  @Test
  void aFolderThatHoldsTheSiteIsNotRefusedWhole() {
    var policy =
        new AgentPolicy(
            Path.of("/prefs/sites/harbor"),
            null,
            List.of(Path.of("/prefs"), Path.of("/prefs/servers.json")),
            SHELL);
    var deny = Json.array(permissions(policy).get("deny"));
    assertFalse(deny.contains("Read(//prefs/**)"), deny.toString());
    assertTrue(deny.contains("Read(//prefs/servers.json)"), deny.toString());
  }

  @Test
  void everyServersFileStudioKnowsIsASecret(@TempDir Path temporary) throws Exception {
    var preferences = new StudioPreferences(temporary.resolve("studio/preferences.properties"));
    var chosen = temporary.resolve("chosen/servers.json");
    preferences.setServerSelection(chosen, "main");
    var site = Files.createDirectories(temporary.resolve("harbor"));
    var remembered = temporary.resolve("elsewhere/servers.json");
    SiteStateStore.open(preferences.siteStatesDirectory(), site)
        .save(SiteState.empty().withServers(remembered, "main", null));
    var other = Files.createDirectories(temporary.resolve("other"));
    var alsoRemembered = Path.of("/config/servers.json");
    SiteStateStore.open(preferences.siteStatesDirectory(), other)
        .save(SiteState.empty().withServers(alsoRemembered, "main", null));
    var secrets = AgentPolicy.secrets(preferences);
    assertTrue(secrets.contains(preferences.directory()), secrets.toString());
    assertTrue(secrets.contains(preferences.directory().resolve("servers.json")));
    assertTrue(secrets.contains(chosen), secrets.toString());
    assertTrue(secrets.contains(remembered), secrets.toString());
    assertTrue(secrets.contains(alsoRemembered), secrets.toString());
  }

  /// Edits are allowed without asking only where Review shows them: design files anywhere in the
  /// site and the files under data. Any other edit, such as a script or the site's settings, asks.
  @Test
  void onlyEditsReviewShowsAreAllowedWithoutAsking() {
    var allow = Json.array(permissions(new AgentPolicy(Path.of("/s"), null, SHELL)).get("allow"));
    var edits =
        allow.stream().map(Object::toString).filter(rule -> rule.startsWith("Edit(")).toList();
    assertEquals(List.of("Edit(//s/**/*.ae)", "Edit(//s/data/**)"), edits);
    // A design file in a dot folder isn't shown in Review, so it asks: an ask wins over an allow.
    assertTrue(
        Json.array(permissions(new AgentPolicy(Path.of("/s"), null, SHELL)).get("ask"))
            .contains("Edit(//s/**/.*/**)"));
  }

  /// An installed engine keeps `ae`, `lib` and the Java it runs in one folder, as Studio installs
  /// one; another has `bin/ae` with `lib` one level up. The folder that holds `lib` is the one
  /// opened, and a `jdk` that is a link is opened where it leads.
  @Test
  void theEnginesOwnFoldersAreOpenedAndNothingAbove(@TempDir Path temporary) throws Exception {
    var installed = Files.createDirectories(temporary.resolve("runtime"));
    Files.createDirectories(installed.resolve("lib"));
    Files.createDirectories(installed.resolve("jdk/bin"));
    var program = Files.writeString(installed.resolve("ae"), "#!/bin/sh\n");
    var real = installed.toRealPath();
    assertEquals(Set.of(installed, real), Set.copyOf(AgentPolicy.engineFolders(program)));
    var policy = new AgentPolicy(Path.of("/s"), program, SHELL);
    assertTrue(Json.array(filesystem(policy).get("allowRead")).contains(real.toString()));
    assertTrue(
        Json.array(permissions(policy).get("allow")).contains("Bash(" + program + " check *)"));

    var bin = Files.createDirectories(temporary.resolve("dist/bin"));
    Files.createDirectories(temporary.resolve("dist/lib"));
    var java = Files.createDirectories(temporary.resolve("java-elsewhere"));
    Files.createSymbolicLink(temporary.resolve("dist/jdk"), java);
    var folders = AgentPolicy.engineFolders(bin.resolve("ae"));
    assertTrue(folders.contains(temporary.resolve("dist")), folders.toString());
    assertTrue(folders.contains(java.toRealPath()), folders.toString());
    assertFalse(folders.contains(temporary), folders.toString());
  }

  /// Studio installs engines in its preferences folder, and the sandbox doesn't open a folder
  /// inside one it hides. The preferences folder is then hidden by each of its entries, down to the
  /// engine's, so the engine runs and everything else in it stays hidden.
  @Test
  void anEngineInstalledInThePreferencesFolderStillRuns(@TempDir Path temporary) throws Exception {
    var preferences = Files.createDirectories(temporary.resolve("studio")).toRealPath();
    var engine = Files.createDirectories(preferences.resolve("runtimes/1"));
    Files.createDirectories(engine.resolve("lib"));
    var other = Files.createDirectories(preferences.resolve("runtimes/0"));
    var sites = Files.createDirectories(preferences.resolve("sites"));
    var settings = Files.writeString(preferences.resolve("preferences.properties"), "");
    var servers = preferences.resolve("servers.json");
    var policy =
        new AgentPolicy(Path.of("/s"), engine.resolve("ae"), List.of(preferences, servers), SHELL);
    assertFalse(policy.engineShut());
    var hidden = Json.array(filesystem(policy).get("denyRead"));
    for (var path : List.of(other, sites, settings, servers))
      assertTrue(hidden.contains(path.toString()), path + " in " + hidden);
    for (var path : List.of(preferences, preferences.resolve("runtimes"), engine))
      assertFalse(hidden.contains(path.toString()), path + " in " + hidden);
    assertTrue(Json.array(filesystem(policy).get("allowRead")).contains(engine.toString()));
    // Claude Code hides from the sandbox what a Read deny rule names, so the rules name the same.
    var deny = Json.array(permissions(policy).get("deny"));
    var named = "//" + AgentPolicy.gitignore(preferences.toString().substring(1));
    assertFalse(deny.contains("Read(" + named + "/**)"), deny.toString());
    assertTrue(deny.contains("Read(" + named + "/sites/**)"), deny.toString());
    assertTrue(deny.contains("Read(" + named + "/runtimes/0/**)"), deny.toString());
    assertTrue(deny.contains("Read(" + named + "/servers.json)"), deny.toString());
  }

  /// An engine whose folder holds the home folder, Studio's preferences or a servers file can't be
  /// opened to the agent's commands without opening those. It is not, no engine command runs
  /// without asking, and the agent is not told that any does.
  @Test
  void anEngineFolderThatHoldsWhatIsHiddenIsNotOpened() {
    var cases =
        List.of(
            new AgentPolicy(Path.of("/s"), Path.of("/ae"), SHELL),
            new AgentPolicy(Path.of("/s"), Path.of("/home/ae"), SHELL),
            new AgentPolicy(Path.of("/s"), Path.of("/home/example/ae"), SHELL),
            new AgentPolicy(
                Path.of("/s"), Path.of("/e/ae"), List.of(Path.of("/e/conf/servers.json")), SHELL),
            new AgentPolicy(
                Path.of("/s"), Path.of("/e/bin/ae"), List.of(Path.of("/e/prefs")), SHELL));
    for (var policy : cases) {
      var engine = policy.engine().orElseThrow().toString();
      assertTrue(policy.engineShut(), engine);
      assertEquals(List.of("/s"), filesystem(policy).get("allowRead"), engine);
      for (var rule : Json.array(permissions(policy).get("allow")))
        assertFalse(rule.toString().startsWith("Bash("), engine + " " + rule);
      var told = policy.instructions();
      assertFalse(told.contains("without asking"), told);
      assertTrue(told.contains("the builder is asked before each run"), told);
    }
    assertFalse(new AgentPolicy(Path.of("/s"), Path.of("/e/ae"), SHELL).engineShut());
    assertFalse(
        new AgentPolicy(
                Path.of("/s"), Path.of("/prefs/runtimes/1/ae"), List.of(Path.of("/prefs")), SHELL)
            .engineShut(),
        "an engine Studio installed in its preferences folder is opened, and the rest stays hidden");
  }

  /// An engine at a path a rule can't name runs only when asked, so the agent is not told
  /// otherwise.
  @Test
  void anEngineThatAsksIsNotSaidToRunWithoutAsking() {
    var told = new AgentPolicy(Path.of("/s"), Path.of("/My Engines/ae"), SHELL).instructions();
    assertFalse(told.contains("without asking"), told);
    assertTrue(told.contains("the builder is asked before each run"), told);
  }

  @Test
  void anEngineWithAnotherNameIsRefusedByThatNameToo() {
    var deny =
        Json.array(
            permissions(new AgentPolicy(Path.of("/s"), Path.of("/e/engine"), SHELL)).get("deny"));
    assertTrue(deny.contains("Bash(*/engine apply*)"));
    assertTrue(deny.contains("Bash(engine --json fetch*)"));
  }

  /// A path the agent would have to quote, or one with a wildcard in it, can't be named in a Bash
  /// rule as written. Such an engine is asked about each time, and still refused what reaches a
  /// server.
  @Test
  void anEngineAtAPathARuleCannotNameIsAskedAbout() {
    for (var engine : List.of("/My Engines/ae", "/e*/ae", "/e'x/ae")) {
      var permissions = permissions(new AgentPolicy(Path.of("/s"), Path.of(engine), SHELL));
      var allow = Json.array(permissions.get("allow"));
      assertEquals(
          List.of("Read(//s/**)", "Edit(//s/**/*.ae)", "Edit(//s/data/**)"), allow, engine);
      assertTrue(Json.array(permissions.get("deny")).contains("Bash(*/ae apply*)"), engine);
    }
  }

  @Test
  void aSiteWithWildcardCharactersIsNamedAsItIs() {
    var allow =
        Json.array(permissions(new AgentPolicy(Path.of("/a [b]/c*?"), null, SHELL)).get("allow"));
    assertEquals(
        List.of(
            "Read(//a \\[b\\]/c\\*\\?/**)",
            "Edit(//a \\[b\\]/c\\*\\?/**/*.ae)",
            "Edit(//a \\[b\\]/c\\*\\?/data/**)"),
        allow);
  }

  @Test
  void aSiteReachedThroughALinkIsNamedBothWays(@TempDir Path temporary) throws Exception {
    var real = Files.createDirectories(temporary.resolve("real-site"));
    var link = Files.createSymbolicLink(temporary.resolve("linked-site"), real);
    var engine = Files.createDirectories(temporary.resolve("engine")).resolve("ae");
    var policy = new AgentPolicy(link, engine, SHELL);
    var allow = Json.array(permissions(policy).get("allow"));
    var linked = "//" + AgentPolicy.gitignore(link.toString().substring(1)) + "/**";
    var actual = "//" + AgentPolicy.gitignore(real.toRealPath().toString().substring(1)) + "/**";
    assertTrue(allow.contains("Read(" + linked + ")"), allow.toString());
    assertTrue(allow.contains("Read(" + actual + ")"), allow.toString());
    var actualFolder = actual.substring(0, actual.length() - "/**".length());
    assertTrue(allow.contains("Edit(" + actualFolder + "/**/*.ae)"), allow.toString());
    var sandbox = Json.object(Json.object(options(policy).get("settings")).get("sandbox"));
    var readable = Json.array(Json.object(sandbox.get("filesystem")).get("allowRead"));
    assertTrue(readable.contains(link.toString()));
    assertTrue(readable.contains(real.toRealPath().toString()));
    assertTrue(readable.contains(engine.getParent().toRealPath().toString()));
  }

  @Test
  void theSandboxCannotBeLeftOffAndHidesTheHomeFolder() {
    var sandbox =
        Json.object(
            Json.object(
                    options(new AgentPolicy(Path.of("/s"), Path.of("/e/ae"), SHELL))
                        .get("settings"))
                .get("sandbox"));
    assertEquals(true, sandbox.get("enabled"));
    assertEquals(true, sandbox.get("failIfUnavailable"));
    assertEquals(false, sandbox.get("allowUnsandboxedCommands"));
    assertEquals(false, sandbox.get("autoAllowBashIfSandboxed"));
    var filesystem = Json.object(sandbox.get("filesystem"));
    assertEquals(List.of("~/"), filesystem.get("denyRead"));
    assertEquals(List.of("/s", "/e"), filesystem.get("allowRead"));
    assertEquals(List.of("/s/.ae/reviews"), filesystem.get("denyWrite"));
    assertEquals(Map.of("allowedDomains", List.of()), sandbox.get("network"));
  }

  @Test
  void theEnginesFolderComesFirstOnThePath() {
    var policy = new AgentPolicy(Path.of("/s"), Path.of("/e/ae"), SHELL);
    assertEquals("/e:/opt/homebrew/bin:/usr/bin:/bin", policy.environment().get("PATH"));
    assertEquals(
        Map.of(
            "PATH",
            policy.environment().get("PATH"),
            "CLAUDE_BASH_MAINTAIN_PROJECT_WORKING_DIR",
            "1"),
        options(policy).get("env"));
    assertEquals(
        "/opt/homebrew/bin:/usr/bin:/bin",
        new AgentPolicy(Path.of("/s"), null, SHELL).environment().get("PATH"));
    assertEquals(
        "/e:/usr/bin:/bin",
        new AgentPolicy(Path.of("/s"), Path.of("/e/ae"), Map.of()).environment().get("PATH"));
  }

  @Test
  void onlyWhatTheAgentNeedsToStartAndSignInIsPassedOn() {
    var shell = new TreeMap<String, String>();
    for (var name :
        List.of(
            "HOME",
            "USER",
            "LOGNAME",
            "SHELL",
            "TMPDIR",
            "LANG",
            "LC_ALL",
            "LC_CTYPE",
            "TERM",
            "TZ",
            "HTTPS_PROXY",
            "no_proxy",
            "ANTHROPIC_API_KEY",
            "ANTHROPIC_BASE_URL",
            "CLAUDE_CONFIG_DIR",
            "CLAUDE_CODE_OAUTH_TOKEN",
            "CLAUDE_CODE_USE_BEDROCK",
            "CLAUDE_CODE_USE_VERTEX",
            "CLAUDE_CODE_USE_FOUNDRY",
            "CLAUDE_CODE_USE_ANTHROPIC_AWS",
            "CLAUDE_CODE_USE_ANTHROPIC_GOOGLE_CLOUD",
            "CLAUDE_CODE_USE_MANTLE",
            "NODE_EXTRA_CA_CERTS",
            "AE_LOG")) shell.put(name, "kept " + name);
    var dropped =
        List.of(
            "GITEA_TOKEN",
            "GITHUB_TOKEN",
            "GEMINI_API_KEY",
            "AWS_SECRET_ACCESS_KEY",
            "SSH_AUTH_SOCK",
            "YNAB_API_TOKEN",
            "CLAUDECODE",
            "CLAUDE_CODE_MESSAGING_TOKEN",
            "CLAUDE_CODE_MESSAGING_SOCKET",
            "CLAUDE_CODE_SESSION_ID",
            "CLAUDE_CODE_CHILD_SESSION",
            "CLAUDE_CODE_ENTRYPOINT",
            "CLAUDE_PID",
            "NODE_AUTH_TOKEN",
            "NODE_OPTIONS",
            "NODE_PATH",
            "CLAUDE_CODE_EXECUTABLE",
            "CLAUDE_CODE_USE_SOMETHING_NEW",
            "CLAUDE_ENV_FILE",
            "npm_config_registry",
            "npm_config__authToken",
            "NPM_CONFIG_//registry.npmjs.org/:_password",
            "JAVA_TOOL_OPTIONS");
    for (var name : dropped) shell.put(name, "planted");
    shell.put("PATH", "/usr/bin");
    var environment = new AgentPolicy(Path.of("/s"), Path.of("/e/ae"), shell).environment();
    for (var name : dropped) assertFalse(environment.containsKey(name), name);
    var expected = new TreeMap<String, String>();
    shell.forEach((name, value) -> {
      if (value.startsWith("kept ")) expected.put(name, value);
    });
    expected.put("PATH", "/e:/usr/bin");
    expected.put("CLAUDE_BASH_MAINTAIN_PROJECT_WORKING_DIR", "1");
    assertEquals(expected, environment);
  }

  @Test
  void theAgentIsToldItsEngineItsSiteAndWhatNeverToRun() {
    var told = new AgentPolicy(Path.of("/sites/harbor"), Path.of("/engines/dev/ae"), SHELL);
    var text = told.instructions();
    assertTrue(text.contains("the folder /sites/harbor. Work only inside this folder."), text);
    assertTrue(text.contains("in Review"), text);
    assertTrue(text.contains("for this site is /engines/dev/ae. Run it by that path"), text);
    assertTrue(text.contains("/engines/dev/ae fmt --check"), text);
    assertTrue(text.contains("/engines/dev/ae plan"), text);
    assertTrue(
        text.contains("Never run apply, rollback, fetch, info, component, receipt or world"), text);
    // The snapshot and block list are the site's, as each message's site details give them.
    assertTrue(
        text.contains(
            "run exactly /engines/dev/ae plan --snapshot <snapshot> --registry <registry>"),
        text);
    assertTrue(text.contains("such as the whole site and tiles of it"), text);
    // A design already in the world is said to be so, not left to read as a problem.
    assertTrue(text.contains("AE5007 with cause nothing_written"), text);
    // Nothing needs fixing only when nothing is released: a rename leaves the cells owned by none.
    assertTrue(
        text.contains("If the plan releases no element, the design is already in the world"), text);
    assertTrue(text.contains("the new name owns none of those cells"), text);
    assertTrue(text.contains("the design is already in the world"), text);
    // The forms that run without asking, so small variations don't come to the builder.
    assertTrue(text.contains("no cd, ;, &&, pipe, loop or echo around it"), text);
    assertTrue(text.contains("never with a script"), text);
    assertTrue(text.contains("When the builder denies a request"), text);
    // The two language rules the engine added: block state in properties, later element wins a
    // cell.
    assertTrue(text.contains("takes block state in properties"), text);
    assertTrue(text.contains("properties = { facing = south hinge = left }"), text);
    assertTrue(text.contains("the element written later takes a cell two elements share"), text);
    assertFalse(text.contains("servers"), text);
    var none = new AgentPolicy(Path.of("/s"), null, SHELL).instructions();
    assertTrue(none.contains("no engine for this site yet, so don't run any ae program"), none);
    assertEquals(
        Map.of("append", text), told.meta().get("systemPrompt"), "the prompt is the one source");
  }

  /// The engine's help runs nothing. The agent read it through the shell, which asked each time, so
  /// its exact forms are allowed, never with a wildcard and never for plan or a refused command.
  @Test
  void theEnginesHelpRunsWithoutAsking() {
    var allow =
        Json.array(
            permissions(new AgentPolicy(Path.of("/s"), Path.of("/e/ae"), SHELL)).get("allow"));
    assertTrue(allow.contains("Bash(/e/ae --help)"));
    assertTrue(allow.contains("Bash(/e/ae query --help)"));
    assertTrue(allow.contains("Bash(/e/ae fmt --help)"));
    for (var rule : allow)
      if (rule.toString().endsWith("--help)"))
        assertFalse(rule.toString().contains("*"), rule.toString());
    for (var command : AgentPolicy.REFUSED)
      assertFalse(allow.contains("Bash(/e/ae " + command + " --help)"), command);
    assertFalse(allow.contains("Bash(/e/ae plan --help)"));
    // The prompt names exactly the words whose help is allowed, and no other.
    var told = new AgentPolicy(Path.of("/s"), Path.of("/e/ae"), SHELL).instructions();
    var words = new ArrayList<String>();
    for (var rule : allow) {
      var text = rule.toString();
      if (text.startsWith("Bash(/e/ae ")
          && text.endsWith(" --help)")
          && !text.equals("Bash(/e/ae --help)"))
        words.add(text.substring("Bash(/e/ae ".length(), text.length() - " --help)".length()));
    }
    assertTrue(
        told.contains("--help after one of these command words: " + String.join(", ", words) + "."),
        told);
  }

  /// Claude Code makes a `.claude/.cc-writes` folder in whatever folder the shell is in before each
  /// sandboxed command, so a shell left in a plan's folder put one inside the plan. The shell goes
  /// back to the site after every command, for the agent's process and through the adapter alike.
  @Test
  void theAgentsShellGoesBackToTheSiteAfterEveryCommand() {
    var policy = new AgentPolicy(Path.of("/s"), Path.of("/e/ae"), SHELL);
    assertEquals("1", policy.environment().get("CLAUDE_BASH_MAINTAIN_PROJECT_WORKING_DIR"));
    assertEquals(
        "1",
        Json.object(options(policy).get("env")).get("CLAUDE_BASH_MAINTAIN_PROJECT_WORKING_DIR"));
    var overridden = new TreeMap<String, String>(SHELL);
    overridden.put("CLAUDE_BASH_MAINTAIN_PROJECT_WORKING_DIR", "0");
    assertEquals(
        "1",
        new AgentPolicy(Path.of("/s"), Path.of("/e/ae"), overridden)
            .environment()
            .get("CLAUDE_BASH_MAINTAIN_PROJECT_WORKING_DIR"));
  }

  @Test
  void siteSettingsWithRulesAreFoundAndLeftAsTheyAre(@TempDir Path site) throws Exception {
    assertEquals(List.of(), AgentPolicy.ignoredSettings(site));
    var folder = Files.createDirectories(site.resolve(".claude"));
    var local = folder.resolve("settings.local.json");
    var shared = folder.resolve("settings.json");
    Files.writeString(shared, "{\"permissions\":{\"allow\":[]},\"model\":\"x\"}");
    assertEquals(List.of(), AgentPolicy.ignoredSettings(site), "no rules in it");
    var rules = "{\"permissions\":{\"allow\":[\"Bash\",\"Read\"]}}";
    Files.writeString(local, rules);
    assertEquals(List.of(local), AgentPolicy.ignoredSettings(site));
    Files.writeString(shared, "{\"permissions\":{\"defaultMode\":\"acceptEdits\"}}");
    assertEquals(List.of(local, shared), AgentPolicy.ignoredSettings(site));
    Files.writeString(shared, "{ not json");
    assertEquals(List.of(local, shared), AgentPolicy.ignoredSettings(site), "can’t tell: say so");
    assertEquals(rules, Files.readString(local));
    assertEquals("{ not json", Files.readString(shared));
  }
}
