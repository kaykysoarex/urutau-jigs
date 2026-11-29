package br.com.urutau.jigs.dashboard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.math.BigDecimal;
import java.time.*;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:dashboard;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
    "urutau.admin.primary.username=dashboard-primary", "urutau.admin.primary.password=dashboard-primary-password",
    "urutau.admin.secondary.username=dashboard-secondary", "urutau.admin.secondary.password=dashboard-secondary-password",
    "urutau.ai.gemini.api-key="
})
@AutoConfigureMockMvc
@Transactional
class DashboardIntegrationTest {
    static final Instant NOW = Instant.parse("2026-11-27T01:30:00Z");
    @Autowired JdbcClient jdbc;
    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;

    @TestConfiguration
    static class TestClock {
        @Bean @Primary Clock commercialClock() { return Clock.fixed(NOW, ZoneOffset.UTC); }
    }

    @Test
    void readsConsistentBusinessCohortsAndCurrentOperations() throws Exception {
        long firstCustomer = customer("Mesmo nome", "2026-11-01T03:05:00", "primary");
        long secondCustomer = customer("Mesmo nome", "2026-10-23T03:05:00", "secondary");
        long spinner = variant("Spinner", 12, "03");
        long urunaja = variant("Urunaja", 10, "01");

        var older = quote(spinner, firstCustomer, "2026-10-10T03:00:00", "CONFIRMADO", "LOJISTA", 5, "80.00");
        order(older, "2026-10-12T03:00:00", "2026-11-20", false);
        var today = quote(spinner, firstCustomer, "2026-11-11T11:00:00", "CONFIRMADO", "CONSUMIDOR_FINAL", 4, "108.00");
        order(today, "2026-11-27T01:00:00", "2026-11-26", false);
        var delivered = quote(urunaja, secondCustomer, "2026-11-02T03:01:00", "CONFIRMADO", "LOJISTA", 30, "510.00");
        order(delivered, "2026-11-04T10:00:00", null, true);
        var unlinked = quote(urunaja, null, "2026-11-12T03:00:00", "CONFIRMADO", "CONSUMIDOR_FINAL", 3, "81.00");
        order(unlinked, "2026-11-12T10:00:00", "2026-11-28", false);
        long pending = quote(spinner, firstCustomer, "2026-11-11T13:00:00", "PENDENTE", "CONSUMIDOR_FINAL", 2, "54.00");
        var cancelled = quote(spinner, firstCustomer, "2026-11-11T03:00:00", "CANCELADO", "CONSUMIDOR_FINAL", 5, "135.00");
        order(cancelled, "2026-11-15T03:00:00", null, false);

        // Current names and availability must not replace the historical item snapshot.
        jdbc.sql("update catalog_product set name = 'Nome atual da Urunaja', active = false where name = 'Urunaja'").update();
        jdbc.sql("update commercial_settings set wholesale_threshold = 100").update();
        jdbc.sql("insert into quote_draft(id,owner,version,created_at,updated_at,content) values(:id,'primary',0,:at,:at,'{}')")
            .param("id", UUID.randomUUID().toString()).param("at", LocalDateTime.parse("2026-11-12T05:00:00")).update();
        jdbc.sql("""
            insert into commercial_event(quote_id,action,actor,occurred_at) values
              (:today,'CONFIRMACAO','primary',:at), (:today,'EDICAO','primary',:at)
            """).param("today", today).param("at", LocalDateTime.parse("2026-11-27T01:00:00")).update();

        mvc.perform(get("/api/dashboard/commercial")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/dashboard/commercial").with(user("visitor").roles("USER"))).andExpect(status().isForbidden());
        read("/api/dashboard/commercial")
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.period.current.through").value("2026-11-26"))
            .andExpect(jsonPath("$.period.previous.through").value("2026-10-26"))
            .andExpect(jsonPath("$.current.amount").value(699))
            .andExpect(jsonPath("$.current.orders").value(3))
            .andExpect(jsonPath("$.current.units").value(37))
            .andExpect(jsonPath("$.current.ticket").value(233))
            .andExpect(jsonPath("$.current.newCustomers").value(1))
            .andExpect(jsonPath("$.current.returningCustomers").value(1))
            .andExpect(jsonPath("$.current.conversion").value(60))
            .andExpect(jsonPath("$.previous.amount").value(80))
            .andExpect(jsonPath("$.changes.amount.difference").value(619))
            .andExpect(jsonPath("$.changes.amount.percent").value(773.75))
            .andExpect(jsonPath("$.conversion.issued").value(5))
            .andExpect(jsonPath("$.conversion.pending").value(1))
            .andExpect(jsonPath("$.conversion.cancelled").value(1))
            .andExpect(jsonPath("$.conversion.pendingAmount").value(54))
            .andExpect(jsonPath("$.conversion.statuses[2].count").value(1))
            .andExpect(jsonPath("$.tiers[1].amount").value(510))
            .andExpect(jsonPath("$.tiers[1].units").value(30))
            .andExpect(jsonPath("$.tiers[1].share").value(33.33));
        read("/api/dashboard/commercial?preset=PERSONALIZADO&from=2026-11-11&through=2026-11-11")
            .andExpect(jsonPath("$.current.orders").value(0))
            .andExpect(jsonPath("$.conversion.converted").value(1))
            .andExpect(jsonPath("$.conversion.percent").value(33.33));
        read("/api/dashboard/commercial?preset=HOJE")
            .andExpect(jsonPath("$.current.orders").value(1))
            .andExpect(jsonPath("$.changes.amount.percent").value(org.hamcrest.Matchers.nullValue()));
        read("/api/dashboard/commercial?preset=ONTEM")
            .andExpect(jsonPath("$.current.orders").value(0))
            .andExpect(jsonPath("$.current.ticket").value(org.hamcrest.Matchers.nullValue()))
            .andExpect(jsonPath("$.current.conversion").value(org.hamcrest.Matchers.nullValue()));
        read("/api/dashboard/evolution?granularity=DIA")
            .andExpect(jsonPath("$.points.length()").value(26))
            .andExpect(jsonPath("$.points[0].orders").value(0))
            .andExpect(jsonPath("$.points[25].orders").value(1))
            .andExpect(jsonPath("$.points[25].amount").value(108));
        read("/api/dashboard/evolution?preset=HOJE").andExpect(jsonPath("$.points[0].amount").value(108));
        read("/api/dashboard/evolution?preset=ANO&granularity=MES").andExpect(jsonPath("$.points[10].amount").value(699));
        read("/api/dashboard/products").andExpect(jsonPath("$.content[0].name").value("Urunaja"))
            .andExpect(jsonPath("$.content[0].units").value(33));
        read("/api/dashboard/products?dimension=GRAMATURA").andExpect(jsonPath("$.content[0].weight").value(10));
        read("/api/dashboard/products?dimension=COR").andExpect(jsonPath("$.content[0].color").value("01"));
        read("/api/dashboard/products?dimension=COMBINACAO").andExpect(jsonPath("$.content[0].variantId").value((int) urunaja));
        read("/api/dashboard/customers").andExpect(jsonPath("$.content.length()").value(3))
            .andExpect(jsonPath("$.content[0].id").value((int) secondCustomer))
            .andExpect(jsonPath("$.content[1].id").value((int) firstCustomer))
            .andExpect(jsonPath("$.content[2].quoteNumber").value((int) unlinked));
        read("/api/dashboard/operations")
            .andExpect(jsonPath("$.queue.orders").value(3))
            .andExpect(jsonPath("$.queue.demandedUnits").value(12))
            .andExpect(jsonPath("$.queue.overdue").value(1))
            .andExpect(jsonPath("$.queue.dueToday").value(1))
            .andExpect(jsonPath("$.queue.upcoming").value(1))
            .andExpect(jsonPath("$.queue.first.quoteNumber").value((int) older))
            .andExpect(jsonPath("$.topModel.name").value("Spinner"));
        read("/api/dashboard/attention").andExpect(jsonPath("$[2].count").value(1));
        mvc.perform(get("/api/dashboard/attention").with(user("secondary").roles("ADMIN")))
            .andExpect(status().isOk()).andExpect(jsonPath("$[2].count").value(0));
        read("/api/dashboard/events").andExpect(jsonPath("$[0].type").value("CONFIRMACAO"));
        read("/api/dashboard/summary?preset=ONTEM").andExpect(jsonPath("$.commercial[0]").value(org.hamcrest.Matchers.containsString("Sem pedidos")))
            .andExpect(jsonPath("$.production[0]").value(org.hamcrest.Matchers.containsString("3 pedidos ativos")));
        read("/api/quotes?status=PENDENTE").andExpect(jsonPath("$.content[0].number").value((int) pending));
        mvc.perform(get("/api/dashboard/commercial?preset=PERSONALIZADO&from=2026-12-03&through=2026-11-01")
            .with(user("primary").roles("ADMIN"))).andExpect(status().isBadRequest());

        var session = new MockHttpSession();
        assertThat(question(session, "Compare as vendas deste mês com o mês passado.")).contains("699,00", "80,00");
        assertThat(question(session, "E para lojistas?")).contains("Lojista: 1 pedidos", "510,00");
        assertThat(question(session, "Qual foi meu maior pedido?")).contains("510,00").doesNotContain("699,00");
        assertThat(question(session, "Qual é meu ticket médio hoje?")).contains("108,00");
        assertThat(question(session, "E a gramatura com maior saída?")).contains("12 g");
        assertThat(question(session, "Faça uma análise comercial dos últimos três meses.")).contains("Precisa da sua atenção");
        assertThat(question(session, "Como está a produção atualmente?")).contains("12 iscas demandadas");
    }

    @Test
    void periodsAlignCutoffInSaoPauloAndClampShorterMonths() {
        var periods = new DashboardPeriods(Clock.fixed(Instant.parse("2026-03-31T17:00:00Z"), ZoneOffset.UTC));
        var range = periods.select(DashboardPeriods.Preset.MES, null, null);
        assertThat(range.current().end()).isEqualTo(LocalDateTime.parse("2026-03-31T17:00:00"));
        assertThat(range.previous().through()).isEqualTo(LocalDate.parse("2026-02-28"));
        assertThat(range.previous().cutoff()).isNull();
        var daily = periods.select(DashboardPeriods.Preset.HOJE, null, null);
        assertThat(daily.previous().end()).isEqualTo(LocalDateTime.parse("2026-03-30T17:00:00"));
    }

    private ResultActions read(String url) throws Exception {
        return mvc.perform(get(url).with(user("primary").roles("ADMIN"))).andExpect(status().isOk());
    }

    private String question(MockHttpSession session, String message) throws Exception {
        var response = mvc.perform(post("/api/assistant/messages").with(user("primary").roles("ADMIN")).with(csrf()).session(session)
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(Map.of("section", "OVERVIEW", "message", message))))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        var messages = json.readTree(response);
        return messages.get(messages.size() - 1).toString();
    }

    private long customer(String name, String at, String actor) {
        jdbc.sql("insert into commercial_customer(name,active,created_at,updated_at,version) values(:name,true,:at,:at,0)")
            .param("name", name).param("at", LocalDateTime.parse(at)).update();
        long id = last("commercial_customer", "id");
        jdbc.sql("insert into customer_audit_event(customer_id,action,actor,occurred_at) values(:id,'CADASTRO',:actor,:at)")
            .param("id", id).param("actor", actor).param("at", LocalDateTime.parse(at)).update();
        return id;
    }

    private long variant(String name, int weight, String color) {
        return jdbc.sql("""
            select v.id from catalog_variant v join catalog_product p on p.id = v.product_id
            where p.name = :name and v.weight_grams = :weight and v.color_code = :color
            """).param("name", name).param("weight", weight).param("color", color).query(Long.class).single();
    }

    private long quote(long variant, Long client, String at, String status, String tier, int units, String value) {
        var time = LocalDateTime.parse(at);
        var amount = new BigDecimal(value);
        jdbc.sql("""
            insert into commercial_quote(request_id,created_by,created_at,issued_on,client_name,customer_id,total_quantity,total,price_tier,status)
            values(:ref,'primary',:at,:issued,'Mesmo nome',:client,:units,:amount,:tier,:status)
            """).param("ref", UUID.randomUUID().toString()).param("at", time).param("issued", time.toLocalDate())
            .param("client", client).param("units", units).param("amount", amount).param("tier", tier).param("status", status).update();
        long id = last("commercial_quote", "id");
        jdbc.sql("""
            insert into commercial_quote_item(quote_id,variant_id,model_name,weight_grams,color_code,quantity,unit_price,subtotal)
            select :id,v.id,p.name,v.weight_grams,v.color_code,:units,:unit,:amount
            from catalog_variant v join catalog_product p on p.id=v.product_id where v.id=:variant
            """).param("id", id).param("variant", variant).param("units", units).param("unit", amount.divide(BigDecimal.valueOf(units)))
            .param("amount", amount).update();
        return id;
    }

    private long order(long quote, String at, String deadline, boolean delivered) {
        var time = LocalDateTime.parse(at);
        jdbc.sql("""
            insert into commercial_order(internal_id,quote_id,confirmed_at,confirmed_by,expected_on,notes,version,delivered_at,delivered_by)
            values(:ref,:quote,:at,'primary',:deadline,'',0,:delivered,:deliveredBy)
            """).param("ref", UUID.randomUUID().toString()).param("quote", quote).param("at", time)
            .param("deadline", deadline == null ? null : LocalDate.parse(deadline))
            .param("delivered", delivered ? time.plusDays(1) : null).param("deliveredBy", delivered ? "primary" : null).update();
        return last("commercial_order", "number");
    }

    private long last(String table, String id) {
        return jdbc.sql("select max(" + id + ") from " + table).query(Long.class).single();
    }
}
