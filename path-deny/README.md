# Path deny middleware

Add `com.networknt:path-deny` to the gateway and register
`com.networknt.pathdeny.PathDenyHandler@path-deny` in the `handlers` list in
`handler.yml`. Add `path-deny` to the gateway's `defaultHandlers` after
exception and correlation handling and before security, rate limiting, and
routing. If traffic uses explicit `paths` entries, include the middleware
in the corresponding execution chains as well.

Configure the rules in `path-deny.yml` or supply `path-deny.enabled` and
`path-deny.rules` through `values.yml`.

```yaml
enabled: true
rules:
  - path: /document/v1/abc/def
    match: exact
    status: 404
    notFoundBasePath: /document/v1
  - path: /document/v1/private
    match: prefix
  - path: /document/v1/{id}/review
    match: template
    methods: [POST, DELETE]
```

The first matching rule wins. Rules default to exact matching, all HTTP
methods, and a 403 response. An empty method list matches all methods.
Method names are case-insensitive. A GET rule also blocks HEAD. A 404
rule uses the standard gateway path-not-found status, `ERR10007`.
If a matching OpenAPI spec handles ordinary misses, set the rule's
`notFoundBasePath` to that spec's literal base path (use `/` for a
root-mounted spec). This formats the description with the raw,
spec-relative URI. Omit the setting for configurations whose ordinary
gateway miss uses the full parsed request path.
Prefix rules match a complete path segment and its descendants. Templates
use Undertow path parameters, including parameters between static segments.

The handler compares paths case-insensitively, percent-decodes the inbound
URI path once as UTF-8, collapses repeated and trailing slashes, and
resolves dot segments for matching. Use decoded paths in rules. The
backend must decode the forwarded URI path at most once and treat
backslashes literally. Allowed requests keep their original URI.
Blocked requests end before downstream handlers run. Each handler
instance logs at most one WARN per minute with the blocked method and
path and the count of additional denials since its previous warning.

The middleware is disabled by default. Changes to rules take effect when
the config cache reloads. Invalid rules prevent startup. If an otherwise
readable configuration contains invalid rules during reload, the handler
keeps its last valid rules and logs the rejected config revision once.
If the middleware was disabled when the framework built the chain, rebuild
the chain to enable it.
