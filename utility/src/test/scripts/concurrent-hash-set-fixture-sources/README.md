# ConcurrentHashSet fixture sources

These exact historical source files are used only to verify the checked-in serialized fixtures. They are outside the Maven source and resource directories.

| Snapshot | Source commit |
| --- | --- |
| legacy | `ab14cbdd4a023ada3cd4c07a97b8a11b55f9f3e1` |
| v1 | `aeafd2279ae30e604fb57ebb42b2199fd2b25a16` |

Both snapshots were extracted from `utility/src/main/java/com/networknt/utility/ConcurrentHashSet.java`. The v1 commit was on the original PR branch and may not be reachable after a squash or rebase merge. Keeping both snapshots here allows verification from a shallow checkout without network access or Git history.

Do not edit these sources or overwrite the corresponding golden fixtures. For a new serialization format, add a new versioned fixture instead.

Use Eclipse Temurin JDK 25.0.5.1+2 to verify the bytes:

```sh
JAVA_HOME=/path/to/temurin25 bash utility/src/test/scripts/generate-concurrent-hash-set-fixtures.sh utility/src/test/resources/com/networknt/utility
```
