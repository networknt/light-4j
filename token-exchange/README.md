# Token exchange

## Token caching

If any provider request header or body value uses a `!ref(request.*)` reference, each exchange starts with a copy of the configured variables and calls the provider. This includes bearer tokens, headers, query parameters and paths, even inside a larger template. The token, expiration and other provider results stay local to that request. Plan for one provider call per exchange, regardless of the configured token TTL.

For example, a body containing `subject_token: "!ref(request.bearerToken)"` always triggers a fresh exchange. A request built from shared client credentials alone can reuse a valid token across callers of the same schema. References used only in downstream `update` headers resolve for each caller and do not disable token reuse. HTTP client caching is independent of token caching.
