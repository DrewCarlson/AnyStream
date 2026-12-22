# API Reference

These are the requests that the server answers. Its own apps use the same ones.

- Programs sign in with an [API key](8-api-and-webhooks.md#api-keys).
- Requests and answers are JSON, unless the tables name another type.
- Your server describes its own version of the API at `/api/openapi.json`, in the OpenAPI 3.1 format. It has the fields of
  all models, the permissions that are needed and whether API keys can be used. Most tools for APIs can open it.

!!! note

    The API can change with a new version of the server.

<!-- operations -->
