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
  - path: /document/v1/private
    match: prefix
  - path: /document/v1/{id}/review
    match: template
    methods: [POST, DELETE]
```

The first matching rule wins. Rules default to exact matching, all HTTP
methods, and a 403 response. An empty method list matches all methods.
Prefix rules match a complete path segment and its descendants. Templates
use Undertow path parameters, including parameters between static segments.

The handler compares paths case-insensitively, percent-decodes the inbound
URI path once as UTF-8, collapses repeated and trailing slashes, and
resolves dot segments for matching. Use decoded paths in rules. Allowed
requests continue through the chain with their original URI. A blocked
request records its method and path at WARN and ends before downstream
handlers run.

The middleware is disabled by default. Changes to rules take effect when
the config cache reloads. If the middleware was disabled when the framework
built the chain, rebuild the chain to enable it.
