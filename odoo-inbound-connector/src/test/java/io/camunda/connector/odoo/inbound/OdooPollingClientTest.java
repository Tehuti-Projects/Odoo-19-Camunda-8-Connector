package io.camunda.connector.odoo.inbound;

import io.camunda.connector.odoo.inbound.OdooPollingClient.OdooPollingException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OdooPollingClientTest {

    @Mock
    private HttpClient httpClient;

    @SuppressWarnings("unchecked")
    private HttpResponse<String> mockResponse(int statusCode, String body) {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(statusCode);
        when(response.body()).thenReturn(body);
        return response;
    }

    @Test
    @SuppressWarnings("unchecked")
    void searchRead_sendsJson2AuthHeadersAndReturnsRecords() throws Exception {
        HttpResponse<String> response = mockResponse(200, "[{\"id\":10,\"name\":\"SO010\"}]");
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(response);

        try (OdooPollingClient client = new OdooPollingClient("https://demo.odoo.com/", "prod_db", "key123",
                httpClient)) {
            List<Map<String, Object>> records = client.searchRead("sale.order", List.of(), List.of("name"), 25);
            assertThat(records).hasSize(1);
            assertThat(records.get(0)).containsEntry("name", "SO010");
        }

        ArgumentCaptor<HttpRequest> captor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(captor.capture(), any(HttpResponse.BodyHandler.class));
        HttpRequest req = captor.getValue();
        assertThat(req.uri().toString()).isEqualTo("https://demo.odoo.com/json/2/sale.order/search_read");
        assertThat(req.headers().firstValue("Authorization")).contains("bearer key123");
        assertThat(req.headers().firstValue("X-Odoo-Database")).contains("prod_db");
    }

    @Test
    @SuppressWarnings("unchecked")
    void searchRead_maps401ToExpiredKeyMessage() throws Exception {
        HttpResponse<String> response = mockResponse(401, "Invalid API key");
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(response);

        try (OdooPollingClient client = new OdooPollingClient("https://demo.odoo.com", "prod_db", "expired",
                httpClient)) {
            assertThatThrownBy(() -> client.searchRead("res.partner", List.of(), List.of("name"), 10))
                    .isInstanceOf(OdooPollingException.class)
                    .hasMessageContaining("90 days")
                    .hasMessageContaining("HTTP 401");
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void searchRead_maps403ToPermissionMessage() throws Exception {
        HttpResponse<String> response = mockResponse(403, "Access denied");
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(response);

        try (OdooPollingClient client = new OdooPollingClient("https://demo.odoo.com", "prod_db", "key",
                httpClient)) {
            assertThatThrownBy(() -> client.searchRead("account.move", List.of(), List.of("name"), 10))
                    .isInstanceOf(OdooPollingException.class)
                    .hasMessageContaining("rpc")
                    .hasMessageContaining("HTTP 403");
        }
    }
}
