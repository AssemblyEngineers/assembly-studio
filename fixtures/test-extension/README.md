# Test extension

`fixture.test` exercises Inspector fields, settings, tool sessions and solvers. Its Studio module contributes a pane, toolbar, action, inspector section and two overlays. The `clearance` overlay has a dashed line with a height label, a box outline and a support marker that moves the camera when picked. The `terrain-section` profile is a deck line over a ground band with four support markers, one in each marker state. Picking a marker frames its cells, and picking on the chart draws the selected distance. The pane reports module start, action invocations, a picked support, a pick on the profile and close. A second toolbar item asks Studio to solve everything out of date. The `span` tool takes a test piece and two stations along a curved walk, and writes `carries`, `from` and `to` into a `test_span` element. The checked-in site has none, so add `test_span crossing {}` to a design file, or let the tool create one. Its walk is the same whichever piece is picked, since a session is told only the piece's name. A `test_link` with a `guard` box, such as `test_link a { guard = { min = [10, 4, 2] max = [14, 6, 5] } }`, has the `link` solver propose a protection over that box, so a review has a design edit to show. A `test_deck` has one optional setting, `kit`, which names a kit and defaults to the `plain` kit the component carries under `library/`. `ae component add` locks that library with the component. The checked-in component declares Studio API 1.9.0, since it calls that method. A copy built against 1.6.0 is kept in `app/src/test/resources/extensions/` so that the tests still load a module built against an earlier contract.

From the repository root, run `./gradlew :studio-testkit:check` to check the Studio module. To rebuild and relock, install the Engine runtime specified by `runtime.json` and run `./gradlew :app:testExtensionFixture`. Use `-PtestExtensionRuntime=/path/to/runtime` or set `AE_TEST_RUNTIME` to select the installation.

For a disposable rebuild, first run `./gradlew :studio-api:jar`, then use:

```sh
python3 fixtures/test-extension/build.py --runtime /path/to/runtime --site /path/to/new-site
```

The builder checks runtime hashes, compiles the three modules on separate classpaths and asks `ae component add` to write the lock. It defaults to Studio API 1.9.0, which the checked-in component needs. Use `--studio-api` to supply another API jar.
