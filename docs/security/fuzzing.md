# Quick Search diagnostic responses

The diagnostic view reads search responses for one table. The generated test uses two synthetic hits. It keeps one valid hit, including its display label and highlights, and changes the other hit’s table, composite document ID, record key or source shape. It uses bounded IDs with a colon inside the key and varies the order of the hits.

The view must return only the authorized hit. An ID in the allowed set grants no access to a different table. The response must omit removed labels and highlights, hide the maximum score and replace the total. Malformed hit lists must return no raw content. The test uses no search service.

## Run and replay

In a JDK 21 checkout use the repository Maven wrapper with the arguments below. The extended CI job uses Maven 3.9.11, the same version as the wrapper. Use private Maven settings for QRun registry access.

```sh
mvn -B -ntp -pl base -am -Dtest=ProbeResponseFuzzTest -Dsurefire.failIfNoSpecifiedTests=false -DquickSearch.fuzzIterations=16384 -DquickSearch.fuzzSeed=20261218 test
```

The Maven job tests 4,096 cases per push, including changes proposed on trusted branches. The extended job tests 16,384 cases weekly and on version tags. Run the extended job on a minor or major release candidate before tagging. Its publishing job depends on the required checks. The default local test uses 256 cases. The reproducible seed is 20261218. The generated loop rejects iteration counts outside 1–65,536.

Replay the reported seed and iteration count on the same commit. Reduce a failing case to a synthetic regression test, triage it and resolve the failure before merging. Keep real data, prompts and credentials out of any new input. Report suspected security defects through [the private reporting process](../../SECURITY.md).
