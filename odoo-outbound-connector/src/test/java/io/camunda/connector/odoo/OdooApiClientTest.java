package io.camunda.connector.odoo;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.camunda.connector.odoo.OdooApiClient.OdooApiException;
import io.camunda.connector.odoo.dto.OdooAuthentication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OdooApiClientTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final OdooAuthentication AUTH =
            new OdooAuthentication("https://demo.odoo.com/", "prod_db", "test-api-key-123");

    @Mock
    private HttpClient httpClient;

    @SuppressWarnings("unchecked")
    private HttpResponse<String> mockResponse(int statusCode, String body, Map<String, List<String>> headers) {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(statusCode);
        when(response.body()).thenReturn(body);
        if (!headers.isEmpty() || statusCode == 429 || statusCode == 502 || statusCode == 503 || statusCode == 504) {
            when(response.headers()).thenReturn(HttpHeaders.of(headers, (k, v) -> true));
        }
        return response;
    }

    private HttpResponse<String> mockResponse(int statusCode, String body) {
        return mockResponse(statusCode, body, Map.of());
    }

    private String readRequestBody(HttpRequest request) {
        StringBuilder sb = new StringBuilder();
        request.bodyPublisher().ifPresent(publisher -> publisher.subscribe(new Flow.Subscriber<>() {
            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(ByteBuffer item) {
                sb.append(StandardCharsets.UTF_8.decode(item));
            }

            @Override
            public void onError(Throwable throwable) {
                throw new RuntimeException(throwable);
            }

            @Override
            public void onComplete() {
            }
        }));
        return sb.toString();
    }

    @Test
    @SuppressWarnings("unchecked")
    void searchRead_sendsJson2HeadersContextAndDefaultLimit() throws Exception {
        HttpResponse<String> response = mockResponse(200, "[{\"id\":1,\"name\":\"Acme\"}]");
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);

        Map<String, Object> defaultContext = Map.of(
                "lang", "en_US",
                "allowed_company_ids", List.of(2),
                "company_id", 2);

        try (OdooApiClient client = new OdooApiClient(AUTH, "Camunda-Odoo-Connector/1.1", defaultContext,
                httpClient, 10L, d -> { })) {
            List<Map<String, Object>> records = client.searchRead(
                    "res.partner",
                    List.of(List.of("is_company", "=", true)),
                    List.of("name", "email"),
                    null,
                    null);

            assertThat(records).hasSize(1);
            assertThat(records.get(0)).containsEntry("name", "Acme");
        }

        ArgumentCaptor<HttpRequest> requestCaptor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(requestCaptor.capture(), any(HttpResponse.BodyHandler.class));
        HttpRequest sent = requestCaptor.getValue();

        assertThat(sent.uri().toString()).isEqualTo("https://demo.odoo.com/json/2/res.partner/search_read");
        assertThat(sent.method()).isEqualTo("POST");
        assertThat(sent.headers().firstValue("Authorization")).contains("bearer test-api-key-123");
        assertThat(sent.headers().firstValue("X-Odoo-Database")).contains("prod_db");
        assertThat(sent.headers().firstValue("Content-Type")).contains("application/json; charset=utf-8");
        assertThat(sent.headers().firstValue("User-Agent")).contains("Camunda-Odoo-Connector/1.1");

        Map<String, Object> payload = MAPPER.readValue(readRequestBody(sent), new TypeReference<>() { });
        assertThat(payload).containsEntry("limit", OdooApiClient.DEFAULT_SEARCH_LIMIT);
        assertThat(payload).doesNotContainKey("offset");
        assertThat(payload).containsEntry("fields", List.of("name", "email"));
        assertThat(payload).containsEntry("domain", List.of(List.of("is_company", "=", true)));

        Map<String, Object> ctx = (Map<String, Object>) payload.get("context");
        assertThat(ctx).containsEntry("lang", "en_US");
        assertThat(ctx).containsEntry("company_id", 2);
        assertThat(ctx).containsEntry("allowed_company_ids", List.of(2));
    }

    @Test
    @SuppressWarnings("unchecked")
    void searchRead_serializesExplicitLimitAndOffset() throws Exception {
        HttpResponse<String> response = mockResponse(200, "[]");
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);

        try (OdooApiClient client = new OdooApiClient(AUTH, "Camunda-Odoo-Connector/1.1", Map.of("lang", "en_US"),
                httpClient, 10L, d -> { })) {
            client.searchRead("sale.order", List.of(), List.of("name"), 25, 50);
        }

        ArgumentCaptor<HttpRequest> requestCaptor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(requestCaptor.capture(), any(HttpResponse.BodyHandler.class));
        Map<String, Object> payload = MAPPER.readValue(readRequestBody(requestCaptor.getValue()),
                new TypeReference<>() { });
        assertThat(payload).containsEntry("limit", 25);
        assertThat(payload).containsEntry("offset", 50);
    }

    @Test
    @SuppressWarnings("unchecked")
    void search_appliesDefaultLimitWhenNull() throws Exception {
        HttpResponse<String> response = mockResponse(200, "[1, 2, 3]");
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);

        try (OdooApiClient client = new OdooApiClient(AUTH, "Camunda-Odoo-Connector/1.1", Map.of("lang", "en_US"),
                httpClient, 10L, d -> { })) {
            List<Integer> ids = client.search("res.partner", List.of(), null, 10);
            assertThat(ids).containsExactly(1, 2, 3);
        }

        ArgumentCaptor<HttpRequest> requestCaptor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(requestCaptor.capture(), any(HttpResponse.BodyHandler.class));
        Map<String, Object> payload = MAPPER.readValue(readRequestBody(requestCaptor.getValue()),
                new TypeReference<>() { });
        assertThat(payload).containsEntry("limit", OdooApiClient.DEFAULT_SEARCH_LIMIT);
        assertThat(payload).containsEntry("offset", 10);
    }

    @Test
    @SuppressWarnings("unchecked")
    void create_serializesValsListAndReturnsId() throws Exception {
        HttpResponse<String> response = mockResponse(200, "[42]");
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);

        try (OdooApiClient client = new OdooApiClient(AUTH, "Camunda-Odoo-Connector/1.1", Map.of("lang", "en_US"),
                httpClient, 10L, d -> { })) {
            Integer createdId = client.create("res.partner", Map.of("name", "Tehuti"));
            assertThat(createdId).isEqualTo(42);
        }

        ArgumentCaptor<HttpRequest> requestCaptor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(requestCaptor.capture(), any(HttpResponse.BodyHandler.class));
        assertThat(requestCaptor.getValue().uri().toString())
                .isEqualTo("https://demo.odoo.com/json/2/res.partner/create");
        Map<String, Object> payload = MAPPER.readValue(readRequestBody(requestCaptor.getValue()),
                new TypeReference<>() { });
        assertThat(payload).containsEntry("vals_list", List.of(Map.of("name", "Tehuti")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void execute_maps401ToActionableExpiredKeyMessageWithoutRetry() throws Exception {
        String errorJson = "{\"name\":\"odoo.exceptions.AccessDenied\",\"message\":\"Invalid API key\"}";
        HttpResponse<String> response = mockResponse(401, errorJson);
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);

        List<Long> delays = new ArrayList<>();
        try (OdooApiClient client = new OdooApiClient(AUTH, "Camunda-Odoo-Connector/1.1", Map.of("lang", "en_US"),
                httpClient, 100L, delays::add)) {
            assertThatThrownBy(() -> client.execute("res.partner", "search_read", Map.of()))
                    .isInstanceOf(OdooApiException.class)
                    .satisfies(ex -> {
                        OdooApiException apiEx = (OdooApiException) ex;
                        assertThat(apiEx.isAuthenticationError()).isTrue();
                        assertThat(apiEx.getStatusCode()).isEqualTo(401);
                        assertThat(apiEx.getMessage())
                                .contains("90 days")
                                .contains("Invalid API key")
                                .contains("Rotate the key");
                    });
        }

        assertThat(delays).isEmpty();
        verify(httpClient, times(1)).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void execute_maps403ToActionablePermissionAndCompanyHint() throws Exception {
        String errorJson = "{\"name\":\"odoo.exceptions.AccessError\",\"message\":\"Company access denied\"}";
        HttpResponse<String> response = mockResponse(403, errorJson);
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);

        try (OdooApiClient client = new OdooApiClient(AUTH, "Camunda-Odoo-Connector/1.1", Map.of("lang", "en_US"),
                httpClient, 100L, d -> { })) {
            assertThatThrownBy(() -> client.execute("account.move", "search_read", Map.of()))
                    .isInstanceOf(OdooApiException.class)
                    .satisfies(ex -> {
                        OdooApiException apiEx = (OdooApiException) ex;
                        assertThat(apiEx.isPermissionError()).isTrue();
                        assertThat(apiEx.getStatusCode()).isEqualTo(403);
                        assertThat(apiEx.getMessage())
                                .contains("rpc")
                                .contains("company_id")
                                .contains("allowed_company_ids")
                                .contains("Company access denied");
                    });
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void execute_retries429AndTransient5xxWithExponentialBackoff() throws Exception {
        HttpResponse<String> r429 = mockResponse(429, "{\"message\":\"Too many requests\"}");
        HttpResponse<String> r503 = mockResponse(503, "{\"message\":\"Service unavailable\"}");
        HttpResponse<String> r200 = mockResponse(200, "5");
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(r429, r503, r200);

        List<Long> delays = new ArrayList<>();
        try (OdooApiClient client = new OdooApiClient(AUTH, "Camunda-Odoo-Connector/1.1", Map.of("lang", "en_US"),
                httpClient, 100L, delays::add)) {
            Integer count = client.searchCount("res.partner", List.of());
            assertThat(count).isEqualTo(5);
        }

        assertThat(delays).containsExactly(100L, 200L);
        verify(httpClient, times(3)).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void execute_respectsRetryAfterHeaderOn429() throws Exception {
        HttpResponse<String> r429 = mockResponse(429, "{\"message\":\"Rate limited\"}",
                Map.of("Retry-After", List.of("2")));
        HttpResponse<String> r200 = mockResponse(200, "1");
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(r429, r200);

        List<Long> delays = new ArrayList<>();
        try (OdooApiClient client = new OdooApiClient(AUTH, "Camunda-Odoo-Connector/1.1", Map.of("lang", "en_US"),
                httpClient, 100L, delays::add)) {
            assertThat(client.searchCount("res.partner", List.of())).isEqualTo(1);
        }

        assertThat(delays).containsExactly(2000L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void execute_doesNotRetryHttp500() throws Exception {
        HttpResponse<String> r500 = mockResponse(500, "{\"name\":\"RuntimeError\",\"message\":\"Internal error\"}");
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(r500);

        List<Long> delays = new ArrayList<>();
        try (OdooApiClient client = new OdooApiClient(AUTH, "Camunda-Odoo-Connector/1.1", Map.of("lang", "en_US"),
                httpClient, 100L, delays::add)) {
            assertThatThrownBy(() -> client.create("res.partner", Map.of("name", "Acme")))
                    .isInstanceOf(OdooApiException.class)
                    .satisfies(ex -> assertThat(((OdooApiException) ex).getStatusCode()).isEqualTo(500));
        }

        assertThat(delays).isEmpty();
        verify(httpClient, times(1)).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }
}
