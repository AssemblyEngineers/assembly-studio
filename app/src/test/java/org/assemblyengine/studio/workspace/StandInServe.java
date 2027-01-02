package org.assemblyengine.studio.workspace;

import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.studio.cli.Engine;

/// A stand-in `ae serve`, launched by a stand-in engine folder.
public final class StandInServe {
  private StandInServe() {}

  /// Installs an engine in `folder` whose `ae` runs the stand-in, which logs what it receives and
  /// its environment to `log`. The script is kept in `scripts`.
  ///
  /// @return the engine, by its real path
  public static Engine install(Path folder, Path scripts, Path log) throws Exception {
    var script = scripts.resolve("serve.py");
    Files.writeString(
        script,
        """
        import sys,json,os,time
        # Keep one file open so the final exit message cannot recreate a log unlinked by TempDir.
        log=open(sys.argv[1], 'a', buffering=1)
        def send(v):
          b=json.dumps(v).encode(); sys.stdout.buffer.write(('Content-Length: %d\\r\\n\\r\\n'%len(b)).encode()+b); sys.stdout.buffer.flush()
        def recv():
          h={}
          while True:
            l=sys.stdin.buffer.readline()
            if not l: sys.exit(0)
            if l in (b'\\r\\n',b'\\n'): break
            k,v=l.decode().split(':',1); h[k.lower()]=v.strip()
          return json.loads(sys.stdin.buffer.read(int(h['content-length'])))
        log.write(json.dumps({'started':True,'home':'HOME' in os.environ,'tz':os.environ.get('TZ')})+'\\n')
        ctx={'generation':0,'snapshot':None,'registry':None}
        while True:
          m=recv(); method=m.get('method'); i=m.get('id'); p=m.get('params') or {}
          log.write(json.dumps(m)+'\\n')
          if method=='initialize':
            send({'jsonrpc':'2.0','id':i,'result':{'capabilities':{'positionEncoding':'utf-16','experimental':{'ae':{'protocol':1,'status':True,'serve':{'namespaces':['job','scene','tool','workspace'],'protocol':1}}}}}})
          elif method=='ae/setContext':
            chosen=[p[n] for n in ('snapshot','registry') if isinstance(p.get(n),str)]
            gone=os.path.exists(sys.argv[1]+'.refuse-d')
            bad=[n for n in ('snapshot','registry') if isinstance(p.get(n),str) and (p[n][0]=='e' or p[n][0]=='d' and gone)]
            # A digest that starts with 8 or 9 is slow to load, and one that starts with e is refused.
            # One that starts with d is refused once a file beside the log says so, as a stored
            # file is that has gone since it was chosen.
            if any(c[0] in '89' for c in chosen): time.sleep(0.5)
            # One that starts with c is not answered for while a file beside the log says to hold.
            while any(c[0]=='c' for c in chosen) and os.path.exists(sys.argv[1]+'.hold-c'): time.sleep(0.02)
            # None is answered for while the hold file for every world is there.
            while chosen and os.path.exists(sys.argv[1]+'.hold'): time.sleep(0.02)
            if bad:
              send({'jsonrpc':'2.0','id':i,'error':{'code':-32803,'message':'Context rejected','data':{'problems':[{'input':n} for n in bad]}}})
              continue
            for name in ('snapshot','registry'):
              if name in p: ctx[name]=None if p[name] is None else {'selector':p[name],'origin':'client'}
            ctx['generation']+=1
            send({'jsonrpc':'2.0','id':i,'result':ctx})
          elif method=='ae/elements':
            send({'jsonrpc':'2.0','id':i,'result':{'elements':[],'versions':{},'stale':True,'snapshot':None}})
          elif method=='ae/scene/tiles':
            send({'jsonrpc':'2.0','id':i,'result':{'assets':p.get('assets'),'compile':None,'stale':False,'tiles':[],'versions':{}}})
          elif method=='shutdown': send({'jsonrpc':'2.0','id':i,'result':None})
          elif method=='exit': sys.exit(0)
        """);
    Files.createDirectories(folder);
    var ae = folder.resolve("ae");
    Files.writeString(ae, "#!/bin/sh\nexec python3 '" + script + "' '" + log + "'\n");
    if (!ae.toFile().setExecutable(true)) throw new java.io.IOException("cannot make ae run");
    return Engine.of(folder);
  }
}
