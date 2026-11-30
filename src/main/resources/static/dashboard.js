"use strict";

const dashboard = {
  period: { preset: "MES" }, tab: "commercial", requests: new Map(), series: null, index: 0, timer: null,
  rankingDirty: true, alerts: { deadlines: null, admin: null }
};
const dashboardKpis = [
  ["amount", "Valor confirmado", "receipt", "pedidos"],
  ["orders", "Pedidos confirmados", "list", "pedidos"],
  ["units", "Iscas comercializadas", "boxes"],
  ["ticket", "Ticket médio", "tag"],
  ["quotes", "Orçamentos emitidos", "archive", "meus-orcamentos"],
  ["newCustomers", "Novos clientes", "user", "clientes"],
  ["returningCustomers", "Clientes recorrentes", "user", "clientes"],
  ["conversion", "Taxa de conversão", "check"]
];
const dashboardViews = ["commercial", "production", "analysis"];
const dashboardHeadlineKpis = dashboardKpis.slice(1, 5);
const dashboardMoneyKeys = ["amount", "ticket"];
const dashboardPercent = value => new Intl.NumberFormat("pt-BR", { maximumFractionDigits: 2 }).format(value) + "%";
const dashboardFormat = (value, key) => value == null ? "—" : dashboardMoneyKeys.includes(key)
  ? moneyFormat.format(value) : key === "conversion" ? dashboardPercent(value) : numberFormat.format(value);
const dashboardPeriodText = period => orderCalendar(period.from) + " a " + orderCalendar(period.through);

function dashboardAmount(host, formatted) {
  const match = formatted.match(/^(R\$\s+)(.+)$/u);
  host.classList.toggle("dashboard-money", Boolean(match));
  if (!match) {
    host.textContent = formatted;
    return;
  }
  const digits = element("span", "dashboard-money-digits");
  for (const group of match[2].split(".")) {
    if (digits.hasChildNodes()) digits.append(".", document.createElement("wbr"));
    digits.append(group);
  }
  host.replaceChildren(element("span", "", match[1]), digits);
}

function dashboardDescription(text, tone = "") {
  const result = element("p", "dashboard-message" + (tone ? " " + tone : ""), text);
  result.setAttribute("role", "status");
  return result;
}

function dashboardReport(id, text, tone) {
  byId(id).replaceChildren(dashboardDescription(text, tone));
}

async function dashboardRequest(name, target, params, render, extra = {}) {
  dashboard.requests.get(name)?.abort();
  const controller = new AbortController();
  dashboard.requests.set(name, controller);
  if (!extra.loading) dashboardReport(target, "Carregando…");
  byId(target).setAttribute("aria-busy", "true");
  try {
    const query = new URLSearchParams(params);
    const data = await api("/api/dashboard/" + name + (query.size ? "?" + query : ""), { signal: controller.signal });
    if (!controller.signal.aborted) {
      render(data);
      positionAssistant();
    }
  } catch (error) {
    if (controller.signal.aborted) return;
    const description = error.status === 0 ? "Conexão indisponível. Atualize quando a conexão voltar."
      : "Erro de consulta. " + error.message;
    dashboardReport(target, description, "form-error");
    extra.error?.(description);
  } finally {
    if (!controller.signal.aborted) {
      byId(target).removeAttribute("aria-busy");
      dashboard.requests.delete(name);
    }
  }
}

function dashboardLoadingCommercial() {
  byId("dashboard-commercial").replaceChildren(dashboardValue("—", null),
    dashboardMetricGrid(dashboardHeadlineKpis, {}));
  dashboardReport("dashboard-status", "Carregando estados…");
  dashboardReport("dashboard-conversion", "Carregando conversão…");
  dashboardReport("dashboard-tiers", "Carregando tabelas…");
  dashboardReport("dashboard-client-metrics", "Carregando clientes…");
}

function cancelDashboardSummary() {
  dashboard.requests.get("summary")?.abort();
  dashboard.requests.delete("summary");
  byId("dashboard-summary").replaceChildren();
  byId("dashboard-summary").removeAttribute("aria-busy");
  byId("dashboard-summary-button").disabled = false;
}

function refreshDashboardPeriod() {
  dashboardLoadingCommercial();
  byId("dashboard-period-label").textContent = "Consultando período comercial…";
  byId("dashboard-granularity").value = "AUTO";
  cancelDashboardSummary();
  void dashboardRequest("commercial", "dashboard-commercial", dashboard.period, showDashboardCommercial, {
    loading: true,
    error: description => {
      byId("dashboard-period-label").textContent = "Período comercial indisponível";
      for (const suffix of ["status", "conversion", "tiers", "client-metrics"]) dashboardReport("dashboard-" + suffix, description, "form-error");
    }
  });
  loadDashboardEvolution();
  dashboard.rankingDirty = true;
  if (dashboard.tab === "analysis") switchDashboardRanking();
}

function refreshDashboard() {
  if (state.route?.page !== "overview" || !state.session) return;
  clearTimeout(dashboard.timer);
  refreshDashboardPeriod();
  refreshDashboardCurrent();
  scheduleDashboard();
}

function refreshDashboardCurrent() {
  if (dashboard.tab === "production") void loadManufacturingProductivity();
  dashboard.alerts = { deadlines: null, admin: null };
  showAttentionPreview();
  void dashboardRequest("operations", "dashboard-operations", {}, showDashboardOperations, {
    error: description => {
      dashboardReport("dashboard-operational-alerts", description, "form-error");
      updateAttention("deadlines", false);
    }
  });
  byId("dashboard-operational-alerts").replaceChildren();
  void dashboardRequest("attention", "dashboard-attention", {}, showDashboardAttention, {
    error: () => updateAttention("admin", false)
  });
  if (dashboard.tab === "analysis" && byId("dashboard-events-details").open) loadDashboardEvents();
}

function scheduleDashboard() {
  dashboard.timer = setTimeout(() => {
    if (state.route?.page !== "overview" || document.hidden || window.urutauPwa?.isOffline()) return;
    refreshDashboardCurrent();
    scheduleDashboard();
  }, 60000);
}

function leaveDashboard() {
  clearTimeout(dashboard.timer);
  dashboard.requests.forEach(controller => controller.abort());
  dashboard.requests.clear();
  dashboard.series = null;
  dashboard.rankingDirty = true;
  dashboard.chartObserver?.disconnect();
  for (const busy of byId("page-overview").querySelectorAll("[aria-busy]")) busy.removeAttribute("aria-busy");
}

function showDashboardCommercial(report) {
  const { period, current, previous, changes } = report;
  byId("dashboard-period-label").textContent = dashboardPeriodText(period.current) + " · horário de Brasília";
  const comparison = element("details", "dashboard-disclosure dashboard-comparison");
  const toggle = element("summary", "", "Comparar períodos");
  toggle.append(icon("chevron-right"));
  const rows = element("ul", "dashboard-data-list dashboard-comparison-list");
  for (const [key, label] of dashboardKpis) {
    const variation = changes[key];
    const difference = variation.difference == null ? "—" : key === "conversion"
      ? numberFormat.format(variation.difference) + " p.p." : dashboardFormat(variation.difference, key);
    const row = element("li");
    row.append(element("strong", "", label), dashboardVariation(variation),
      element("small", "", "Atual " + dashboardFormat(current[key], key)
        + " · Anterior " + dashboardFormat(previous[key], key) + " · Diferença " + difference));
    rows.append(row);
  }
  const body = element("div", "dashboard-disclosure-body");
  body.append(element("p", "dashboard-note", "Anterior " + dashboardPeriodText(period.previous) + ". " + period.comparisonBasis), rows);
  comparison.append(toggle, body);
  byId("dashboard-commercial").replaceChildren(dashboardValue(dashboardFormat(current.amount, "amount"), changes.amount),
    dashboardMetricGrid(dashboardHeadlineKpis, current), comparison);
  byId("dashboard-client-metrics").replaceChildren(dashboardMetricGrid(dashboardKpis.slice(5, 7), current));
  showDashboardStatuses(report.conversion);
  showDashboardConversion(report.conversion);
  showDashboardTiers(report.tiers);
}

function dashboardVariation(variation) {
  const direction = { AUMENTO: "↑ ", REDUCAO: "↓ " }[variation.direction] ?? "";
  return element("span", "dashboard-kpi-change", variation.percent == null ? "Sem base percentual"
    : direction + dashboardPercent(variation.percent));
}

function dashboardValue(amount, variation) {
  const card = element("article", "dashboard-kpi-main");
  const eyebrow = link("Valor confirmado", "#pedidos", "dashboard-amount-link");
  eyebrow.prepend(icon("receipt"));
  const foot = element("div", "dashboard-amount-foot");
  foot.append(element("span", "", "Valor comercial dos pedidos"));
  if (variation) foot.append(dashboardVariation(variation));
  const value = element("strong", "");
  dashboardAmount(value, amount);
  card.append(eyebrow, value, foot);
  return card;
}

function dashboardMetricGrid(metrics, current) {
  const grid = element("div", "dashboard-kpis");
  for (const [key, label, symbol, route] of metrics) {
    const card = route ? link("", "#" + route, "dashboard-kpi dashboard-kpi-link") : element("div", "dashboard-kpi");
    const header = element("div", "dashboard-kpi-heading");
    header.append(icon(symbol), element("span", "", label));
    const value = element("strong", "");
    dashboardAmount(value, dashboardFormat(current[key], key));
    card.append(header, value);
    grid.append(card);
  }
  return grid;
}

function showDashboardStatuses(conversion) {
  const legend = element("ul", "dashboard-status-legend");
  const bar = element("div", "dashboard-status-bar");
  bar.setAttribute("aria-hidden", "true");
  let start = 0;
  const segments = [];
  for (const { status, count } of conversion.statuses) {
    const next = conversion.issued ? start + count / conversion.issued * 100 : 0;
    const color = "var(--commercial-status-" + status.toLowerCase() + ")";
    if (count > 0) segments.push(color + " " + start + "% " + next + "%");
    start = next;
    const item = element("li");
    const route = link("", "#pedidos?status=" + status, "button dashboard-status-control");
    route.append(orderStatusBadge(status), element("strong", "", numberFormat.format(count)));
    item.append(route);
    legend.append(item);
  }
  if (segments.length) bar.style.backgroundImage = "linear-gradient(to right," + segments.join(",") + ")";
  byId("dashboard-status").replaceChildren(bar, legend);
  if (conversion.issued === 0) byId("dashboard-status").append(dashboardDescription("Nenhum orçamento emitido no período."));
}

function dashboardDataList(items, className = "dashboard-stats") {
  const list = element("dl", className);
  for (const [name, value] of items) {
    const item = element("div");
    item.append(element("dt", "", name), element("dd", "", value));
    list.append(item);
  }
  return list;
}

function showDashboardConversion(data) {
  const body = byId("dashboard-conversion");
  body.replaceChildren(dashboardDataList([
    ["Orçamentos emitidos", data.issued], ["Aguardando confirmação", data.pending],
    ["Convertidos em pedidos", data.converted], ["Orçamentos cancelados", data.cancelled],
    ["Taxa de conversão", data.percent == null ? "Sem base no período" : dashboardPercent(data.percent)],
    ["Valor pendente", moneyFormat.format(data.pendingAmount)]
  ]));
  body.append(link("Ver orçamentos pendentes", "#meus-orcamentos?status=PENDENTE", "button secondary"));
}

function showDashboardTiers(tiers) {
  const list = element("ul", "dashboard-data-list");
  for (const tier of tiers) {
    const item = element("li", "dashboard-tier");
    const title = element("div", "dashboard-row-heading");
    title.append(element("strong", "", priceTierLabel(tier.code)), element("strong", "", tier.share == null ? "—" : dashboardPercent(tier.share)));
    const bar = document.createElement("progress");
    bar.max = 100;
    bar.value = tier.share ?? 0;
    bar.setAttribute("aria-label", "Participação no total de pedidos · " + priceTierLabel(tier.code));
    item.append(title, bar, element("small", "", numberFormat.format(tier.orders) + " pedidos · "
      + numberFormat.format(tier.units) + " iscas · " + moneyFormat.format(tier.amount)));
    list.append(item);
  }
  byId("dashboard-tiers").replaceChildren(list, element("p", "dashboard-note", "Participação por número de pedidos."));
}

function loadDashboardEvolution() {
  dashboard.series = null;
  dashboard.chartObserver?.disconnect();
  const granularity = byId("dashboard-granularity").value;
  void dashboardRequest("evolution", "dashboard-evolution", { ...dashboard.period, granularity }, data => {
    dashboard.series = data;
    const select = byId("dashboard-granularity");
    for (const option of select.options) option.disabled = option.value !== "AUTO" && !data.available.includes(option.value);
    let selected = data.points.findLastIndex(point => point.orders > 0);
    dashboard.index = selected === -1 ? data.points.length - 1 : selected;
    showDashboardGraph();
  });
}

function showDashboardGraph() {
  const series = dashboard.series;
  if (!series) return;
  const content = byId("dashboard-evolution");
  const visible = element("div", "dashboard-graph");
  const canvas = document.createElement("canvas");
  canvas.setAttribute("aria-hidden", "true");
  const navigation = element("div", "dashboard-graph-navigation");
  const previous = element("button", "button secondary", "Anterior");
  const next = element("button", "button secondary", "Próximo");
  previous.type = next.type = "button";
  const detail = element("div", "dashboard-chart-detail");
  detail.setAttribute("aria-live", "polite");
  const pickedDate = element("span", "");
  const pickedValue = element("strong", "");
  detail.append(pickedDate, pickedValue);
  const axisLabels = element("div", "dashboard-axis-labels");
  axisLabels.append(element("span", "", orderCalendar(series.points[0].from)),
    element("span", "", orderCalendar(series.points.at(-1).through)));
  let plot = { left: 0, width: 1 };
  const key = byId("dashboard-series-metric").value;
  const draw = () => {
    if (!canvas.clientWidth) return;
    plot = drawDashboardChart(canvas, series.points, key, dashboard.index);
    const point = series.points[dashboard.index];
    const date = point.from === point.through ? orderCalendar(point.from)
      : orderCalendar(point.from) + " a " + orderCalendar(point.through);
    pickedDate.textContent = date;
    const value = dashboardFormat(point[key], key);
    detail.classList.toggle("dashboard-chart-wide-value", key === "amount" && value.length > 15);
    dashboardAmount(pickedValue, value);
    previous.disabled = dashboard.index <= 0;
    next.disabled = dashboard.index >= series.points.length - 1;
  };
  const select = index => {
    dashboard.index = Math.max(0, Math.min(series.points.length - 1, index));
    draw();
  };
  const pointer = event => select(Math.round((event.clientX - canvas.getBoundingClientRect().left - plot.left) / plot.width * (series.points.length - 1)));
  canvas.addEventListener("pointermove", event => { if (event.pointerType === "mouse") pointer(event); });
  canvas.addEventListener("click", pointer);
  previous.addEventListener("click", () => select(dashboard.index - 1));
  next.addEventListener("click", () => select(dashboard.index + 1));
  navigation.append(previous, detail, next);
  visible.append(canvas, axisLabels, navigation);
  content.replaceChildren(visible);
  if (series.points.every(point => point.orders === 0)) content.append(dashboardDescription("Sem movimentação comercial no período."));
  const observer = new ResizeObserver(() => canvas.isConnected ? draw() : observer.disconnect());
  if (dashboard.chartObserver) dashboard.chartObserver.disconnect();
  dashboard.chartObserver = observer;
  observer.observe(canvas);
  draw();
}

function drawDashboardChart(canvas, points, key, index) {
  const width = canvas.clientWidth, height = canvas.clientHeight;
  const scale = Math.min(devicePixelRatio || 1, 2);
  canvas.width = width * scale;
  canvas.height = height * scale;
  const context = canvas.getContext("2d");
  context.scale(scale, scale);
  const narrow = width < 360;
  const left = narrow ? 40 : 48, top = 12, plotWidth = Math.max(width - left - 12, 1), plotHeight = Math.max(height - top - 12, 1);
  const values = points.map(point => Number(point[key]));
  const limit = key === "amount" ? Math.max(1, ...values) : Math.max(2, ...values);
  const xAt = i => left + (points.length === 1 ? plotWidth / 2 : i / (points.length - 1) * plotWidth);
  const yAt = value => top + plotHeight - value / limit * plotHeight;
  const compact = new Intl.NumberFormat("pt-BR", { notation: "compact", maximumFractionDigits: 1 });
  context.font = "11px system-ui";
  context.textAlign = "right";
  const intervals = narrow ? 2 : 4;
  const ticks = key === "amount"
    ? Array.from({ length: intervals + 1 }, (_, i) => limit / intervals * i)
    : [...new Set(Array.from({ length: intervals + 1 }, (_, i) => Math.round(limit / intervals * i)))];
  for (const value of ticks) {
    const y = yAt(value);
    context.strokeStyle = "#e9e9ed";
    context.beginPath(); context.moveTo(left, y); context.lineTo(left + plotWidth, y); context.stroke();
    context.fillStyle = "#61616c";
    context.fillText(compact.format(value), left - 7, y + 3, left - 8);
  }
  if (points.length > 1) {
    const area = context.createLinearGradient(0, top, 0, top + plotHeight);
    area.addColorStop(0, "#ffad735c");
    area.addColorStop(1, "#ffad730b");
    context.beginPath();
    values.forEach((value, i) => i === 0 ? context.moveTo(xAt(i), yAt(value)) : context.lineTo(xAt(i), yAt(value)));
    context.lineTo(xAt(points.length - 1), yAt(0)); context.lineTo(xAt(0), yAt(0));
    context.fillStyle = area; context.fill();
    context.beginPath();
    values.forEach((value, i) => i === 0 ? context.moveTo(xAt(i), yAt(value)) : context.lineTo(xAt(i), yAt(value)));
    context.strokeStyle = "#c6420d"; context.lineWidth = 2.5; context.stroke();
  }
  context.beginPath(); context.arc(xAt(index), yAt(values[index]), 5, 0, Math.PI * 2);
  context.fillStyle = "#b33808"; context.fill();
  return { left, width: plotWidth };
}

function dashboardButton(text, action) {
  const button = element("button", "button secondary", text);
  button.type = "button";
  button.addEventListener("click", action);
  return button;
}

function dashboardProductLabel(product) {
  return [product.name, product.weight == null ? null : product.weight + " g", product.color == null ? null : "Cor " + product.color]
    .filter(Boolean).join(" · ");
}

function loadDashboardRanking(name, page) {
  const products = name === "products";
  const filters = products ? { dimension: byId("dashboard-ranking-category").value, sort: byId("dashboard-product-sort").value }
    : { sort: byId("dashboard-customer-sort").value };
  void dashboardRequest(name, "dashboard-" + name, { ...dashboard.period, ...filters, page }, data => {
    const list = element("ol", "dashboard-data-list dashboard-ranking");
    for (const [index, row] of data.content.entries()) {
      const item = element("li");
      const top = element("div", "dashboard-row-heading");
      const title = element("strong", "", products ? dashboardProductLabel(row) : row.name);
      const value = element("span", "dashboard-rank-value");
      dashboardAmount(value, moneyFormat.format(row.amount));
      top.append(element("span", "dashboard-rank-number", numberFormat.format(page * 5 + index + 1)), title, value);
      item.append(top);
      item.append(element("small", "", products ? numberFormat.format(row.units) + " iscas"
        : numberFormat.format(row.orders) + " pedidos · " + numberFormat.format(row.units) + " iscas · "
          + orderDate(row.lastOrder) + (row.id == null ? " · Sem cadastro vinculado" : "")));
      if (products && row.productId != null) item.append(dashboardButton("Ver modelo", () => dashboardOpen("product", row.productId)));
      if (!products) item.append(row.id == null ? dashboardButton("Ver orçamento nº " + quoteNumber(row.quoteNumber),
        () => dashboardOpen("order", row.quoteNumber)) : dashboardButton("Ver histórico do cliente", () => dashboardOpen("customer-history", row.id)));
      list.append(item);
    }
    const body = byId("dashboard-" + name);
    body.replaceChildren(list);
    if (!data.content.length) body.append(dashboardDescription("Nenhum pedido confirmado neste período."));
    if (data.more || page > 0) {
      const pagination = element("div", "dashboard-links");
      if (page > 0) pagination.append(dashboardButton("Resultados anteriores", () => loadDashboardRanking(name, page - 1)));
      if (data.more) pagination.append(dashboardButton("Mais resultados", () => loadDashboardRanking(name, page + 1)));
      body.append(pagination);
    }
  });
}

function switchDashboardRanking() {
  const clients = byId("dashboard-ranking-category").value === "CLIENTES";
  byId("dashboard-customers").hidden = !clients;
  byId("dashboard-products").hidden = clients;
  byId("dashboard-customer-options").hidden = !clients;
  byId("dashboard-product-options").hidden = clients;
  dashboard.rankingDirty = false;
  loadDashboardRanking(clients ? "customers" : "products", 0);
}

function loadDashboardEvents() {
  void dashboardRequest("events", "dashboard-events", {}, showDashboardEvents);
}

function selectDashboardTab(tab, focus = false) {
  dashboard.tab = tab;
  for (const name of dashboardViews) {
    const selected = tab === name;
    const control = byId("dashboard-tab-" + name);
    control.setAttribute("aria-selected", String(selected));
    control.tabIndex = selected ? 0 : -1;
    byId("dashboard-view-" + name).hidden = !selected;
    if (selected && focus) control.focus();
  }
  byId("dashboard-filters").hidden = tab === "production";
  if (tab === "production") void loadManufacturingProductivity();
  if (tab === "analysis") {
    if (dashboard.rankingDirty) switchDashboardRanking();
    if (byId("dashboard-events-details").open && !dashboard.requests.has("events")) loadDashboardEvents();
  }
}

function dashboardOpen(kind, id) {
  if (Number.isSafeInteger(id) && id > 0) void openAssistantAction({ kind, target: String(id) });
}

function showDashboardOperations(data) {
  const queue = data.queue;
  const overdue = "#producao?prazo=ATRASADO";
  const cards = element("div", "dashboard-operations-grid");
  for (const [label, value, target] of [
    ["Em produção", queue.orders, "#pedidos?status=EM_PRODUCAO"], ["Iscas demandadas", queue.demandedUnits, "#fabricacao-consolidada"],
    ["Atrasados", queue.overdue, overdue], ["Vencem hoje", queue.dueToday, "#producao?prazo=VENCE_HOJE"],
    ["Prazo próximo", queue.upcoming, "#producao?prazo=PROXIMO"]
  ]) {
    const card = link("", target, "button dashboard-operational-link");
    card.append(element("strong", "", numberFormat.format(value)), element("span", "", label));
    cards.append(card);
  }
  const action = queue.first ? dashboardButton("Pedido nº " + quoteNumber(queue.first.orderNumber) + " · " + queue.first.clientName,
    () => dashboardOpen("production", queue.first.orderNumber)) : element("p", "dashboard-note", "Fila vazia");
  const priority = element("div", "dashboard-production-first");
  priority.append(element("strong", "", "Primeiro na fila FIFO"), action);
  if (data.topModel) priority.append(element("small", "", "Maior demanda ativa"), dashboardButton(
    data.topModel.name + " · " + numberFormat.format(data.topModel.units) + " iscas",
    () => dashboardOpen("product", data.topModel.productId)));
  byId("dashboard-operations").replaceChildren(cards, priority);
  const alerts = [
    ["Pedidos atrasados", "Prazo comercial vencido.", queue.overdue, overdue, "clock", true],
    ["Vencem hoje", "Prazo comercial para hoje.", queue.dueToday, "#producao?prazo=VENCE_HOJE", "clock", true],
    ["Prazo próximo", "Vencimento nos próximos dois dias.", queue.upcoming, "#producao?prazo=PROXIMO", "clock", false]
  ];
  showDashboardAlerts("dashboard-operational-alerts", alerts);
  updateAttention("deadlines", { count: alerts.filter(row => row[2] > 0).length, overdue: queue.overdue, today: queue.dueToday });
}

function showDashboardAttention(data) {
  const types = {
    PENDENTE: ["Orçamentos pendentes", "Aguardando confirmação comercial.", "#meus-orcamentos?status=PENDENTE", "receipt"],
    PRECOS: ["Preços a revisar", "Modelos ativos com valores indefinidos ou divergentes.", "#precos", "tag"],
    RASCUNHOS: ["Seus rascunhos ativos", "Orçamentos ainda em elaboração.", "#novo-orcamento?abrir=rascunhos", "edit"]
  };
  const alerts = data.filter(alert => Object.hasOwn(types, alert.type)).map(alert => {
    const [label, description, target, symbol] = types[alert.type];
    return [label, description, alert.count, target, symbol];
  });
  showDashboardAlerts("dashboard-attention", alerts);
  updateAttention("admin", { count: alerts.filter(row => row[2] > 0).length });
}

function updateAttention(section, result) {
  dashboard.alerts[section] = result;
  showAttentionPreview();
}

function showAttentionPreview() {
  const { deadlines, admin } = dashboard.alerts;
  const panel = byId("dashboard-attention-details");
  const count = (deadlines?.count ?? 0) + (admin?.count ?? 0);
  const highlight = deadlines?.overdue > 0 ? numberFormat.format(deadlines.overdue) + (deadlines.overdue === 1 ? " pedido atrasado" : " pedidos atrasados")
    : deadlines?.today > 0 ? numberFormat.format(deadlines.today) + (deadlines.today === 1 ? " pedido vence hoje" : " pedidos vencem hoje") : "";
  const unavailable = deadlines === false || admin === false;
  const pending = deadlines === null || admin === null;
  const empty = count === 0 && !unavailable && !pending;
  panel.dataset.urgent = String(Boolean(highlight));
  panel.dataset.empty = String(empty);
  panel.querySelector("summary").setAttribute("aria-disabled", String(empty));
  byId("dashboard-attention-preview").textContent = highlight
    ? highlight + (count > 1 ? " · " + (count - 1) + (count === 2 ? " outro aviso" : " outros avisos") : "")
    : count ? count + (count === 1 ? " aviso para revisar" : " avisos para revisar")
      : pending ? "Consultando avisos…" : unavailable ? "Consulta de avisos indisponível" : "Nenhum aviso no momento";
  if (empty) panel.open = false;
}

function showDashboardAlerts(id, items) {
  const list = element("ul", "dashboard-data-list dashboard-alerts");
  for (const [label, description, value, target, symbol, urgent] of items) {
    if (!value) continue;
    const row = element("li");
    const button = link("", target, "button dashboard-alert");
    if (urgent) button.classList.add("dashboard-alert-urgent");
    const text = element("span", "dashboard-alert-text");
    text.append(element("strong", "", label), element("small", "", description));
    button.append(icon(symbol), text, element("strong", "dashboard-alert-count", numberFormat.format(value)));
    row.append(button);
    list.append(row);
  }
  const content = byId(id);
  content.replaceChildren(...(list.children.length ? [list] : []));
}

function showDashboardEvents(events) {
  const labels = {
    ORCAMENTO: "Orçamento emitido", CONFIRMACAO: "Pedido confirmado", ENTREGA: "Pedido entregue",
    CANCELAMENTO: "Cancelamento registrado", CLIENTE: "Cliente cadastrado",
    PRODUCT_CREATE: "Modelo cadastrado", PRICE_UPDATE: "Preço atualizado"
  };
  const list = element("ul", "dashboard-data-list dashboard-event-list");
  for (const event of events) {
    const row = element("li");
    const label = event.type === "ORCAMENTO" ? event.label + " · Nº " + quoteNumber(event.reference) : event.label;
    row.append(element("strong", "", labels[event.type]), element("span", "", label),
      element("small", "", orderDate(event.at) + (event.admin ? " · " + event.admin : "")));
    const id = Number(event.reference);
    const kind = event.type === "CLIENTE" ? "customer" : event.type === "PRODUCT_CREATE" ? "product" : "order";
    row.append(event.type === "PRICE_UPDATE" ? link("Ver tabela de preços", "#precos", "button secondary")
      : Number.isSafeInteger(id) && id > 0 ? dashboardButton("Abrir registro", () => dashboardOpen(kind, id))
      : link("Ver catálogo", "#catalogo", "button secondary"));
    list.append(row);
  }
  byId("dashboard-events").replaceChildren(events.length ? list : dashboardDescription("Nenhuma movimentação registrada."));
}

function showDashboardSummary(data) {
  const body = byId("dashboard-summary");
  body.replaceChildren(element("p", "dashboard-note", dashboardPeriodText(data.period.current)));
  for (const [title, lines] of [
    ["Comercial", data.commercial], ["Produção atual", data.production], ["Pontos de atenção", data.attention], ["Ações sugeridas", data.actions]
  ]) {
    if (lines.length === 0) continue;
    const list = element("ul", "dashboard-insights");
    list.append(...lines.map(line => element("li", "", line)));
    body.append(element("h3", "", title), list);
  }
}

function bindDashboard() {
  byId("dashboard-attention-details").querySelector("summary").addEventListener("click", event => {
    if (event.currentTarget.getAttribute("aria-disabled") === "true") event.preventDefault();
  });
  for (const [index, tab] of dashboardViews.entries()) {
    const control = byId("dashboard-tab-" + tab);
    control.addEventListener("click", () => selectDashboardTab(tab));
    control.addEventListener("keydown", event => {
      const target = {
        ArrowLeft: (index + dashboardViews.length - 1) % dashboardViews.length,
        ArrowRight: (index + 1) % dashboardViews.length,
        Home: 0, End: dashboardViews.length - 1
      }[event.key];
      if (target === undefined) return;
      event.preventDefault();
      selectDashboardTab(dashboardViews[target], true);
    });
  }
  const select = byId("dashboard-preset");
  select.addEventListener("change", () => {
    const custom = select.value === "PERSONALIZADO";
    byId("dashboard-custom").hidden = !custom;
    byId("dashboard-from").required = custom;
    byId("dashboard-through").required = custom;
    formFeedback("dashboard-filter-error", "");
    if (custom) return;
    dashboard.period = { preset: select.value };
    refreshDashboardPeriod();
  });
  byId("dashboard-filters").addEventListener("submit", event => {
    event.preventDefault();
    if (select.value !== "PERSONALIZADO") return;
    const from = byId("dashboard-from").value, through = byId("dashboard-through").value;
    const today = new Intl.DateTimeFormat("en-CA", { year: "numeric", month: "2-digit", day: "2-digit", timeZone: "America/Sao_Paulo" })
      .formatToParts(new Date());
    const part = type => today.find(value => value.type === type).value;
    if (!from || !through || from > through || through > [part("year"), part("month"), part("day")].join("-")) {
      formFeedback("dashboard-filter-error", "Informe duas datas válidas, com término até hoje.");
      return;
    }
    formFeedback("dashboard-filter-error", "");
    dashboard.period = { preset: select.value, from, through };
    refreshDashboardPeriod();
  });
  byId("dashboard-refresh").addEventListener("click", refreshDashboard);
  byId("dashboard-granularity").addEventListener("change", loadDashboardEvolution);
  byId("dashboard-series-metric").addEventListener("change", showDashboardGraph);
  byId("dashboard-ranking-category").addEventListener("change", switchDashboardRanking);
  byId("dashboard-product-sort").addEventListener("change", () => loadDashboardRanking("products", 0));
  byId("dashboard-customer-sort").addEventListener("change", () => loadDashboardRanking("customers", 0));
  byId("dashboard-events-details").addEventListener("toggle", event => {
    if (event.currentTarget.open && dashboard.tab === "analysis" && state.route?.page === "overview") loadDashboardEvents();
  });
  byId("dashboard-summary-button").addEventListener("click", async event => {
    const button = event.currentTarget;
    button.disabled = true;
    await dashboardRequest("summary", "dashboard-summary", dashboard.period, showDashboardSummary);
    button.disabled = dashboard.requests.has("summary");
  });
  addEventListener("urutau:offline", () => {
    if (state.route?.page !== "overview") return;
    leaveDashboard();
    cancelDashboardSummary();
    byId("dashboard-period-label").textContent = "Indicadores indisponíveis sem conexão";
    dashboard.alerts = { deadlines: false, admin: false };
    showAttentionPreview();
    for (const suffix of ["commercial", "status", "conversion", "tiers", "evolution", "products", "customers",
      "operations", "operational-alerts", "attention", "events", "client-metrics"]) dashboardReport("dashboard-" + suffix, "Sem conexão para consultar os dados.");
  });
  document.addEventListener("visibilitychange", () => {
    if (!document.hidden && state.route?.page === "overview" && state.session && !window.urutauPwa?.isOffline()) {
      clearTimeout(dashboard.timer);
      refreshDashboardCurrent();
      scheduleDashboard();
    }
  });
}
