# Offline configuration review

Run the reviewer against the same local files you intend to deploy. Select `server`, `client.request`, or both. Support files are `config`, `values`, and `startup`. Other modules, application-specific settings, and client TLS and OAuth sections are outside the review.

## Build and run

Use the framework branch and version of the target application. From the repository root on JDK 25, run

```sh
mvn -pl config-review -am clean package
java -jar config-review/target/config-review-*-cli.jar \
  --config-dir ./deployment/config --modules server,client.request
```

Omit `--config-dir` to review stock templates. The regular artifact exposes `ConfigReviewer.review(ReviewRequest)` for build tooling. The attached `cli` artifact contains its own dependencies. No server changes or startup flags are needed.

## Inputs and precedence

- Repeat `--config-dir DIR` in the order used by `light-4j-config-dir`. For the same filename the last matching directory wins. Repeat `--resources DIR` for application classpath roots in classpath order. Use local directories, with application resources unpacked as files.
- For each name, the loader searches all locations for `.yml` before `.yaml`, then `.json`. For each extension, external files take precedence over resource roots, then their `config/` subdirectories, then bundled inputs. For example, bundled `server.yml` wins over external `server.yaml`. The same search order applies to the bundled `startup.yml`. External `server.yml` replaces the entire template. To change one default, use its placeholder in `values.yml`.
- `--env-file FILE` supplies a JSON object of string values, for example `{"SERVER_WORKERTHREADS":"64"}`. The default is an empty environment. The reviewer never imports the process environment as deployment settings. `--injection-order` takes 0 for values only, 1 for values preferred or 2 for environment preferred (default). The selected config controls conversion of environment names, empty defaults and injection exclusions.
- `--target-version VERSION` requires an exact match with the packaged version. Use a reviewer built at the same revision for snapshots. The two release lines use different YAML and Jackson versions.
- For Config Server, supply an already materialized local snapshot. A declared custom loader or Config Server environment setting marks the review partial. It cannot predict the result of a remote load.

## Optional retry policy

The stock `client.yaml` reads `client.timeout` and `client.maxRequestRetry` from `values.yml`. The timeout lands at `client.request.timeout`. Use `--policy FILE` only for the NetworkNT JDK wrapper. The following example uses a local threshold of 500 milliseconds.

```yaml
version: 1
client: networknt-jdk
rules:
  CLI101:
    minRequestTimeoutMs: 500
```

The wrapper counts the first attempt. CLI101 warns when multiple attempts are configured and the request timeout is positive and below the threshold. The reviewer cannot tell whether an operation can safely be replayed, whether a caller replaces the timeout, or how long reading the body takes. No generic timeout threshold is imposed.

## Findings and automation

| ID | Meaning |
| --- | --- |
| CFG001 | A selected document cannot be read, expanded within limits, or bound. Jackson rejects unknown client request fields. |
| CFG002 | A required placeholder cannot be resolved, even in an entry later replaced by an injected key. |
| CFG101 | A local file loses to another file in the search order. |
| CFG102 | A server field is outside the supported schema or a recognized override is unused by the selected sections. Other application code may still use the key. |
| SRV001 | Both listeners are disabled or the dynamic port range is reversed. |
| SRV101 | The server corrects a nonpositive worker count to 200. |
| SRV102 | An HTTP/2 read timeout applies to the whole connection. |
| CLI101 | The optional JDK client retry policy warrants review. |
| COV001 | An opaque input or unsupported source limits the review. |

`--format json` writes a single report to stdout. The default is `--format text`. Both include selected logical sources (zero-based input indices), coverage and explanations. The sources map records field overrides where known. Unfamiliar names, raw values and parser messages are omitted. Keep reports private because configuration structure may still be sensitive.

Exit code 0 means no blocking findings. Code 1 means configuration errors or a failed CI gate. Add `--fail-on warning` to block warnings and `--require-complete` to block partial coverage. Code 2 indicates invalid arguments, unusable review inputs such as the environment file or policy, or a tool failure.

## Boundaries

Only local data is read. The reviewer does not initialize config providers, decrypt secrets, start listeners, contact Config Server, register modules or construct a client. `CRYPT:` scalars are treated conservatively as opaque. Supply trusted local input roots. Symlinked input files are rejected. Each input is limited to 1 MiB. Substitution also limits nesting, total expansion and placeholder-bearing scalar length. Review does not verify file references, credentials, connectivity, live availability, custom code, or all server startup conditions. Complete coverage applies only to the requested static checks under the supplied assumptions.
