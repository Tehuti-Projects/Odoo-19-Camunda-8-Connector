package io.camunda.connector.odoo;

import io.camunda.connector.api.error.ConnectorException;
import io.camunda.connector.api.outbound.OutboundConnectorContext;
import io.camunda.connector.odoo.OdooApiClient.OdooApiException;
import io.camunda.connector.odoo.OdooApiClient.OdooError;
import io.camunda.connector.odoo.dto.OdooAuthentication;
import io.camunda.connector.odoo.dto.OdooRequest;
import io.camunda.connector.odoo.dto.OdooResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OdooOutboundFunctionTest {

    private OdooRequest baseRequest(String operation) {
        OdooRequest req = new OdooRequest();
        req.setAuthentication(new OdooAuthentication("https://demo.odoo.com", "prod_db", "key"));
        req.setOperation(operation);
        req.setModel("res.partner");
        return req;
    }

    @Test
    void execute_throwsConnectorExceptionOn401() throws Exception {
        OdooApiClient mockClient = mock(OdooApiClient.class);
        String msg = OdooApiClient.formatUnauthorizedMessage("Invalid API key");
        when(mockClient.searchRead("res.partner", null, null, null, null))
                .thenThrow(new OdooApiException(new OdooError(401, "AccessDenied", msg, List.of(), "")));

        OdooOutboundFunction function = new OdooOutboundFunction() {
            @Override
            protected OdooApiClient createClient(OdooAuthentication auth, Map<String, Object> ctx) {
                return mockClient;
            }
        };

        OutboundConnectorContext ctx = mock(OutboundConnectorContext.class);
        when(ctx.bindVariables(OdooRequest.class)).thenReturn(baseRequest("SEARCH_READ"));

        assertThatThrownBy(() -> function.execute(ctx))
                .isInstanceOf(ConnectorException.class)
                .satisfies(ex -> {
                    ConnectorException ce = (ConnectorException) ex;
                    assertThat(ce.getErrorCode()).isEqualTo(OdooOutboundFunction.ERROR_AUTHENTICATION);
                    assertThat(ce.getMessage()).contains("90 days");
                });
    }

    @Test
    void execute_throwsConnectorExceptionOn403() throws Exception {
        OdooApiClient mockClient = mock(OdooApiClient.class);
        String msg = OdooApiClient.formatForbiddenMessage("Company access denied");
        when(mockClient.searchRead("res.partner", null, null, null, null))
                .thenThrow(new OdooApiException(new OdooError(403, "AccessError", msg, List.of(), "")));

        OdooOutboundFunction function = new OdooOutboundFunction() {
            @Override
            protected OdooApiClient createClient(OdooAuthentication auth, Map<String, Object> ctx) {
                return mockClient;
            }
        };

        OutboundConnectorContext ctx = mock(OutboundConnectorContext.class);
        when(ctx.bindVariables(OdooRequest.class)).thenReturn(baseRequest("SEARCH_READ"));

        assertThatThrownBy(() -> function.execute(ctx))
                .isInstanceOf(ConnectorException.class)
                .satisfies(ex -> {
                    ConnectorException ce = (ConnectorException) ex;
                    assertThat(ce.getErrorCode()).isEqualTo(OdooOutboundFunction.ERROR_PERMISSION);
                    assertThat(ce.getMessage()).contains("company_id");
                });
    }

    @Test
    void execute_passesCompanyIdContextAndPaginationToClient() throws Exception {
        OdooApiClient mockClient = mock(OdooApiClient.class);
        when(mockClient.searchRead("res.partner", List.of(), List.of("name"), 20, 40))
                .thenReturn(List.of(Map.of("id", 1, "name", "Acme")));

        AtomicReference<Map<String, Object>> capturedContext = new AtomicReference<>();
        OdooOutboundFunction function = new OdooOutboundFunction() {
            @Override
            protected OdooApiClient createClient(OdooAuthentication auth, Map<String, Object> ctx) {
                capturedContext.set(ctx);
                return mockClient;
            }
        };

        OdooRequest req = baseRequest("SEARCH_READ");
        req.setDomain(List.of());
        req.setFields(List.of("name"));
        req.setLimit(20);
        req.setOffset(40);
        req.setCompanyId(7);

        OutboundConnectorContext ctx = mock(OutboundConnectorContext.class);
        when(ctx.bindVariables(OdooRequest.class)).thenReturn(req);

        Object resultObj = function.execute(ctx);
        assertThat(resultObj).isInstanceOf(OdooResult.class);
        OdooResult result = (OdooResult) resultObj;
        assertThat(result.success()).isTrue();
        assertThat(result.records()).hasSize(1);

        assertThat(capturedContext.get()).containsEntry("company_id", 7);
        assertThat(capturedContext.get()).containsEntry("allowed_company_ids", List.of(7));
        verify(mockClient).searchRead("res.partner", List.of(), List.of("name"), 20, 40);
    }

    @Test
    void execute_returnsStructuredErrorFor404ForBackwardCompatibility() throws Exception {
        OdooApiClient mockClient = mock(OdooApiClient.class);
        when(mockClient.read("res.partner", List.of(999), null))
                .thenThrow(new OdooApiException(new OdooError(404, "NotFound", "Record missing", List.of(), "")));

        OdooOutboundFunction function = new OdooOutboundFunction() {
            @Override
            protected OdooApiClient createClient(OdooAuthentication auth, Map<String, Object> ctx) {
                return mockClient;
            }
        };

        OdooRequest req = baseRequest("READ");
        req.setRecordId(999);

        OutboundConnectorContext ctx = mock(OutboundConnectorContext.class);
        when(ctx.bindVariables(OdooRequest.class)).thenReturn(req);

        OdooResult result = (OdooResult) function.execute(ctx);
        assertThat(result.success()).isFalse();
        assertThat(result.statusCode()).isEqualTo(404);
        assertThat(result.errorName()).isEqualTo("NotFound");
    }
}
