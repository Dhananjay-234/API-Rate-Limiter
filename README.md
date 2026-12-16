# APIRateLimiter — Token Bucket Rate Limiting Proxy

**APIRateLimiter** is a Spring Boot reverse-proxy service that wraps any HTTP API endpoint in a configurable rate limit using the **Token Bucket algorithm**. It provides both a REST API for registering and forwarding requests and a live web dashboard for observing token consumption and refill behavior in real time.

---

## Project Overview

Many APIs need protection against traffic spikes, accidental client loops, or excessive polling. Instead of modifying an upstream service directly, **APIRateLimiter** acts as an intermediary proxy layer:

1. **Endpoint Registration:** You supply a target upstream URL along with a **bucket capacity** (burst limit) and a **refill rate** (tokens per second).
2. **Proxy Generation:** The service generates a unique proxy URL (`/proxy/{proxyId}`) mapped to its own dedicated `TokenBucketLogic` instance.
3. **Request Interception:** Incoming `GET`, `POST`, `PUT`, and `DELETE` requests to `/proxy/{proxyId}` pass through the token bucket check before being forwarded to the original API.
4. **Rate Enforcement:** Allowed requests consume `1` token and receive standard `X-RateLimit-Limit` and `X-RateLimit-Remaining` headers. When the bucket has fewer than `1` token, requests are rejected immediately with `429 Too Many Requests`.

---

## How the Token Bucket Algorithm Works

Each protected endpoint maintains a synchronized bucket (`TokenBucketLogic`) with three state fields:

- **`capacity`**: Maximum number of tokens the bucket can hold (also the initial token count when created).
- **`refillRate`**: Number of tokens added per second.
- **`tokens` & `lastRefillTime`**: Current available tokens and the timestamp of the last refill calculation.

On every incoming request (`allowRequest()`) or status check (`getRemainingTokens()`), the bucket calculates elapsed time since `lastRefillTime` and refills lazily:

```text
elapsedSeconds = (currentTimeMillis - lastRefillTime) / 1000.0
tokens = min(capacity, tokens + elapsedSeconds * refillRate)
```

- If `tokens >= 1`, one token is deducted and the request is proxied to the upstream URL.
- If `tokens < 1`, no request is sent upstream and the client receives `HTTP 429` (`Rate limit exceeded`).

---

## Architecture & Key Components

| Component | Role |
| :--- | :--- |
| `LimiterApplication` | Spring Boot application entry point. |
| `Controller` | Exposes `POST /api/protect` to validate input (`url`, `capacity > 0`, `refillRate >= 0`) and return the generated `/proxy/{proxyId}` URL. |
| `Model` | Request DTO holding `url`, `capacity`, and `refillRate`. |
| `ProxyUrl` | Service managing in-memory `ConcurrentHashMap` registries mapping each `proxyId` (UUID) to its original URL and `TokenBucketLogic` bucket. |
| `TokenBucketLogic` | Thread-safe (`synchronized`) token bucket implementation handling lazy time-based refills and token consumption. |
| `ProxyController` | Intercepts `/proxy/{proxyId}`, enforces rate limits, forwards allowed requests via `RestTemplate` with safe header filtering, and exposes `GET /proxy/{proxyId}/status`. |
| `static/` (`index.html`, `style.css`, `dashboard.js`) | Interactive frontend dashboard for generating protected URLs, sending test requests, and polling bucket status every second. |

---

## API Endpoints

### `POST /api/protect`
Registers an upstream URL and creates its token bucket.

- **Request Body:**
  ```json
  {
    "url": "https://httpbin.org/get",
    "capacity": 10,
    "refillRate": 2
  }
  ```
- **Response (`200 OK`):**
  ```json
  {
    "protectedUrl": "http://localhost:8080/proxy/<proxyId>",
    "capacity": 10,
    "refillRate": 2.0
  }
  ```

### `GET | POST | PUT | DELETE /proxy/{proxyId}`
Forwards the request to the registered upstream URL if a token is available.

- **Response Headers:**
  - `X-RateLimit-Limit` — Configured bucket capacity
  - `X-RateLimit-Remaining` — Remaining whole tokens after the request (`0` when throttled)
- **Possible Status Codes:**
  - Upstream HTTP status (e.g., `200 OK`) when allowed
  - `429 Too Many Requests` when the bucket is empty
  - `404 Not Found` if `proxyId` does not exist
  - `502 Bad Gateway` if the upstream endpoint is unreachable or returns an error

### `GET /proxy/{proxyId}/status`
Returns the live state of the bucket without consuming a token:

```json
{
  "tokens": 8.4,
  "capacity": 10,
  "refillRate": 2.0
}
```

---

## Design Characteristics

- **Lazy Time-Based Refill:** Tokens are computed on demand from timestamps rather than using background timer threads per bucket.
- **Thread-Safe Concurrency:** `ProxyUrl` uses `ConcurrentHashMap` for safe concurrent proxy registration/lookup, and `TokenBucketLogic` synchronizes token checks and updates.
- **In-Memory State:** All proxy mappings and buckets live in memory, making the design lightweight and self-contained (mappings reset when the application restarts).
