package org.assemblyengine.studio.lsp;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.TestExecutionExceptionHandler;

/// Keeps track of the language servers a test starts against stand-in processes, so a failure says
/// how each stand-in ended and what it wrote to standard error.
///
/// A test that fails because a stand-in left early otherwise shows only the symptom on the client
/// side, such as a request that was never answered. Register one per test class with
/// `@RegisterExtension` and pass each server through [#track]. After each test every tracked server
/// is closed and its process awaited, so a stand-in that logs into the test's temporary directory
/// cannot write while the directory is being deleted.
public final class FakeServers implements TestExecutionExceptionHandler, AfterEachCallback {
  /// An engine that publishes the findings a test sends it, for the version it names, or for no
  /// version when it names none, as for a closed file. `test/status` sends the status that follows
  /// a compile's findings, of the `versions` and `context` it is given, and `test/stop` ends the
  /// process as a crash would. `ae/setContext` counts its generations from 1 in each process.
  /// `ae/elements` waits for a compile, and `test/compile-stopped` stops it as the compile
  /// process's exit does, refusing every query that waits. After `test/refuse-context` every later
  /// process refuses `ae/setContext` as the engine refuses a world snapshot that has gone, and
  /// after `test/refuse-snapshot` every later process refuses the snapshot it names. A process
  /// keeps the snapshot and registry it was given until a request changes them.
  public static final String PLACED_SCRIPT =
      """
      import sys,json,os
      def send(v):
        b=json.dumps(v).encode(); sys.stdout.buffer.write(('Content-Length: %d\\r\\n\\r\\n'%len(b)).encode()+b); sys.stdout.buffer.flush()
      def recv():
        headers={}
        while True:
          line=sys.stdin.buffer.readline()
          if not line: sys.exit(0)
          if line in (b'\\r\\n',b'\\n'): break
          k,v=line.decode().split(':',1); headers[k.lower()]=v.strip()
        return json.loads(sys.stdin.buffer.read(int(headers['content-length'])))
      def finding(f):
        if isinstance(f,dict): return f
        return {'range':{'start':{'line':f[1],'character':f[2]},'end':{'line':f[1],'character':f[3]}},'severity':1,'code':'AE1','message':f[0],'data':{'cause':'test','member':None}}
      generation=0; pending=[]; snap=None; reg=None
      while True:
        m=recv(); method=m.get('method'); i=m.get('id')
        if method=='initialize': send({'jsonrpc':'2.0','id':i,'result':{'capabilities':{'positionEncoding':'utf-16'}}})
        elif method=='test/publish':
          p=m['params']
          d={'uri':p['uri'],'diagnostics':[finding(f) for f in p['findings']]}
          if 'version' in p: d['version']=p['version']
          send({'jsonrpc':'2.0','method':'textDocument/publishDiagnostics','params':d})
          send({'jsonrpc':'2.0','id':i,'result':None})
        elif method=='test/refuse-context':
          open('refuse-context','w').close()
          send({'jsonrpc':'2.0','id':i,'result':None})
        elif method=='test/refuse-snapshot':
          open('refuse-'+m['params']['selector'],'w').close()
          send({'jsonrpc':'2.0','id':i,'result':None})
        elif method=='ae/setContext' and (os.path.exists('refuse-context') or (m['params'].get('snapshot') and os.path.exists('refuse-'+m['params']['snapshot']))):
          send({'jsonrpc':'2.0','id':i,'error':{'code':-32803,'message':'Context rejected','data':{'problems':[{'input':'snapshot','message':'Snapshot not found'}]}}})
        elif method=='ae/setContext':
          generation+=1; p=m['params']
          if 'snapshot' in p: snap={'selector':p['snapshot'],'origin':'stored'} if p['snapshot'] else None
          if 'registry' in p: reg={'selector':p['registry'],'origin':'stored'} if p['registry'] else None
          send({'jsonrpc':'2.0','id':i,'result':{'generation':generation,'snapshot':snap,'registry':reg}})
        elif method=='test/status':
          p=m.get('params') or {}
          send({'jsonrpc':'2.0','method':'ae/status','params':{'compile':1,'context':p.get('context',generation),'versions':p.get('versions',{}),'checks':[]}})
          send({'jsonrpc':'2.0','id':i,'result':None})
        elif method=='ae/elements': pending.append(i)
        elif method=='test/compile-stopped':
          send({'jsonrpc':'2.0','method':'ae/compile/stopped','params':{'reason':'exited'}})
          for q in pending: send({'jsonrpc':'2.0','id':q,'error':{'code':-32803,'message':'Compile stopped','data':{'reason':'exited'}}})
          pending=[]
          send({'jsonrpc':'2.0','id':i,'result':None})
        elif method=='test/stop': sys.exit(1)
        elif method=='shutdown': send({'jsonrpc':'2.0','id':i,'result':None})
        elif method=='exit': sys.exit(0)
      """;

  private final List<LiveLanguageServer> servers = new ArrayList<>();

  /// Remembers a server for the failure report and returns it.
  public synchronized LiveLanguageServer track(LiveLanguageServer server) {
    servers.add(server);
    return server;
  }

  @Override
  public void afterEach(ExtensionContext context) throws InterruptedException {
    List<LiveLanguageServer> started;
    synchronized (this) {
      started = List.copyOf(servers);
    }
    for (var server : started) server.close();
    long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
    for (var server : started)
      while (server.state() != LanguageServer.State.STOPPED && System.nanoTime() < deadline)
        Thread.sleep(5);
  }

  @Override
  public void handleTestExecutionException(ExtensionContext context, Throwable failure)
      throws Throwable {
    String report = report();
    if (report.isEmpty()) throw failure;
    throw new AssertionError(failure + "\n" + report, failure);
  }

  private synchronized String report() {
    var text = new StringBuilder();
    for (int i = 0; i < servers.size(); i++) {
      var server = servers.get(i);
      text.append("server ").append(i + 1).append(" is ").append(server.state());
      server
          .exit()
          .ifPresentOrElse(
              exit ->
                  text.append(", exit status ")
                      .append(exit.status())
                      .append(", stderr:\n  ")
                      .append(String.join("\n  ", exit.stderr())),
              () -> text.append(", no exit recorded"));
      text.append('\n');
    }
    return text.toString().stripTrailing();
  }
}
