package io.camunda.connector.odoo;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.camunda.connector.odoo.dto.OdooAuthentication;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.function.LongConsumer;

/**
 * Production-grade HTTP client for Odoo 19 &amp; 20 External JSON-2 API.
 * 
 * <p>
 * Uses the Odoo /json/2 endpoint format:
 * <ul>
 * <li>URL: POST /json/2/{model}/{method}</li>
 * <li>Auth: Authorization: bearer {api_key}</li>
 * <li>Database: X-Odoo-Database header</li>
 * <li>Body: JSON with ids, context, fields, domain, limit, offset, etc.</li>
 * </ul>
 * 
 * <p>
 * This implementation uses Java's built-in HttpClient (java.net.http) to avoid
 * classloader conflicts with the Camunda 8 Connector Runtime.
 * 
 * @see <a href=
 *      "https://www.odoo.com/documentation/19.0/developer/reference/external_api.html">Odoo
 *      External JSON-2 API</a>
 */
public class OdooApiClient implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(OdooApiClient.class);

    // Configuration
    public static final int DEFAULT_SEARCH_LIMIT = 100;
    private static final int CONNECT_TIMEOUT_SECONDS = 30;
    private static final int REQUEST_TIMEOUT_SECONDS = 60;
    private static final int MAX_RETRIES = 3;
    private static final long BASE_RETRY_DELAY_MS = 1000L;
    private static final long MAX_RETRY_DELAY_MS = 15_000L;
    private static final String DEFAULT_USER_AGENT = "Camunda-Odoo-Connector/1.1";

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final OdooAuthentication auth;
    private final String baseUrl;
    private final String userAgent;
    private final Map<String, Object> defaultContext;
    private final long baseRetryDelayMs;
    private final LongConsumer sleeper;

    /**
     * Create a new client with the given authentication.
     */
    public OdooApiClient(OdooAuthentication auth) {
        this(auth, DEFAULT_USER_AGENT, Map.of("lang", "en_US"));
    }

    /**
     * Create a new client with custom user agent.
     */
    public OdooApiClient(OdooAuthentication auth, String userAgent) {
        this(auth, userAgent, Map.of("lang", "en_US"));
    }

    /**
     * Create a new client with custom user agent and default Odoo context.
     */
    public OdooApiClient(OdooAuthentication auth, String userAgent, Map<String, Object> defaultContext) {
        this(auth, userAgent, defaultContext, buildDefaultHttpClient(), BASE_RETRY_DELAY_MS, OdooApiClient::sleepQuietly);
    }

    /**
     * Create a client with injectable HTTP client and retry timing (primarily for unit testing).
     */
    OdooApiClient(OdooAuthentication auth, String userAgent, Map<String, Object> defaultContext,
            HttpClient httpClient, long baseRetryDelayMs, LongConsumer sleeper) {
        this.auth = auth;
        this.baseUrl = normalizeUrl(auth.url()) + "/json/2";
        this.userAgent = userAgent != null ? userAgent : DEFAULT_USER_AGENT;
        this.defaultContext = defaultContext != null && !defaultContext.isEmpty()
                ? Collections.unmodifiableMap(new LinkedHashMap<>(defaultContext))
                : Map.of("lang", "en_US");
        this.objectMapper = new ObjectMapper();
        this.httpClient = httpClient != null ? httpClient : buildDefaultHttpClient();
        this.baseRetryDelayMs = Math.max(0L, baseRetryDelayMs);
        this.sleeper = sleeper != null ? sleeper : OdooApiClient::sleepQuietly;

        LOG.info("Odoo API client initialized for {}", auth.url());
    }

    private static HttpClient buildDefaultHttpClient() {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS))
                .build();
    }

    private String normalizeUrl(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    // ==================== Core API Methods ====================

    /**
     * Execute a method on an Odoo model using the JSON-2 API.
     * 
     * @param model  The model name (e.g., "res.partner")
     * @param method The method name (e.g., "search", "read", "create")
     * @param body   The request body parameters
     * @return The response from Odoo (type depends on the method)
     * @throws OdooApiException If the request fails
     */
    public Object execute(String model, String method, Map<String, Object> body)
            throws OdooApiException {
        return executeWithRetry(model, method, body, 0);
    }

    @SuppressWarnings("unchecked")
    private Object executeWithRetry(String model, String method, Map<String, Object> body, int attempt)
            throws OdooApiException {
        String url = String.format("%s/%s/%s", baseUrl, model, method);
        int retriesLeft = MAX_RETRIES - attempt;

        try {
            // Merge default context (including multi-company settings) underneath any per-call context
            Map<String, Object> requestBody = new LinkedHashMap<>();
            if (body != null) {
                requestBody.putAll(body);
            }
            Map<String, Object> mergedContext = new LinkedHashMap<>(defaultContext);
            Object existingContext = requestBody.get("context");
            if (existingContext instanceof Map<?, ?> existingMap) {
                mergedContext.putAll((Map<String, Object>) existingMap);
            }
            requestBody.put("context", mergedContext);

            String jsonPayload = objectMapper.writeValueAsString(requestBody);
            LOG.debug("Odoo API request: {} {} - {}", method.toUpperCase(), url, jsonPayload);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(REQUEST_TIMEOUT_SECONDS))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("Authorization", "bearer " + auth.apiKey())
                    .header("X-Odoo-Database", auth.database())
                    .header("User-Agent", userAgent)
                    .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            String responseBody = response.body() != null ? response.body() : "";

            LOG.debug("Odoo API response [{}]: {}", response.statusCode(),
                    responseBody.length() > 500 ? responseBody.substring(0, 500) + "..." : responseBody);

            // Handle HTTP errors
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                OdooError error = parseErrorResponse(responseBody, response.statusCode());

                // Retry on HTTP 429 / transient 5xx with exponential backoff (respecting Retry-After)
                if (isRetryableError(response.statusCode()) && retriesLeft > 0) {
                    long delayMs = computeRetryDelayMs(attempt, response);
                    LOG.warn("Retrying after transient error ({}) in {}ms (attempt {}/{}): {}",
                            response.statusCode(), delayMs, attempt + 1, MAX_RETRIES, error.message());
                    sleeper.accept(delayMs);
                    return executeWithRetry(model, method, body, attempt + 1);
                }

                throw new OdooApiException(error);
            }

            // Parse successful response
            return objectMapper.readValue(responseBody, Object.class);

        } catch (JsonProcessingException e) {
            throw new OdooApiException("Failed to serialize/deserialize JSON: " + e.getMessage(), e);
        } catch (IOException e) {
            // Retry on network errors with exponential backoff
            if (retriesLeft > 0) {
                long delayMs = computeExponentialBackoffMs(attempt);
                LOG.warn("Retrying after network error in {}ms (attempt {}/{}): {}",
                        delayMs, attempt + 1, MAX_RETRIES, e.getMessage());
                sleeper.accept(delayMs);
                return executeWithRetry(model, method, body, attempt + 1);
            }
            throw new OdooApiException("Network error: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new OdooApiException("Request interrupted: " + e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked")
    private OdooError parseErrorResponse(String responseBody, int statusCode) {
        String name = "HTTP Error";
        String message = "HTTP " + statusCode + ": " + responseBody.substring(0, Math.min(200, responseBody.length()));
        List<Object> arguments = List.of();
        String debug = "";

        try {
            Map<String, Object> error = objectMapper.readValue(responseBody, Map.class);
            name = String.valueOf(error.getOrDefault("name", "Unknown"));
            message = String.valueOf(error.getOrDefault("message", "HTTP " + statusCode));
            Object rawArgs = error.get("arguments");
            if (rawArgs instanceof List<?> list) {
                arguments = (List<Object>) list;
            }
            Object rawDebug = error.get("debug");
            debug = rawDebug != null ? String.valueOf(rawDebug) : "";
        } catch (Exception ignored) {
            // Keep raw HTTP fallback details
        }

        if (statusCode == 401) {
            message = formatUnauthorizedMessage(message);
        } else if (statusCode == 403) {
            message = formatForbiddenMessage(message);
        }

        return new OdooError(statusCode, name, message, arguments, debug);
    }

    static String formatUnauthorizedMessage(String originalMessage) {
        return "Authentication failed (HTTP 401): " + originalMessage
                + ". Your Odoo API key may be invalid or expired "
                + "(Odoo 19/20 non-persistent API keys expire after 90 days by default). "
                + "Rotate the key in Odoo (Settings/My Profile -> Account Security -> API Keys) "
                + "and update your Camunda secret.";
    }

    static String formatForbiddenMessage(String originalMessage) {
        return "Access denied (HTTP 403): " + originalMessage
                + ". Check that the API key has the 'rpc' scope, has not expired, "
                + "and that the user has permissions for this model/record. "
                + "In multi-company Odoo instances, pass 'company_id' (sets context.allowed_company_ids) "
                + "to prevent AccessError.";
    }

    private boolean isRetryableError(int statusCode) {
        // HTTP 500 is intentionally excluded to avoid double-executing non-idempotent writes (e.g., create)
        return statusCode == 429 || statusCode == 502 || statusCode == 503 || statusCode == 504;
    }

    private long computeRetryDelayMs(int attempt, HttpResponse<?> response) {
        Optional<String> retryAfter = response.headers().firstValue("Retry-After");
        if (retryAfter.isPresent()) {
            try {
                long seconds = Long.parseLong(retryAfter.get().trim());
                if (seconds >= 0) {
                    return Math.min(MAX_RETRY_DELAY_MS, seconds * 1000L);
                }
            } catch (NumberFormatException ignored) {
                // Fall back to exponential backoff for HTTP-date or invalid values
            }
        }
        return computeExponentialBackoffMs(attempt);
    }

    private long computeExponentialBackoffMs(int attempt) {
        long multiplier = 1L << Math.min(attempt, 10);
        return Math.min(MAX_RETRY_DELAY_MS, baseRetryDelayMs * multiplier);
    }

    private static void sleepQuietly(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ==================== CRUD Operations ====================

    /**
     * Create a new record in Odoo.
     * 
     * @param model  The model name
     * @param values The field values for the new record
     * @return The ID of the created record
     */
    public Integer create(String model, Map<String, Object> values) throws OdooApiException {
        Map<String, Object> body = new LinkedHashMap<>();
        // Odoo 19 JSON-2 API expects vals_list as an array of value objects
        body.put("vals_list", List.of(values));

        Object result = execute(model, "create", body);
        // Odoo returns a list of created IDs when using vals_list
        if (result instanceof List<?> list && !list.isEmpty()) {
            Object first = list.get(0);
            if (first instanceof Number) {
                return ((Number) first).intValue();
            }
        }
        if (result instanceof Number) {
            return ((Number) result).intValue();
        }
        throw new OdooApiException("Unexpected create result type: " + result);
    }

    /**
     * Read records by IDs.
     * 
     * @param model  The model name
     * @param ids    List of record IDs to read
     * @param fields Optional list of fields to read (null = all fields)
     * @return List of record data maps
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> read(String model, List<Integer> ids, List<String> fields)
            throws OdooApiException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ids", ids);
        if (fields != null && !fields.isEmpty()) {
            body.put("fields", fields);
        }

        Object result = execute(model, "read", body);
        if (result instanceof List) {
            return (List<Map<String, Object>>) result;
        }
        throw new OdooApiException("Unexpected read result type: " + result);
    }

    /**
     * Update existing records.
     * 
     * @param model  The model name
     * @param ids    List of record IDs to update
     * @param values The field values to update
     * @return true if successful
     */
    public boolean write(String model, List<Integer> ids, Map<String, Object> values)
            throws OdooApiException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ids", ids);
        body.put("values", values);

        Object result = execute(model, "write", body);
        return Boolean.TRUE.equals(result);
    }

    /**
     * Delete records.
     * 
     * @param model The model name
     * @param ids   List of record IDs to delete
     * @return true if successful
     */
    public boolean unlink(String model, List<Integer> ids) throws OdooApiException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ids", ids);

        Object result = execute(model, "unlink", body);
        return Boolean.TRUE.equals(result);
    }

    /**
     * Search for record IDs matching a domain.
     * 
     * @param model  The model name
     * @param domain The search domain (Odoo domain format)
     * @param limit  Maximum number of records to return (null defaults to {@link #DEFAULT_SEARCH_LIMIT})
     * @param offset Number of records to skip (null = 0)
     * @return List of matching record IDs
     */
    public List<Integer> search(String model, List<Object> domain, Integer limit, Integer offset)
            throws OdooApiException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("domain", domain != null ? domain : List.of());
        body.put("limit", resolveSearchLimit(limit));
        if (offset != null) {
            body.put("offset", resolveSearchOffset(offset));
        }

        Object result = execute(model, "search", body);
        if (result instanceof List) {
            return ((List<?>) result).stream()
                    .map(item -> ((Number) item).intValue())
                    .toList();
        }
        throw new OdooApiException("Unexpected search result type: " + result);
    }

    /**
     * Search and read records in one call.
     * 
     * @param model  The model name
     * @param domain The search domain
     * @param fields Fields to read (null = all fields)
     * @param limit  Maximum records to return (null defaults to {@link #DEFAULT_SEARCH_LIMIT})
     * @param offset Records to skip (null = 0)
     * @return List of matching records with requested fields
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> searchRead(String model, List<Object> domain,
            List<String> fields, Integer limit, Integer offset) throws OdooApiException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("domain", domain != null ? domain : List.of());
        if (fields != null && !fields.isEmpty())
            body.put("fields", fields);
        body.put("limit", resolveSearchLimit(limit));
        if (offset != null) {
            body.put("offset", resolveSearchOffset(offset));
        }

        Object result = execute(model, "search_read", body);
        if (result instanceof List) {
            return (List<Map<String, Object>>) result;
        }
        throw new OdooApiException("Unexpected search_read result type: " + result);
    }

    private int resolveSearchLimit(Integer limit) {
        if (limit == null) {
            return DEFAULT_SEARCH_LIMIT;
        }
        if (limit < 0) {
            throw new IllegalArgumentException("limit must be >= 0");
        }
        return limit;
    }

    private int resolveSearchOffset(Integer offset) {
        if (offset < 0) {
            throw new IllegalArgumentException("offset must be >= 0");
        }
        return offset;
    }

    /**
     * Count records matching a domain.
     * 
     * @param model  The model name
     * @param domain The search domain
     * @return Number of matching records
     */
    public Integer searchCount(String model, List<Object> domain) throws OdooApiException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("domain", domain != null ? domain : List.of());

        Object result = execute(model, "search_count", body);
        if (result instanceof Number) {
            return ((Number) result).intValue();
        }
        throw new OdooApiException("Unexpected search_count result type: " + result);
    }

    /**
     * Get fields definition for a model.
     * 
     * @param model The model name
     * @return Map of field names to field definitions
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> fieldsGet(String model, List<String> fields) throws OdooApiException {
        Map<String, Object> body = new LinkedHashMap<>();
        if (fields != null && !fields.isEmpty()) {
            body.put("allfields", fields);
        }
        body.put("attributes", List.of("string", "type", "required", "readonly", "selection"));

        Object result = execute(model, "fields_get", body);
        if (result instanceof Map) {
            return (Map<String, Object>) result;
        }
        throw new OdooApiException("Unexpected fields_get result type: " + result);
    }

    /**
     * Call a custom method on the model.
     * 
     * @param model  The model name
     * @param method The method name
     * @param ids    Record IDs (for record-level methods)
     * @param args   Additional method arguments
     * @return The method result
     */
    public Object callMethod(String model, String method, List<Integer> ids, Map<String, Object> args)
            throws OdooApiException {
        Map<String, Object> body = new LinkedHashMap<>();
        if (ids != null && !ids.isEmpty()) {
            body.put("ids", ids);
        }
        if (args != null) {
            body.putAll(args);
        }
        return execute(model, method, body);
    }

    /**
     * Check if connection to Odoo is valid.
     */
    public boolean testConnection() {
        try {
            // Try to read res.users fields - should work if authenticated
            fieldsGet("res.users", List.of("name"));
            return true;
        } catch (OdooApiException e) {
            LOG.error("Connection test failed: {}", e.getMessage());
            return false;
        }
    }

    @Override
    public void close() {
        // HttpClient doesn't require explicit cleanup
        LOG.debug("Odoo API client closed");
    }

    // ==================== Error Handling ====================

    /**
     * Structured error from Odoo API.
     */
    public record OdooError(
            int statusCode,
            String name,
            String message,
            List<Object> arguments,
            String debug) {
        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder();
            sb.append("[").append(statusCode).append("] ");
            sb.append(name).append(": ").append(message);
            return sb.toString();
        }
    }

    /**
     * Exception for Odoo API errors.
     */
    public static class OdooApiException extends Exception {
        private final OdooError error;

        public OdooApiException(String message) {
            super(message);
            this.error = null;
        }

        public OdooApiException(String message, Throwable cause) {
            super(message, cause);
            this.error = null;
        }

        public OdooApiException(OdooError error) {
            super(error.toString());
            this.error = error;
        }

        public OdooError getError() {
            return error;
        }

        public int getStatusCode() {
            return error != null ? error.statusCode() : 0;
        }

        public boolean isAuthenticationError() {
            return error != null && error.statusCode() == 401;
        }

        public boolean isPermissionError() {
            return error != null && error.statusCode() == 403;
        }

        public boolean isNotFoundError() {
            return error != null && error.statusCode() == 404;
        }

        public boolean isValidationError() {
            return error != null && (error.statusCode() == 400 || error.statusCode() == 422);
        }
    }
}
