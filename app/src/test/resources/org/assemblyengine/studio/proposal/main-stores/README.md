# Checkpoint stores as main writes them

Sites and checkpoint stores written by Studio's own classes at commit `bc685bfc`, before Studio
held every kit (manifest format 2). `MainStoresTest` opens them with the current classes.

Each folder has `site/`, the site's files as that version left them, and `store/`, the site's folder
under the checkpoints directory. A test copies both and puts `store/` where the store of its copy of
`site/` belongs. `store/site.txt` held a temporary path and is overwritten, since nothing reads it.

| Folder | What that version did |
|---|---|
| `open-turn` | Started an agent turn and left its review open. The design names `wall.aekit`, a kit nine folders deep and a curve. `spare.aekit` is named by nothing, so the checkpoint does not hold it. A component store under `.ae/earthworks` is declared. |
| `accepted-new-kit` | Accepted a change that added `data/kits/new.aekit` and the design file naming it. |
| `held-new-kit` | The same, then undid the acceptance, which deleted the new kit and left the review held. |
| `stopped-undo` | The same, but the undo crashed after its last deletion and before recording it, leaving `restore.json`. |

## Making them again

`MakeStores.java.txt` beside this file is the program. It has to run against the classes of the
version whose stores are wanted, here `bc685bfc`, with the runtime classpath of `:app` as `$CP`:

```sh
mkdir old old-classes maker
git archive bc685bfc app/src/main/java studio-api/src/main/java | tar -x -C old
javac -proc:none -d old-classes -cp "$CP" $(find old -name '*.java')
cp app/src/test/resources/org/assemblyengine/studio/proposal/main-stores/MakeStores.java.txt maker/MakeStores.java
javac -proc:none -d maker -cp "old-classes:$CP" maker/MakeStores.java
java -cp "maker:old-classes:$CP" org.assemblyengine.studio.proposal.MakeStores out
```

`open-turn`, `accepted-new-kit`, `held-new-kit` and `stopped-undo` appear under `out`.
