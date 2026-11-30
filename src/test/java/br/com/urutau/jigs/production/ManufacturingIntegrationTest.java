package br.com.urutau.jigs.production;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import br.com.urutau.jigs.catalog.CatalogService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:manufacturing;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
    "urutau.admin.primary.username=workshop", "urutau.admin.primary.password=manufacturing-fixture-one",
    "urutau.admin.secondary.username=office", "urutau.admin.secondary.password=manufacturing-fixture-two",
    "urutau.ai.gemini.api-key="
})
@AutoConfigureMockMvc
class ManufacturingIntegrationTest {
    private static final String BASE = "/api/manufacturing";
    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;
    @Autowired CatalogService catalog;
    @Autowired JdbcClient jdbc;

    @TestConfiguration
    static class FixtureClock {
        @Bean @Primary Clock manufacturingClock() { return Clock.fixed(Instant.parse("2026-12-01T01:30:00Z"), ZoneOffset.UTC); }
    }

    @Test
    void recordsCorrectsAndReconcilesWithoutReusingHistoricalUnits() throws Exception {
        long variant = variant("Urunaja", 10, "03");
        mvc.perform(get(BASE + "/balances")).andExpect(status().isUnauthorized());
        mvc.perform(post(BASE + "/lots").with(user("first").roles("ADMIN"))).andExpect(status().isForbidden());

        long cancelled = issueAndConfirm(variant, 20);
        long delivered = issueAndConfirm(variant, 10);
        invalidQuantity(variant, 0);
        invalidQuantity(variant, -1);
        invalidQuantity(variant, 2.5);
        invalidQuantity(variant, "4");
        write(BASE + "/preview", List.of(Map.of("variant", Long.MAX_VALUE, "quantity", 5)), "first").andExpect(status().isBadRequest());

        var first = input(variant, 12);
        var previous = preview(first, "first");
        var duplicate = request(UUID.randomUUID().toString(), first, previous);
        var firstReceipt = ok(write(BASE + "/lots", duplicate, "first"));
        var lot = firstReceipt.path("entries").get(0);
        assertThat(lot.path("actor").asString()).isEqualTo("first");
        assertThat(lot.path("origin").asString()).isEqualTo("MANUAL");
        assertThat(lot.path("quantity").asInt()).isEqualTo(12);
        assertThat(ok(write(BASE + "/lots", duplicate, "first")).path("entries").get(0).path("id")).isEqualTo(lot.path("id"));
        write(BASE + "/lots", duplicate, "second").andExpect(status().isConflict());
        getAs(BASE + "/attempts/" + duplicate.get("requestId"), "second").andExpect(status().isNotFound());

        var excessive = input(variant, 19);
        assertThat(preview(excessive, "first").get(0).path("warning").asString()).contains("limite");
        write(BASE + "/lots", request(UUID.randomUUID().toString(), excessive, preview(excessive, "first")), "first")
            .andExpect(status().isConflict());
        register(variant, 4, "second");

        var correction = Map.of("requestId", UUID.randomUUID().toString(), "lot", lot.path("lot").asString(),
            "revision", lot.path("revision").asString(), "quantity", 9, "reason", "Contagem revisada");
        var correctionReceipt = ok(write(BASE + "/corrections", correction, "first"));
        assertThat(correctionReceipt.path("entries").get(0).path("difference").asInt()).isEqualTo(-3);
        write(BASE + "/corrections", correction, "first").andExpect(status().isOk());
        write(BASE + "/corrections/preview", Map.of("lot", lot.path("lot").asString(), "revision", lot.path("revision").asString(),
            "quantity", 8, "reason", "Revisão concorrente"), "first").andExpect(status().isConflict());

        getAs(BASE + "/history?period=HOJE&variant=" + variant + "&origin=MANUAL&actor=first", "first")
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
            .andExpect(jsonPath("$.content.length()").value(2)).andExpect(jsonPath("$.content[0].status").value("CORRECAO"))
            .andExpect(jsonPath("$.content[1].quantity").value(12)).andExpect(jsonPath("$.content[1].effectiveQuantity").value(9));
        getAs(BASE + "/productivity?period=HOJE&variant=" + variant, "first").andExpect(status().isOk())
            .andExpect(jsonPath("$.from").value("2026-11-30")).andExpect(jsonPath("$.today").value(13))
            .andExpect(jsonPath("$.week").value(13)).andExpect(jsonPath("$.month").value(13))
            .andExpect(jsonPath("$.daily[0].units").value(13)).andExpect(jsonPath("$.models[0].name").value("Urunaja"))
            .andExpect(jsonPath("$.current.available").value(13));

        write("/api/orders/" + cancelled + "/cancel", Map.of("reason","Teste de saída"), "first").andExpect(status().isOk());
        var held = balance(variant);
        assertThat(held.path("held").asLong()).isEqualTo(13);
        assertThat(held.path("available").asLong()).isZero();
        assertThat(held.path("potentialExcess").asLong()).isEqualTo(3);
        assertThat(held.path("provisionalPercent").isNull()).isTrue();
        issueAndConfirm(variant, 20);
        assertThat(preview(input(variant, 1), "first").get(0).path("warning").asString()).contains("reconciliação");
        write("/api/orders/" + delivered + "/deliver", Map.of(), "first").andExpect(status().isOk());
        assertThat(balance(variant).path("held").asLong()).isEqualTo(13);
        assertThat(balance(variant).path("available").asLong()).isZero();

        jdbc.sql("update catalog_product set name = 'Urunaja Revisada' where name = 'Urunaja'").update();
        getAs(BASE + "/lots/" + lot.path("lot").asString(), "first").andExpect(status().isOk())
            .andExpect(jsonPath("$[0].variant.model").value("Urunaja"))
            .andExpect(jsonPath("$[1].observation").value("Contagem revisada"));
        jdbc.sql("update catalog_product set name = 'Urunaja' where name = 'Urunaja Revisada'").update();
        assertThat(jdbc.sql("select count(*) from assistant_audit where tool = 'MANUFACTURING_CORRECT'")
            .query(Long.class).single()).isGreaterThanOrEqualTo(1L);
    }

    @Test
    void concurrentManufacturingUsesOneCapacityAndAllowsInactiveDemand() throws Exception {
        long variant = variant("Spinner", 12, "03");
        long quote = issueAndConfirm(variant, 15);
        jdbc.sql("update catalog_variant set active = false where id = :variant").param("variant", variant).update();
        var items = input(variant, 9);
        var snapshot = preview(items, "first");
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> launch(start, items, snapshot, "first"));
            var b = pool.submit(() -> launch(start, items, snapshot, "second"));
            start.countDown();
            assertThat(List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS))).containsExactlyInAnyOrder(200, 409);
        }
        assertThat(balance(variant).path("recorded").asLong()).isEqualTo(9);
        write("/api/orders/" + quote + "/deliver", Map.of(), "first").andExpect(status().isOk());
        assertThat(balance(variant).path("held").asLong()).isEqualTo(9);
    }

    @Test
    void assistantManagesBatchAndExplicitContextThroughProposals() throws Exception {
        long urunaja = variant("Urunaja", 10, "01");
        long spinner = variant("Spinner", 12, "01");
        issueAndConfirm(urunaja, 20);
        issueAndConfirm(spinner, 20);
        var conversation = new MockHttpSession();
        var proposal = message(conversation, "Hoje fabriquei 3 Urunaja de 10g na cor 01 e 4 Spinner de 12g na cor 01.");
        assertThat(proposal.path("proposal").path("card").toString()).contains("Urunaja", "Spinner");
        decide(conversation, proposal, false).andExpect(status().isOk());
        assertThat(balance(urunaja).path("recorded").asInt()).isZero();

        var obsolete = message(conversation, "Fabriquei 3 Urunaja de 10g na cor 01 e 5 Spinner de 12g na cor 01.");
        register(spinner, 1, "second");
        assertThat(ok(decide(conversation, obsolete, true)).toString()).contains("Falhou");
        assertThat(balance(urunaja).path("recorded").asInt()).isZero();

        var second = message(conversation, "Fabriquei 4 Urunaja de 10g na cor 01 e 5 Spinner de 12g na cor 01.");
        assertThat(ok(decide(conversation, second, true)).toString()).contains("Fabricação registrada");
        assertThat(balance(urunaja).path("recorded").asInt()).isEqualTo(4);
        assertThat(message(conversation, "Quantas Urunaja de 10g foram fabricadas hoje?").toString()).contains("4 unidades", "Cor 01");
        var context = message(conversation, "Registre mais 2 da cor 01.");
        assertThat(context.path("proposal").path("card").toString()).contains("Urunaja", "2 novas");
        assertThat(ok(decide(conversation, context, true)).toString()).contains("Fabricação registrada");
        assertThat(message(conversation, "Corrija meu último registro de 2 para 1 unidades.").path("text").asString()).contains("motivo");
        var correction = message(conversation, "Motivo: contagem da caixa.");
        assertThat(correction.path("proposal").path("card").toString()).contains("2 → 1");
        assertThat(ok(decide(conversation, correction, true)).toString()).contains("Correção registrada");
        assertThat(message(conversation, "Registre mais 10 unidades daquela isca.").path("proposal").isNull()).isTrue();
        assertThat(message(conversation, "Fabriquei 2 Urunaja de 10g cor 01 cor 02.").path("text").asString())
            .contains("uma única cor");
        assertThat(message(conversation, "Quantas unidades produzidas hoje?").path("text").asString()).contains("11 unidades");
        assertThat(message(conversation, "Qual modelo teve maior produção neste mês?").path("text").asString()).contains("Spinner", "6 unidades");


        getAs(BASE + "/history?origin=URUTAU_AI&variant=" + urunaja, "first").andExpect(status().isOk())
            .andExpect(jsonPath("$.content.length()").value(3)).andExpect(jsonPath("$.content[0].origin").value("URUTAU_AI"));
    }

    private int launch(CountDownLatch start, List<?> items, JsonNode snapshot, String actor) throws Exception {
        assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
        return write(BASE + "/lots", request(UUID.randomUUID().toString(), items, snapshot), actor).andReturn().getResponse().getStatus();
    }

    private Map<String, Object> request(String id, List<?> items, JsonNode expected) {
        return Map.of("requestId", id, "items", items, "expected", expected);
    }

    private JsonNode balance(long variant) throws Exception {
        var result = ok(getAs(BASE + "/balances", "first"));
        for (var row : result) if (row.path("variant").path("id").asLong() == variant) return row;
        throw new AssertionError("Variante sem saldo");
    }

    private void invalidQuantity(long variant, Object quantity) throws Exception {
        write(BASE + "/preview", input(variant, quantity), "first").andExpect(status().isBadRequest());
    }

    private List<Map<String, Object>> input(long variant, Object quantity) {
        return List.of(Map.of("variant", variant, "quantity", quantity));
    }

    private JsonNode preview(List<?> items, String actor) throws Exception {
        return ok(write(BASE + "/preview", items, actor));
    }

    private JsonNode register(long variant, int quantity, String actor) throws Exception {
        var items = input(variant, quantity);
        return ok(write(BASE + "/lots", request(UUID.randomUUID().toString(), items, preview(items, actor)), actor));
    }

    private long variant(String name, int weight, String color) {
        return catalog.list().stream().filter(row -> row.name().equals(name) || row.name().equals(name + " Revisada"))
            .flatMap(row -> row.variants().stream()).filter(row -> row.weight() == weight && row.color().equals(color)).findFirst().orElseThrow().id();
    }

    private long issueAndConfirm(long variant, int quantity) throws Exception {
        var items = List.of(Map.of("variantId", variant, "quantity", quantity));
        var preview = ok(write("/api/quotes/preview", Map.of("items", items), "first"));
        var quote = json.readTree(write("/api/quotes", Map.of("client", Map.of("name", "Cliente fictício"), "items", items,
            "requestId", UUID.randomUUID(), "reviewToken", preview.path("reviewToken").asString()), "first")
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsByteArray());
        long number = quote.path("number").asLong();
        write("/api/orders/" + number + "/confirm", Map.of(), "first").andExpect(status().isOk());
        return number;
    }

    private JsonNode message(MockHttpSession session, String message) throws Exception {
        var reply = ok(mvc.perform(post("/api/assistant/messages").session(session).with(user("first").roles("ADMIN")).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(Map.of("section", "PRODUCTION", "message", message)))));
        return reply.get(reply.size() - 1);
    }

    private ResultActions decide(MockHttpSession session, JsonNode reply, boolean confirm) throws Exception {
        return mvc.perform(post("/api/assistant/proposals/" + reply.path("proposal").path("id").asString() + "/decision")
            .session(session).with(user("first").roles("ADMIN")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(Map.of("confirm", confirm))));
    }

    private ResultActions getAs(String path, String actor) throws Exception {
        return mvc.perform(get(path).with(user(actor).roles("ADMIN")));
    }

    private ResultActions write(String path, Object data, String actor) throws Exception {
        return mvc.perform(post(path).with(user(actor).roles("ADMIN")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(data)));
    }

    private JsonNode ok(ResultActions action) throws Exception {
        return json.readTree(action.andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }
}
