package br.com.urutau.jigs.ai;

import static br.com.urutau.jigs.ai.AssistantLanguage.*;
import static br.com.urutau.jigs.ai.AssistantTools.*;
import static br.com.urutau.jigs.dashboard.DashboardData.*;
import static br.com.urutau.jigs.dashboard.DashboardInsights.money;
import static br.com.urutau.jigs.dashboard.DashboardPeriods.Preset.*;

import br.com.urutau.jigs.dashboard.DashboardCommercial;
import br.com.urutau.jigs.dashboard.DashboardInsights;
import br.com.urutau.jigs.dashboard.DashboardOperations;
import br.com.urutau.jigs.dashboard.DashboardPeriods;
import br.com.urutau.jigs.dashboard.DashboardRankings;
import br.com.urutau.jigs.quotes.CommercialReadModel;
import br.com.urutau.jigs.quotes.QuoteDtos.Status;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class AssistantIndicators {
    private static final Action OPEN = new Action("nav", "visao-geral", "Abrir Visão geral");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/uuuu");
    private final JdbcClient jdbc;
    private final DashboardPeriods periods;
    private final DashboardCommercial commercial;
    private final DashboardRankings rankings;
    private final DashboardOperations operations;
    private final DashboardInsights insights;

    AssistantIndicators(JdbcClient jdbc, DashboardPeriods periods, DashboardCommercial commercial,
                        DashboardRankings rankings, DashboardOperations operations, DashboardInsights insights) {
        this.jdbc = jdbc;
        this.periods = periods;
        this.commercial = commercial;
        this.rankings = rankings;
        this.operations = operations;
        this.insights = insights;
    }

    static boolean manages(String text, boolean conversational) {
        if (has(text, "confirme", "cancele", "cadastre", "registre", "altere", "entregue o", "duplique", "vincule",
            "crie", "rascunho", "altere o preco")) return false;
        return has(text, "ticket medio", "taxa de conversao", "maior pedido", "cliente mais compr", "maior saida",
            "mais vendid", "situacoes precisam", "precisa da minha atencao", "prioridades", "analise comercial", "analise gerencial", "quantas entregas",
            "como esta minha empresa", "como esta a producao", "resumo comercial", "resumo inteligente", "vendas foram feitas",
            "clientes recorrentes", "ranking", "melhor cliente", "indicadores gerenciais")
            || has(text, "compare", "comparacao") && has(text, "venda", "indicador", "comercial")
            || has(text, "quantos pedidos", "quantas vendas") && has(text, "lojista", "consumidor final")
            || conversational && text.startsWith("e ") && has(text, "lojista", "consumidor", "ticket", "ontem", "hoje",
                "semana", "mes", "ano", "conversao", "cor", "gramatura", "cliente", "producao");
    }

    DashboardPeriods.Selection period(String text, List<LocalDate> explicit) {
        if (!explicit.isEmpty()) {
            if (explicit.size() != 2) throw invalid("Informe duas datas válidas para o intervalo.");
            return periods.select(PERSONALIZADO, explicit.getFirst(), explicit.getLast());
        }
        var preset = has(text, "ultimos tres meses", "ultimos 3 meses") ? MESES_3
            : has(text, "ultimos 90 dias") ? DIAS_90 : has(text, "ultimos 30 dias") ? DIAS_30
            : has(text, "esta semana", "nesta semana", "semana atual") ? SEMANA
            : has(text, "este ano", "neste ano", "ano atual") ? ANO
            : has(text, "este mes", "neste mes", "deste mes", "mes atual") ? MES
            : has(text, "mes passado", "mes anterior") ? MES_ANTERIOR
            : has(text, "hoje") ? HOJE : has(text, "ontem") ? ONTEM : MES;
        return periods.select(preset, null, null);
    }

    Reply report(Actor actor, String raw, String text, AssistantCoordinator.Context context) {
        var specified = dates(raw);
        var period = context.management != null && specified.isEmpty()
            && !has(text, "hoje", "ontem", "semana", "mes", "ano", "ultimos") ? context.management : period(text, specified);
        context.management = period;
        if (has(text, "maior pedido", "pedido de maior valor")) {
            var largest = rankings.highest(period.current());
            return largest == null ? new Reply("Nenhum pedido confirmado em " + label(period.current()) + ".")
                : new Reply("Maior pedido confirmado em " + label(period.current()) + ".", List.of(new Card(
                    "Pedido nº " + largest.orderNumber() + " · " + largest.client(),
                    List.of(money(largest.amount()), largest.units() + " iscas"),
                    List.of(new Action("order", Long.toString(largest.quoteNumber()), "Abrir pedido")))));
        }
        if (has(text, "como esta a producao") || text.matches("e (?:a )?producao(?: atualmente| agora)?")) return production();
        if (has(text, "prioridades", "atencao", "resumo comercial", "resumo inteligente", "analise", "como esta minha empresa")) {
            var report = insights.summarize(period, actor.name());
            var onlyAttention = has(text, "prioridades", "atencao") && !has(text, "analise", "vendas", "empresa");
            var cards = new ArrayList<Card>();
            if (!onlyAttention) {
                cards.add(new Card("Comercial · " + label(period.current()), report.commercial()));
                cards.add(new Card("Produção atual", report.production(), List.of(new Action("nav", "producao", "Abrir produção"))));
            }
            cards.add(new Card("Precisa da sua atenção", report.attention().isEmpty()
                ? List.of("Nenhuma situação sinalizada neste momento.") : report.attention(), List.of(OPEN)));
            if (!report.actions().isEmpty()) cards.add(new Card("Ações sugeridas", report.actions()));
            return new Reply(onlyAttention ? "Prioridades com base na situação atual." : "Resumo com os registros do painel.", cards);
        }

        var report = commercial.report(period);
        var now = report.current();
        var cards = new ArrayList<Card>();
        var details = new ArrayList<>(List.of(now.orders() + " pedidos confirmados · " + now.units() + " iscas",
            "Valor comercial confirmado: " + money(now.amount()),
            "Ticket médio: " + (now.ticket() == null ? "sem pedidos na base" : money(now.ticket())),
            now.newCustomers() + " clientes novos · " + now.returningCustomers() + " recorrentes",
            "Entregas no período: " + report.deliveries().orders() + " · " + report.deliveries().units() + " iscas",
            "Orçamentos emitidos: " + now.quotes() + " · conversão: " + percent(now.conversion())));
        if (has(text, "lojista", "consumidor", "tabela", "vendas foram feitas")) {
            report.tiers().forEach(tier -> details.add((tier.code().equals("LOJISTA") ? "Lojista" : "Consumidor final")
                + ": " + tier.orders() + " pedidos · " + tier.units() + " iscas · " + money(tier.amount())));
        }
        cards.add(new Card(label(period.current()), details, List.of(OPEN)));
        if (has(text, "compar", "mudou", "variacao")) {
            var variation = report.changes().get("amount");
            cards.add(new Card("Comparação com " + label(period.previous()), List.of(
                "Valor anterior: " + money(report.previous().amount()),
                "Diferença: " + money(variation.difference()) + " · " + percent(variation.percent()),
                "Pedidos anteriores: " + report.previous().orders() + " · iscas: " + report.previous().units(),
                period.comparisonBasis())));
        }
        boolean productRanking = has(text, "vendid", "ranking", "maior saida", "gramatura", "combinacao", "e as cores");
        if (productRanking) {
            var dimension = has(text, "gramatura") ? Dimension.GRAMATURA : has(text, "cor") ? Dimension.COR
                : has(text, "combinacao") ? Dimension.COMBINACAO : Dimension.MODELO;
            var list = rankings.products(period.current(), dimension, has(text, "por valor") ? Sort.VALOR : Sort.ISCAS, 0).content();
            cards.add(new Card("Produtos mais comercializados", list.isEmpty() ? List.of("Sem pedidos confirmados.")
                : list.stream().map(row -> productLabel(row) + " · " + row.units() + " iscas · " + money(row.amount())).toList(), List.of(OPEN)));
        }
        if (has(text, "mais compr", "melhor cliente", "ranking de clientes")) {
            var list = rankings.customers(period.current(), has(text, "por pedidos") ? Sort.PEDIDOS
                : has(text, "por unidades", "por iscas") ? Sort.ISCAS : Sort.VALOR, 0).content();
            cards.add(new Card("Clientes com maior movimentação", list.isEmpty() ? List.of("Sem pedidos confirmados.")
                : list.stream().map(row -> row.name() + (row.id() == null ? " · sem cadastro vinculado, orçamento " + row.quoteNumber() : "")
                    + " · " + row.orders() + " pedidos · " + money(row.amount())).toList(), List.of(OPEN)));
        }
        return new Reply("Indicadores comerciais em America/Sao_Paulo.", cards);
    }

    private Reply production() {
        var snapshot = operations.current();
        var queue = snapshot.queue();
        var details = new ArrayList<>(List.of(queue.orders() + " pedidos · " + queue.demandedUnits() + " iscas demandadas",
            queue.overdue() + " em atraso · " + queue.dueToday() + " vencem hoje · " + queue.upcoming() + " com prazo próximo"));
        if (queue.first() != null) details.add("Primeiro na fila: pedido nº " + queue.first().orderNumber());
        if (snapshot.topModel() != null) details.add("Maior demanda ativa: " + snapshot.topModel().name());
        return new Reply("Situação atual da produção.", List.of(new Card("Fila de produção", details,
            List.of(new Action("nav", "producao", "Abrir produção"), new Action("nav", "fabricacao-consolidada", "Abrir fabricação consolidada")))));
    }

    private static String productLabel(Product product) {
        var parts = new ArrayList<String>();
        if (product.name() != null) parts.add(product.name());
        if (product.weight() != null) parts.add(product.weight() + " g");
        if (product.color() != null) parts.add("Cor " + product.color());
        return String.join(" · ", parts);
    }

    private static String label(DashboardPeriods.Window window) { return DATE.format(window.from()) + " a " + DATE.format(window.through()); }
    private static String percent(java.math.BigDecimal percent) {
        return percent == null ? "sem base comparativa" : percent.toPlainString().replace('.', ',') + "%";
    }

    Reply records(Actor actor, DashboardPeriods.Selection period, boolean orders, String status, boolean highest) {
        actor.name();
        var window = period.current();
        if (highest && orders) {
            var largest = rankings.highest(window);
            return largest == null ? new Reply("Nenhum pedido confirmado no período.")
                : new Reply("Maior pedido confirmado em " + label(window) + ".", List.of(new Card(largest.client(),
                    List.of(money(largest.amount())), List.of(new Action("order", Long.toString(largest.quoteNumber()), "Abrir pedido")))));
        }
        String when = orders ? "o.confirmed_at" : "q.created_at";
        var sql = "select q.id, q.client_name, q.status, q.total, q.total_quantity, o.number, o.delivered_at from commercial_quote q "
            + (orders ? "join" : "left join") + " commercial_order o on o.quote_id = q.id where " + when
            + " >= :start and " + when + " < :end and (:status = '' or q.status = :status)"
            + " order by " + (highest ? "q.total desc" : when + " desc") + ", q.id desc limit " + (highest ? "1" : "12");
        var values = jdbc.sql(sql).param("start", window.start()).param("end", window.end()).param("status", status)
            .query((row, index) -> new Card((orders ? "Pedido nº " + row.getLong("number") : "Orçamento nº " + row.getLong("id"))
                + " · " + row.getString("client_name"), List.of(row.getString("status"), row.getLong("total_quantity") + " unidades · "
                    + money(row.getBigDecimal("total"))), List.of(new Action("order", Long.toString(row.getLong("id")), "Abrir registro")),
                CommercialReadModel.displayStatus(Status.valueOf(row.getString("status")),
                    row.getObject("number") != null, row.getObject("delivered_at") != null))).list();
        return new Reply(values.isEmpty() ? "Nenhum registro em " + label(window) + "." : "Registros de " + label(window) + ".", values);
    }
}
