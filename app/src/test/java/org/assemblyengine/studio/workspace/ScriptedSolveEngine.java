package org.assemblyengine.studio.workspace;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;

/// Connects a window to a scripted engine, for tests that need a running engine and no solve of its
/// own. It holds a design with no elements unless a test gives some, agrees with whatever version
/// of each file the editor last sent, and offers the test extension's solvers and one survey,
/// `ridge`. It reports the findings a test asks it to with `test/publish`. A job it starts never
/// ends, unless a test gave it a reason to stop with `test/stop` first. A member reply names the
/// element that starts where the request asks, and `test/members` holds back or refuses the replies
/// for the elements it names and gives an element a solve state of its own. `test/check` holds back
/// the element lists, which leaves a design check running.
final class ScriptedSolveEngine {
  private ScriptedSolveEngine() {}

  static void connect(LanguageServer lsp, Path site, Path scripts) throws Exception {
    connect(lsp, site, scripts, "[]", "{\"members\": [], \"solved\": {\"solution\": \"absent\"}}");
  }

  /// @param elements the `ae/elements` rows, as JSON
  /// @param reply the `members` and `solved` of an element's member reply, as a JSON object
  static void connect(LanguageServer lsp, Path site, Path scripts, String elements, String reply)
      throws Exception {
    var script = scripts.resolve("scripted-solve-engine.py");
    Files.writeString(
        script,
        SCRIPT.replace("@ELEMENTS@", Json.encode(elements)).replace("@REPLY@", Json.encode(reply)));
    var session = (LanguageServerSession) lsp;
    session.connect(List.of("python3", script.toString()), site);
    EngineWaits.awaitReady(session);
  }

  private static final String SCRIPT =
      """
      import json, sys

      docs = {}
      stops = []
      hold, fail, states, held = [], [], {}, []
      checking, checks = False, []

      def send(message):
        body = json.dumps(dict(jsonrpc='2.0', **message)).encode()
        sys.stdout.buffer.write(b'Content-Length: %d\\r\\n\\r\\n' % len(body) + body)
        sys.stdout.buffer.flush()

      while True:
        size = None
        while (line := sys.stdin.buffer.readline()).strip():
          if line.lower().startswith(b'content-length:'): size = int(line.split(b':')[1])
        if size is None: break
        m = json.loads(sys.stdin.buffer.read(size))
        method = m.get('method')
        p = m.get('params') or {}
        if method == 'exit': break
        r = None
        if method == 'initialize':
          serve = dict(namespaces=['job', 'tool', 'workspace'], protocol=1)
          r = dict(capabilities=dict(positionEncoding='utf-16',
                   experimental=dict(ae=dict(protocol=1, serve=serve))))
        elif method in ('textDocument/didOpen', 'textDocument/didChange'):
          d = p['textDocument']
          docs[d['uri'].rsplit('/', 1)[1]] = d['version']
        elif method == 'textDocument/didClose':
          docs.pop(p['textDocument']['uri'].rsplit('/', 1)[1], None)
        elif method == 'ae/setContext':
          r = dict(generation=1, snapshot=None, registry=None)
        elif method == 'ae/elements':
          r = dict(elements=json.loads(@ELEMENTS@), versions=docs, stale=False, snapshot='1' * 64)
          if checking:
            checks.append(dict(id=m['id'], result=r))
            continue
        elif method == 'test/check':
          checking = p.get('hold', False)
          if not checking:
            for reply in checks: send(reply)
            checks = []
        elif method == 'ae/workspace/members':
          element = dict(kind='test_link', component='fixture.test', name='a')
          for row in json.loads(@ELEMENTS@):
            if (row['path'], row['range']['start']['line']) == (p['path'], p['start']['line']):
              element = {key: row[key] for key in ('kind', 'component', 'name')}
          r = dict(compile=1, snapshot='1' * 64, versions=docs, stale=False, element=element,
                   **json.loads(@REPLY@))
          name = element['name']
          if name in states: r['solved'] = dict(solution=states[name])
          if name in fail:
            send(dict(id=m['id'], error=dict(code=-32603, message='No reply.')))
            continue
          if name in hold:
            held.append((name, dict(id=m['id'], result=r)))
            continue
        elif method == 'test/members':
          hold, fail = p.get('hold', []), p.get('fail', [])
          states.update(p.get('states', {}))
          for name, reply in held:
            if name not in hold: send(reply)
          held = [entry for entry in held if entry[0] in hold]
        elif method == 'test/publish':
          name = p['uri'].rsplit('/', 1)[1]
          if name in docs: p['version'] = docs[name]
          note = json.dumps(dict(jsonrpc='2.0', method='textDocument/publishDiagnostics',
                                 params=p)).encode()
          sys.stdout.buffer.write(b'Content-Length: %d\\r\\n\\r\\n' % len(note) + note)
        elif method == 'test/stop':
          box = dict(min=[0, 0, 0], max=[1, 1, 1])
          stops = [dict(reason=p['reason'], box=box)]
        elif method == 'ae/job/result' and stops:
          r = dict(job='a' * 64, outcome='stopped', files=[], edit=None,
                   report=dict(summary=stops[0]['reason'], stops=stops))
        elif method == 'ae/job/start':
          r = dict(job='a' * 64, directory='.ae/jobs/' + 'a' * 64 + '/')
        elif method == 'ae/job/list':
          r = dict(jobs=[dict(component='fixture.test', name='link', kinds=['test_link'])],
                   surveys=[dict(component='fixture.test', name='ridge', settings=[])])
        elif method == 'ae/tool/list':
          r = dict(tools=[])
        if 'id' in m and (method != 'ae/job/result' or stops):
          send(dict(id=m['id'], result=r))
      """;
}
