package TokenBucket.Limiter;

import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;

import java.util.Map;
import java.util.Set;

@RestController
@CrossOrigin("*")
public class ProxyController {

    private static final Set<String> HOP_BY_HOP_REQUEST_HEADERS = Set.of(
            "host",
            "content-length",
            "transfer-encoding",
            "connection",
            "keep-alive",
            "accept-encoding"
    );

    private static final Set<String> HOP_BY_HOP_RESPONSE_HEADERS = Set.of(
            "content-length",
            "transfer-encoding",
            "connection",
            "keep-alive"
    );

    private final ProxyUrl proxyUrl;

    private final RestTemplate restTemplate =
            new RestTemplate();

    public ProxyController(ProxyUrl proxyUrl) {
        this.proxyUrl = proxyUrl;
    }

    @RequestMapping(
            value = "/proxy/{proxyId}",
            method = {
                    RequestMethod.GET,
                    RequestMethod.POST,
                    RequestMethod.PUT,
                    RequestMethod.DELETE
            }
    )
    public ResponseEntity<?> proxyRequest(
            @PathVariable String proxyId,
            @RequestBody(required = false) byte[] body,
            @RequestHeader Map<String, String> headers,
            HttpMethod method) {

        TokenBucketLogic bucket =
                proxyUrl.getBucket(proxyId);

        if (bucket == null) {

            return ResponseEntity
                    .status(HttpStatus.NOT_FOUND)
                    .body("Protected URL not found");
        }

        // Check token bucket
        if (!bucket.allowRequest()) {

            return ResponseEntity
                    .status(HttpStatus.TOO_MANY_REQUESTS)
                    .header(
                            "X-RateLimit-Limit",
                            String.valueOf(
                                    bucket.getCapacity()
                            )
                    )
                    .header(
                            "X-RateLimit-Remaining",
                            "0"
                    )
                    .body("Rate limit exceeded");
        }

        double remainingTokens =
                bucket.getRemainingTokens();

        String originalUrl =
                proxyUrl.getOriginalUrl(proxyId);

        try {

            HttpHeaders requestHeaders =
                    new HttpHeaders();

            headers.forEach((key, value) -> {
                if (!HOP_BY_HOP_REQUEST_HEADERS.contains(key.toLowerCase())) {
                    requestHeaders.add(key, value);
                }
            });
            // Request uncompressed payload so RestTemplate and browsers stay in sync.
            requestHeaders.set(HttpHeaders.ACCEPT_ENCODING, "identity");

            HttpEntity<byte[]> request =
                    new HttpEntity<>(
                            body,
                            requestHeaders
                    );

            ResponseEntity<byte[]> response =
                    restTemplate.exchange(
                            originalUrl,
                            method,
                            request,
                            byte[].class
                    );

            HttpHeaders responseHeaders =
                    new HttpHeaders();

            response.getHeaders().forEach((key, values) -> {
                if (!HOP_BY_HOP_RESPONSE_HEADERS.contains(key.toLowerCase())) {
                    responseHeaders.addAll(key, values);
                }
            });
            responseHeaders.set(
                    "X-RateLimit-Limit",
                    String.valueOf(bucket.getCapacity())
            );
            responseHeaders.set(
                    "X-RateLimit-Remaining",
                    String.valueOf((int) remainingTokens)
            );

            return ResponseEntity
                    .status(response.getStatusCode())
                    .headers(responseHeaders)
                    .body(response.getBody());

        } catch (Exception e) {

            return ResponseEntity
                    .status(HttpStatus.BAD_GATEWAY)
                    .body(
                            "Unable to reach original API"
                    );
        }
    }

    @GetMapping("/proxy/{proxyId}/status")
    public ResponseEntity<?> getStatus(
            @PathVariable String proxyId) {

        TokenBucketLogic bucket =
                proxyUrl.getBucket(proxyId);

        if (bucket == null) {

            return ResponseEntity
                    .status(HttpStatus.NOT_FOUND)
                    .body("Protected URL not found");
        }

        return ResponseEntity.ok(
                Map.of(
                        "tokens",
                        bucket.getRemainingTokens(),

                        "capacity",
                        bucket.getCapacity(),

                        "refillRate",
                        bucket.getRefillRate()
                )
        );
    }
}