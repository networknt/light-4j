# Token exchange

## Token caching

If any provider request header or body value uses a `!ref(request.*)` reference, each exchange starts with a copy of the configured variables and calls the provider. This includes bearer tokens, headers, query parameters and paths, even inside a larger template. The token, expiration and other provider results stay local to that request. Plan for one provider call per exchange, regardless of the configured token TTL.

For example, a body containing `subject_token: "!ref(request.bearerToken)"` always triggers a fresh exchange. A request built from shared client credentials alone can reuse a valid token across callers of the same schema. References used only in downstream `update` headers resolve for each caller and do not disable token reuse. For repeated query parameters, the handler uses the first value.

An enabled configuration logs a warning for each caller-dependent schema when it loads. A schema that reads a variable in its provider request and writes it from `source.headers` or `source.body` needs state between exchanges. Caller-dependent schemas cannot retain this state. Config loading rejects such combinations, including rotating refresh tokens. Use a caller-independent schema for shared client credentials, or supply the current caller’s input on each request.

## Provider calls

Set `request.cacheHttpClient: true` to reuse an HTTP client per schema. The default is `false`, which closes each client after its provider call. This setting does not change token reuse. The client request timeout in `client.yml` (milliseconds) covers the entire provider call, including reading the response body. A timeout cancels the pending request.

Response header names match case-insensitively. Mappings in `source.headers` and `source.body` are required by default. Set `optional: true` when the provider may omit a field. An absent optional field leaves the destination unchanged. An explicit null or blank value still fails the exchange. If the provider times out or a required value is missing, the handler returns HTTP 401 and stops the chain.

For a caller-independent provider that returns a refresh token only when it rotates, keep the access token required and mark the refresh token optional.

```yaml
source:
  body:
    - source: access_token
      destination: "!ref(accessToken)"
    - source: refresh_token
      destination: "!ref(refreshToken)"
      optional: true
```

Seed `refreshToken` in `sharedVariables` if the first exchange needs it. An optional mapping does not enable cross-request state for caller-dependent exchanges.

## Native primitive configuration binding

This companion to the client-config workaround uses private primitive setters for six boolean properties in TokenExchangeConfig, RequestSchema and UpdateSchema. Jackson 3.2.3 field-backed MethodProperty binding fails in GraalVM CE 25.0.2 with a Boolean value reaching a field accessor as Integer. Primitive method-backed binding succeeds. RequestSchema and UpdateSchema reproduce the field-only failure; primitive integer binding succeeds, so both proxyPort fields remain unchanged.

The primitive parameters preserve mapper coercion and strict-null policy. UpdateSchema retains its explicit-null skip behavior: null leaves updateExpirationFromTtl enabled under either mapper policy; an empty string becomes false under the default policy and is rejected under strict-null policy. Public getters and property names are unchanged, and no public mutator is added.

The token-exchange JAR owns reflection metadata for these three configuration classes and their private binding methods. After source-installing prerequisites and building the module, run the standalone JVM/native check from the repository root:

```bash
JACKSON3_MAVEN_REPO=/absolute/isolated/m2 JACKSON3_NATIVE_MAVEN_PROFILE=native-config-binding JACKSON3_NATIVE_ALL_CHARSETS=1 bash scripts/verify-native-config-binding.sh token-exchange NativeTokenExchangeBindingTest
```

The offline script uses the pinned cached GraalVM image, with all charsets available for SnakeYAML. The test uses a temporary synthetic config with no encryption and an empty token-exchange cache entry. It exercises real constructors and module-owned metadata, six properties across 156 coercion/serialization cases, 12 omitted defaults and both proxyPort integer fields. This does not qualify encrypted config, TLS, token providers or a deployed native gateway. An independent native PR workflow runs this regression and the client-config check after one explicit pinned-image preparation step. The JVM reactor alone gates reusable full-core evidence.

The native-config-binding profile pins WildFly Common 2.0.1 only for this fixture, matching the gateway's native toolchain. The normal token-exchange dependency graph is unchanged. Without the profile, the older transitive WildFly Common substitution prevents native-image analysis before this regression can run. This is a configuration-binding qualification under that profile, not qualification of the ordinary unmodified native dependency graph. Serialization assertions use a test-only writer with FAIL_ON_EMPTY_BEANS disabled because RequestSchema exposes an unrelated empty lock object; production mapper policy is unchanged.

Both JVM and native tests use the jackson-defaults test-jar corpus and report computed case totals. The structural JVM guard rejects new annotated booleans without a private primitive setter or its native registration. The [client-config removal gate](../client-config/README.md#removal-gate-and-tracking) applies to these three classes as well; no upstream fixed version is presumed. The test-only WildFly profile remains an accepted qualification limit, not a fix to consumer dependency resolution.
