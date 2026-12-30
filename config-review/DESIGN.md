# Offline configuration review for light-4j

Design proposal for [issue #2848](https://github.com/networknt/light-4j/issues/2848) · 30 December 2026

> This proposal records the original design. The implementation combines the server and client request checks in [PR #3056](https://github.com/networknt/light-4j/pull/3056) for `master` and [PR #3055](https://github.com/networknt/light-4j/pull/3055) for `2.x`. See the [usage guide](README.md) for the supported options, examples and limits.

## Recommendation

Accept the enhancement in stages. Start with a standalone `config-review` module that explains which local configuration light-4j would select and which settings warrant attention. The first release should support the standard file loader, `server`, and the `request` section of `client`. Make other sections visibly out of scope. A clean report means the selected checks found no problems under the stated inputs. It says nothing about connectivity, credentials, application behavior or deployment readiness.

The highest-value question is **“Will this setting actually take effect?”** A YAML syntax check alone misses valid files that never get read, overrides with the wrong name, and accepted values that light-4j silently replaces.

## Evidence behind the design

Two isolated Maven tests ran against each of [master at 6be8ea3](https://github.com/networknt/light-4j/tree/6be8ea3e3be94410f568f17ab5492c0352921c76) and [2.x at bd3807c](https://github.com/networknt/light-4j/tree/bd3807c40b38d93d875fe0371234a013902b00f2). All four passed. They used the packaged templates, synthetic external files and values-only injection. No server was started.

| Input | Observed result | Design implication |
|---|---|---|
| Packaged `server.yml`, external `server.yaml` with port 29443, and `server.httpsPort: 19443` in `values.yml` | The configured HTTPS port was 19443. | Explain file selection before validating settings. |
| External `server.yml` containing only `enableHttp: true`, `httpPort: '18080'` and `workerThreads: 0` | The loaded map contained only three keys. ServerConfig accepted the quoted port, left HTTPS disabled and used 200 worker threads. | A selected file replaces the packaged template. Apply runtime conversion and correction rules. |
| Both `client.timeout: 170` and `client.request.timeout: 270` in `values.yml`, plus `client.maxRequestRetry: 2` | The stock client loaded a request timeout of 170 and an attempt limit of 2. | Derive external names from the selected template. Dotted paths alone are unreliable. |

The [schema generator](https://github.com/networknt/light-4j/blob/6be8ea3e3be94410f568f17ab5492c0352921c76/config/src/main/java/com/networknt/config/schema/generator/JsonSchemaGenerator.java#L285-L299) builds a root required list from annotated children. The generated [server schema](https://github.com/networknt/light-4j/blob/6be8ea3e3be94410f568f17ab5492c0352921c76/server-config/src/main/resources/config/server-schema.json#L1-L16) would reject the second fixture. Use versioned schemas for field names and structure, then verify requiredness, nullability and type conversions against each module. Avoid changing published schemas as a prerequisite.

## Proposed interface

Expose a small Java API, `ConfigReviewer.review(ReviewRequest) -> ReviewReport`, and a runnable JAR in the same module. Keep the CLI off the application runtime classpath. A proposed invocation is

```sh
java -jar config-review/target/config-review-*-cli.jar \
  --config-dir ./deployment/config \
  --modules server,client.request \
  --env-file ./review-env.json \
  --policy ./review-policy.yml \
  --format json
```

The reviewer ships with templates, schemas and rules from its own framework build. Report the exact release or build revision, selected modules, resource order, environment mode and policy version. Build each branch with its own parser and binding semantics. An explicit target version mismatch is an invocation error. Do not fetch a matching release.

- Require an explicit module list so a client-only deployment never gets server errors. Report support files and out-of-scope files separately. Reject unsupported requested modules.
- Allow repeated `--config-dir` entries in runtime order. Optional ordered `--resources` directories represent application classpath resources ahead of the bundled defaults. Read them as data only. Label use of stock resources when application overrides were not supplied.
- Treat an environment file as an explicit JSON string map. Omission models an empty environment and prints that assumption. Never inherit CI secrets. Allow `--injection-order 0|1|2`, defaulting to 2. For a production gate, supply the deployment inputs or mark unavailable values as unknown in the review request.
- Read an already materialized local Config Server export as local input. When a custom loader or remote source is declared without a snapshot, report incomplete coverage. Do not simulate the remote response or predict cache freshness.

## Processing model

1. **Select files.** Follow [Config.java](https://github.com/networknt/light-4j/blob/6be8ea3e3be94410f568f17ab5492c0352921c76/config/src/main/java/com/networknt/config/Config.java#L623-L669). Try `.yml`, then `.yaml`, then `.json`. For each extension the last matching external directory wins, followed by classpath root and then `config/`. Track the selected file and shadowed external candidates. Do not warn about duplicate bundled defaults. Avoid reporting syntax errors in files the loader skips.
2. **Resolve inputs.** Read `config` and `values` with target parser semantics. Honor exclusions, `convertEnvVars`, `allowDefaultValueEmpty`, explicit nulls, key and value injection, nested collections, defaults, escapes and required placeholders. Use the [injection rules](https://github.com/networknt/light-4j/blob/6be8ea3e3be94410f568f17ab5492c0352921c76/config/src/main/java/com/networknt/config/ConfigInjection.java#L222-L310) for values only, values preferred or environment preferred. Preserve the distinction between absent, null, resolved and unknown. A secret or unavailable input must never fall through to a guessed default.
3. **Track origins.** For each reviewed field retain its module path, template location, external key, winning source and any correction. Build a reverse index of actual placeholder references. Warn about a likely typo only in a known scope with a reliable replacement. Describe unconsumed keys as unused by the selected templates. Application code may consume them independently.
4. **Apply module rules.** Run checks on resolved fields and their effective values. Check unknown fields only in closed sections with a verified key list. Leave dynamic maps, extension keys and arbitrary application files alone. Skip rules with unknown prerequisites and report the reason once. Continue independent checks after an error.
5. **Produce one report.** Render both text and JSON from the same immutable findings, sorted by module, source, location and rule ID. Include a coverage summary independent of severity.

### Reuse without startup

Extract the deterministic parts of file selection, substitution and scalar conversion behind explicit resource and value inputs. Keep existing runtime entry points, defaults, caches and decryption in their current adapters. Use characterization tests before moving shared logic. Keep review policy and reporting out of `config`. For server corrections, share pure decisions from [ServerOption](https://github.com/networknt/light-4j/blob/6be8ea3e3be94410f568f17ab5492c0352921c76/server-config/src/main/java/com/networknt/server/ServerOption.java#L90-L158) or enforce equivalence with fixtures before enabling a rule.

Do not implement this by stopping [Server.init](https://github.com/networknt/light-4j/blob/6be8ea3e3be94410f568f17ab5492c0352921c76/server/src/main/java/com/networknt/server/Server.java#L134-L213) before bind. [DefaultConfigLoader](https://github.com/networknt/light-4j/blob/6be8ea3e3be94410f568f17ab5492c0352921c76/server/src/main/java/com/networknt/server/DefaultConfigLoader.java#L165-L202) can already contact Config Server and write files. [ConfigInjection](https://github.com/networknt/light-4j/blob/6be8ea3e3be94410f568f17ab5492c0352921c76/config/src/main/java/com/networknt/config/ConfigInjection.java#L65-L95) initializes a decryptor and both value maps. Avoid the singleton, including the non-decrypting access path, and avoid loading application classes, service providers, handlers, startup hooks or live clients.

Allow only local files under declared roots and bundled resources. Disable external schema resolution. Bound input size, nesting, alias expansion and substitutions. Treat encrypted values as opaque. Use fixed diagnostic templates and trusted field names. Never emit input values, expanded keys, exception text, YAML excerpts, raw URLs or placeholder error messages. For an unfamiliar key use a location and a safe known-key suggestion. Write only to stdout and stderr.

## Initial rules

| ID | Severity | Trigger and guidance |
|---|---|---|
| CFG001 | Error | Selected input cannot parse or a known field cannot bind under the target runtime. Point to the source location and expected form. |
| CFG002 | Error | A required placeholder fails under the declared inputs. Identify the required source without echoing its contents. |
| CFG101 | Warning | A higher-priority file wins. Show both locations and suggest changing the selected file or its referenced values. |
| CFG102 | Warning | A known section has a likely misspelling or a supplied override misses its intended placeholder. Suggest the verified key. |
| SRV001 | Error | Both listeners are disabled for the standard server, or dynamic binding is enabled and the minimum exceeds the maximum. Explain the failing [startup condition](https://github.com/networknt/light-4j/blob/6be8ea3e3be94410f568f17ab5492c0352921c76/server/src/main/java/com/networknt/server/Server.java#L207-L230). |
| SRV101 | Warning | An explicit nonpositive worker count is corrected to the framework default. Explain how to set a positive count. |
| SRV102 | Warning | HTTP/2 and a positive read timeout are enabled. Explain the [connection-wide timeout](https://github.com/networknt/light-4j/blob/6be8ea3e3be94410f568f17ab5492c0352921c76/server/src/main/java/com/networknt/server/Server.java#L271-L279) and suggest reviewing streaming gaps. |
| CLI101 | Warning | A declared, supported NetworkNT JDK client uses a positive request timeout below a policy threshold and more than one total attempt. Ask whether replay is safe for the operations involved. |
| COV001 | Info | A needed value or source is opaque. List affected checks as skipped and mark coverage partial. |

For CLI101, the [JDK wrapper](https://github.com/networknt/http-client/blob/87f511bfd52e45f62bfa14a75301f066b90f743c/src/main/java/com/networknt/http/client/HttpClientRequest.java#L149-L223) counts the first attempt in `maxRequestRetry`. One means no wrapper retry. The presence of `client.yaml` alone does not establish which client runs, whether the caller changes the timeout, or whether replay is safe. Require a known consumer and explicit policy. An example policy is

```yaml
version: 1
client: networknt-jdk
rules:
  CLI101:
    minRequestTimeoutMs: 500
```

The 500 ms threshold is illustrative. Leave this rule inactive without a threshold. Never turn a heuristic into a runtime error. Support CI failure on warnings separately.

## Report and CI contract

For an external `server.yaml` shadowed by the stock template, a proposed JSON report fragment is

```json
{
  "reportVersion": 1,
  "coverage": "complete",
  "findings": [{
    "id": "CFG101",
    "severity": "warning",
    "module": "server",
    "source": "external[0]/server.yaml",
    "selected": "bundled/config/server.yml",
    "reason": "The loader checks all .yml locations before .yaml locations.",
    "action": "Use server.yml for a full replacement or values.yml for template overrides."
  }]
}
```

Field findings also include canonical path, safe external name and line or column when available. Keep stdout valid JSON even on failure. Return 0 for a completed review with no blocking findings, 1 for configuration errors or an explicit CI policy failure, and 2 for invalid invocation, invalid policy, unsupported target or tool failure. Warnings are advisory by default. Offer `--fail-on warning` and `--require-complete` independently. Complete refers only to requested checks under declared inputs.

## Delivery and acceptance

1. **First PR** — characterize both branches, isolate local resolution, ship the CLI with server rules, text and JSON, shadowing and coverage reporting. Require clean stock defaults and the observed override fixtures. Prove the normal startup path still behaves identically.
2. **Second PR** — add client request mapping, policy and CLI101. Test one versus multiple attempts, equality at the threshold, absent consumer, custom placeholders and encrypted fields.
3. **Later** — add verified module contracts, versioned deprecations and targeted URL, JDBC and regex advisory checks. Require driver or JDK evidence before making version-specific claims. Keep general runtime construction outside this proposal.

For both PRs, compare synthetic resolved fixtures with the real loader in isolated JVMs on each branch. Include multiple directories, mixed extensions, duplicate keys, YAML scalar differences, exclusions, all injection orders, injected keys, missing versus empty values and unsupported loaders. Run the reviewer separately with network access blocked, read-only input, sentinel providers that fail on initialization, and canary secrets in malformed inputs. Assert zero attempted external calls, binds, writes or provider activations, no canary in either stream, deterministic JSON and correct exit codes. The four initial test runs characterized the existing loader. The [reviewer tests](src/test/java/com/networknt/review) cover the implemented checks and compare the results with the runtime loader.
