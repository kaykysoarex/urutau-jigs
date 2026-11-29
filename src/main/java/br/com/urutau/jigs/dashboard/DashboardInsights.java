package br.com.urutau.jigs.dashboard;

import static br.com.urutau.jigs.dashboard.DashboardData.*;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;

@Service
public class DashboardInsights {
    private final DashboardCommercial commercial;
    private final DashboardRankings rankings;
    private final DashboardOperations operations;

    DashboardInsights(DashboardCommercial commercial, DashboardRankings rankings, DashboardOperations operations) {
        this.commercial = commercial;
        this.rankings = rankings;
        this.operations = operations;
    }

    public Summary summarize(DashboardPeriods.Selection period, String admin) {
        var report = commercial.report(period);
        var current = report.current();
        var sales = new ArrayList<String>();
        if (current.orders() == 0) sales.add("Sem pedidos confirmados no período. Ainda não há base para analisar os produtos vendidos.");
        else {
            sales.add(current.orders() + " pedidos confirmados, " + current.units() + " iscas e " + money(current.amount()) + " em valor comercial.");
            sales.add("Ticket médio de " + money(current.ticket()) + " e " + current.returningCustomers() + " clientes recorrentes identificados.");
            var leaders = rankings.products(period.current(), Dimension.MODELO, Sort.ISCAS, 0).content().stream().limit(3)
                .map(row -> row.name() + " (" + row.units() + " iscas)").toList();
            if (!leaders.isEmpty()) sales.add("Mais comercializados: " + String.join(", ", leaders) + ".");
            if (current.returningCustomers() > 0) sales.add("Houve novas compras de clientes com mais de um pedido confirmado.");
        }
        var amount = report.changes().get("amount");
        if (amount.percent() == null) {
            sales.add("Sem valor confirmado no período anterior para calcular a variação percentual.");
            if (amount.difference().signum() != 0) sales.add("Diferença absoluta de " + money(amount.difference()) + ".");
        } else {
            sales.add("Valor confirmado em relação ao período anterior: " + amount.percent().toPlainString().replace('.', ',')
                + "% (" + money(amount.difference()) + "). " + period.comparisonBasis());
        }
        if (current.conversion() != null) sales.add("Conversão dos orçamentos emitidos no período: "
            + current.conversion().toPlainString().replace('.', ',') + "%.");

        var live = operations.current();
        var queue = live.queue();
        var production = new ArrayList<String>();
        production.add(queue.orders() == 0 ? "Nenhum pedido na fila de produção."
            : queue.orders() + " pedidos ativos e " + queue.demandedUnits() + " iscas demandadas.");
        if (queue.first() != null) production.add("Primeiro na fila: pedido nº " + queue.first().orderNumber() + ".");
        if (live.topModel() != null) production.add("Maior demanda ativa: " + live.topModel().name() + " (" + live.topModel().units() + " iscas).");

        var attention = new ArrayList<String>();
        var actions = new ArrayList<String>();
        if (queue.overdue() > 0) attention.add(queue.overdue() + " pedidos em atraso.");
        if (queue.dueToday() > 0) attention.add(queue.dueToday() + " pedidos vencem hoje.");
        if (queue.upcoming() > 0) attention.add(queue.upcoming() + " pedidos com prazo próximo.");
        if (!attention.isEmpty()) actions.add("Abra a fila de produção e confira os prazos dos pedidos destacados.");
        appendAttention(operations.attention(admin), attention, actions);
        return new Summary(period, List.copyOf(sales), List.copyOf(production), List.copyOf(attention), List.copyOf(actions));
    }

    private static void appendAttention(List<Alert> alerts, List<String> attention, List<String> actions) {
        for (var alert : alerts) {
            if (alert.count() == 0) continue;
            switch (alert.type()) {
                case "PENDENTE" -> {
                    attention.add(alert.count() + " orçamentos aguardando confirmação.");
                    actions.add("Revise as propostas pendentes antes de organizar os novos lotes.");
                }
                case "PRECOS" -> {
                    attention.add(alert.count() + " modelos ativos com preços a revisar.");
                    actions.add("Confira as gramaturas com valores indefinidos ou divergentes na tabela de preços.");
                }
                case "RASCUNHOS" -> attention.add(alert.count() + " rascunhos seus em andamento.");
                default -> throw new IllegalArgumentException("Alerta não reconhecido");
            }
        }
    }

    public static String money(BigDecimal value) { return NumberFormat.getCurrencyInstance(Locale.forLanguageTag("pt-BR")).format(value); }
}
