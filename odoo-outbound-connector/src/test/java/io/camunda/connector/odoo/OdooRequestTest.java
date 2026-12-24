package io.camunda.connector.odoo;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.camunda.connector.odoo.dto.OdooRequest;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OdooRequestTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void deserializesStringInputsForLimitOffsetContextAndCompanyId() throws Exception {
        String json = """
                {
                  "authentication": {
                    "url": "https://demo.odoo.com",
                    "database": "prod_db",
                    "apiKey": "secret"
                  },
                  "operation": "SEARCH_READ",
                  "model": "res.partner",
                  "fields": "[\\"name\\", \\"email\\"]",
                  "domain": "[[\\"active\\", \\"=\\", true]]",
                  "limit": "25",
                  "offset": "50",
                  "context": "{\\"lang\\": \\"fr_FR\\"}",
                  "company_id": "3"
                }
                """;

        OdooRequest req = MAPPER.readValue(json, OdooRequest.class);
        req.validate();

        assertThat(req.fields()).containsExactly("name", "email");
        assertThat(req.domain()).isEqualTo(List.of(List.of("active", "=", true)));
        assertThat(req.limit()).isEqualTo(25);
        assertThat(req.offset()).isEqualTo(50);
        assertThat(req.companyId()).isEqualTo(3);

        Map<String, Object> effectiveContext = req.buildEffectiveContext();
        assertThat(effectiveContext).containsEntry("lang", "fr_FR");
        assertThat(effectiveContext).containsEntry("company_id", 3);
        assertThat(effectiveContext).containsEntry("allowed_company_ids", List.of(3));
    }

    @Test
    void blankOptionalStringsMapToNull() throws Exception {
        String json = """
                {
                  "authentication": {
                    "url": "https://demo.odoo.com",
                    "database": "prod_db",
                    "apiKey": "secret"
                  },
                  "operation": "SEARCH_READ",
                  "model": "res.partner",
                  "limit": "",
                  "offset": "   ",
                  "company_id": "",
                  "context": ""
                }
                """;

        OdooRequest req = MAPPER.readValue(json, OdooRequest.class);
        req.validate();

        assertThat(req.limit()).isNull();
        assertThat(req.offset()).isNull();
        assertThat(req.companyId()).isNull();
        assertThat(req.context()).isNull();
        assertThat(req.buildEffectiveContext()).isEqualTo(Map.of("lang", "en_US"));
    }

    @Test
    void explicitAllowedCompanyIdsAreNotOverriddenByCompanyId() {
        OdooRequest req = new OdooRequest();
        req.setOperation("SEARCH_READ");
        req.setModel("account.move");
        req.setContext(Map.of("allowed_company_ids", List.of(1, 2)));
        req.setCompanyId(2);

        Map<String, Object> effective = req.buildEffectiveContext();
        assertThat(effective).containsEntry("allowed_company_ids", List.of(1, 2));
        assertThat(effective).containsEntry("company_id", 2);
        assertThat(effective).containsEntry("lang", "en_US");
    }

    @Test
    void validateRejectsNegativeLimitOffsetAndNonPositiveCompanyId() {
        OdooRequest badLimit = new OdooRequest();
        badLimit.setOperation("SEARCH_READ");
        badLimit.setModel("res.partner");
        badLimit.setLimit(-1);
        assertThatThrownBy(badLimit::validate)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("limit");

        OdooRequest badOffset = new OdooRequest();
        badOffset.setOperation("SEARCH_READ");
        badOffset.setModel("res.partner");
        badOffset.setOffset(-5);
        assertThatThrownBy(badOffset::validate)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("offset");

        OdooRequest badCompany = new OdooRequest();
        badCompany.setOperation("SEARCH_READ");
        badCompany.setModel("res.partner");
        badCompany.setCompanyId(0);
        assertThatThrownBy(badCompany::validate)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("company_id");
    }
}
