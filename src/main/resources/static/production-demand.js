"use strict";

const demandUi = { latest: null, traceRequest: null, trace: null, page: 0, filters: null };
const demandBatchLabel = batch => batch.model + " · " + batch.combination.weight + " g · Cor " + batch.combination.color;
const demandBatchKey = batch => [batch.combination.variantId, batch.combination.weight, batch.combination.color].join(":");

function selectProductionView(consolidated, history) {
  if ((consolidated || history) && !byId("production-fifo").hidden) leaveProduction();
  if (!consolidated) leaveDemand();
  if (!history) manufacturingUi.historyRequest?.abort();
  byId("production-fifo").hidden = consolidated || history;
  byId("production-demand").hidden = !consolidated;
  byId("manufacturing-history").hidden = !history;
  byId("production-refresh").textContent = history ? "Atualizar histórico" : consolidated ? "Atualizar fabricação" : "Atualizar fila";
  byId("production-fifo-link").setAttribute("aria-current", consolidated || history ? "false" : "page");
  byId("production-demand-link").setAttribute("aria-current", consolidated ? "page" : "false");
  byId("manufacturing-history-link").setAttribute("aria-current", history ? "page" : "false");
  if (consolidated) void loadDemandModels();
}

async function loadDemandModels() {
  await loadCatalog();
  if (!state.route?.consolidated) return;
  const picker = byId("demand-model");
  setOptions(picker, (state.catalog ?? []).map(model => [model.id, model.name]), "Todos", picker.value);
}

function currentDemandFilters() {
  const filters = new URLSearchParams();
  for (const [name, raw] of new FormData(byId("demand-filters"))) {
    const value = raw.trim();
    if (value) filters.set(name, value);
  }
  return filters;
}

async function refreshDemand(page = 0, quiet = false) {
  if (!state.route?.consolidated || quiet && demandUi.latest) return;
  demandUi.latest?.abort();
  const controller = new AbortController();
  demandUi.latest = controller;
  const filters = quiet && demandUi.filters ? new URLSearchParams(demandUi.filters) : currentDemandFilters();
  filters.set("page", page);
  byId("demand-models").setAttribute("aria-busy", "true");
  if (!quiet) formFeedback("demand-feedback", "Consultando fabricação…");
  try {
    const [result, balances, output] = await Promise.all([
      api("/api/production/consolidated?" + filters, { signal: controller.signal }),
      api("/api/manufacturing/balances", { signal: controller.signal }).catch(() => []),
      api("/api/manufacturing/productivity", { signal: controller.signal }).catch(() => null)
    ]);
    if (demandUi.latest !== controller) return;
    if (page > 0 && page >= result.pages) return await refreshDemand(Math.max(0, result.pages - 1));
    demandUi.page = page;
    demandUi.filters = filters;
    updateManufacturingBalances(balances);
    if (output) showManufacturingTotals(output);
    else byId("manufacturing-totals").textContent = "Indicadores de fabricação indisponíveis.";
    renderDemand(result);
    if (demandUi.trace) void loadDemandTrace(demandUi.trace.page);
  } catch (error) {
    if (demandUi.latest !== controller) return;
    demandUnavailable(error.message);
  } finally {
    if (demandUi.latest === controller) {
      demandUi.latest = null;
      byId("demand-models").removeAttribute("aria-busy");
    }
  }
}

function demandUnavailable(message) {
  for (const id of ["demand-metrics", "demand-models", "demand-scope", "demand-checked", "manufacturing-totals"]) byId(id).replaceChildren();
  byId("demand-pages").hidden = true;
  formFeedback("demand-feedback", "Não foi possível atualizar a fabricação. " + message);
  if (demandUi.trace) {
    demandUi.traceRequest?.abort();
    demandUi.traceRequest = null;
    byId("demand-orders").textContent = "Atualize a fabricação antes de consultar os pedidos.";
  }
}

function renderDemand(result) {
  const m = result.metrics;
  byId("demand-scope").textContent = result.filtered
    ? "Resultado filtrado · Fila completa: " + numberFormat.format(result.queueOrders) + " pedidos · " + unitLabel(result.queueUnits)
    : "Demanda de toda a fila ativa";
  const metrics = [
    ["Pedidos ativos", numberFormat.format(m.orders)], ["Iscas demandadas", numberFormat.format(m.units)],
    ["Modelos", numberFormat.format(m.models)], ["Combinações", numberFormat.format(m.combinations)],
    ["Modelo com maior demanda", m.topModel ? m.topModel.name + " · " + unitLabel(m.topModel.units) : "—"],
    ["Combinação com maior demanda", m.topCombination ? demandBatchLabel(m.topCombination) + " · " + unitLabel(m.topCombination.units) : "—"]
  ];
  byId("demand-metrics").replaceChildren(...metrics.map(([label, value]) => {
    const tile = element("div", "panel panel-body");
    tile.append(element("dt", "", label), element("dd", "", value));
    return tile;
  }));
  const host = byId("demand-models");
  const expanded = new Set([...host.querySelectorAll("details[open]")].map(card => card.dataset.product));
  const focused = document.activeElement?.closest("[data-batch],[data-product]")?.dataset;
  host.replaceChildren(...result.content.map(model => demandModel(model, expanded)));
  if (focused) {
    const target = [...host.querySelectorAll("[data-batch],[data-product]")].find(node =>
      focused.batch ? node.dataset.batch === focused.batch : node.dataset.product === focused.product);
    (target?.matches("details") ? target.querySelector("summary") : target)?.focus({ preventScroll: true });
  }
  demandPagination(byId("demand-pages"), result, refreshDemand);
  formFeedback("demand-feedback", result.content.length ? "" :
    result.filtered ? "Nenhuma combinação corresponde aos filtros." : "A fila está vazia.");
  byId("demand-checked").textContent = "Atualizada em " + orderDate(result.checkedAt);
}

function demandModel(model, expanded) {
  const card = element("details", "panel panel-body demand-model");
  card.dataset.product = model.productId;
  card.open = expanded.has(String(model.productId));
  const title = element("summary");
  title.append(element("span", "", model.name), element("strong", "", unitLabel(model.units)));
  const batches = element("ul", "demand-batches");
  const grouped = ["MODELO", "GRAMATURA"].includes(demandUi.filters.get("sort"));
  let grams = null;
  for (const batch of model.batches) {
    if (grouped && grams !== batch.combination.weight) {
      grams = batch.combination.weight;
      const subtotal = model.weights.find(item => item.weight === grams);
      batches.append(element("li", "demand-weight", grams + " g · " + unitLabel(subtotal.units)));
    }
    const row = element("li");
    row.className = "manufacturing-batch";
    const label = "Cor " + batch.combination.color;
    const fullLabel = batch.combination.weight + " g · " + label;
    const heading = element("div");
    heading.append(element("strong", "", grouped ? label : fullLabel), element("span", "", unitLabel(batch.units)));
    if (!batch.available) heading.append(element("small", "manufacturing-inactive", "Combinação desativada no catálogo"));
    const button = element("button", "button secondary", "Ver pedidos");
    button.type = "button";
    button.dataset.batch = demandBatchKey(batch);
    button.setAttribute("aria-label", "Ver pedidos de " + model.name + " · " + fullLabel);
    button.addEventListener("click", () => openDemandTrace(batch));
    const { detail, actions } = manufacturingBatch(batch);
    actions.append(button);
    row.append(heading, detail, actions);
    batches.append(row);
  }
  card.append(title);
  if (model.historicalNames.length > 1) card.append(element("p", "order-meta", "Nomes nos pedidos: " + model.historicalNames.join(" · ")));
  card.append(batches);
  return card;
}

function demandPagination(host, result, onPage) {
  host.hidden = result.pages <= 1;
  const previous = action("Página anterior", "chevron-left", () => void onPage(result.page - 1));
  const next = action("Próxima página", "chevron-right", () => void onPage(result.page + 1));
  previous.disabled = result.page === 0;
  next.disabled = result.page + 1 >= result.pages;
  host.replaceChildren(previous, element("span", "", "Página " + (result.page + 1) + " de " + result.pages), next);
}

function openDemandTrace(batch) {
  demandUi.trace = { batch, page: 0, filters: new URLSearchParams(demandUi.filters) };
  byId("demand-title").textContent = demandBatchLabel(batch);
  byId("demand-orders").textContent = "Consultando pedidos…";
  byId("demand-dialog").showModal();
  void loadDemandTrace(0);
}

async function loadDemandTrace(page) {
  const trace = demandUi.trace;
  if (!trace) return;
  demandUi.traceRequest?.abort();
  const controller = new AbortController();
  demandUi.traceRequest = controller;
  const key = trace.batch.combination;
  const params = new URLSearchParams(trace.filters);
  for (const [field, value] of Object.entries({ variant: key.variantId, grams: key.weight, code: key.color, page })) params.set(field, value);
  try {
    const result = await api("/api/production/consolidated/orders?" + params, { signal: controller.signal });
    if (demandUi.traceRequest !== controller) return;
    if (page > 0 && page >= result.pages) return await loadDemandTrace(Math.max(0, result.pages - 1));
    trace.page = page;
    const list = element("ul", "demand-batches");
    for (const order of result.content) {
      const row = element("li");
      const data = element("div");
      data.append(element("strong", "", "Pedido nº " + quoteNumber(order.orderNumber) + " · " + order.clientName),
        element("span", "", unitLabel(order.units) + " · " + order.position + "º na fila"),
        element("small", "", "Confirmado em " + orderDate(order.confirmedAt)),
        element("small", "", productionDeadline[order.deadline] + (order.expectedOn ? " · " + orderCalendar(order.expectedOn) : "")));
      const open = element("button", "button secondary", "Abrir pedido");
      open.type = "button";
      open.addEventListener("click", async () => {
        byId("demand-dialog").close();
        history.pushState(null, "", "#pedidos");
        await navigate();
        await openCommercialOrder(order.quoteNumber, "detail");
      });
      row.append(data, open);
      list.append(row);
    }
    const pager = element("div", "pagination");
    demandPagination(pager, result, loadDemandTrace);
    byId("demand-orders").replaceChildren(element("p", "production-demand",
      unitLabel(result.batch.units) + " · " + numberFormat.format(result.orders) + (result.orders === 1 ? " pedido relacionado" : " pedidos relacionados")), list, pager);
  } catch (error) {
    if (demandUi.traceRequest === controller) byId("demand-orders").textContent = error.message;
  } finally {
    if (demandUi.traceRequest === controller) demandUi.traceRequest = null;
  }
}

function leaveDemand() {
  demandUi.latest?.abort();
  demandUi.latest = null;
  demandUi.traceRequest?.abort();
  demandUi.traceRequest = null;
  if (byId("demand-dialog").open) byId("demand-dialog").close();
}

function bindDemand() {
  addEventListener("urutau:offline", () => {
    if (!state.route?.consolidated) return;
    demandUi.latest?.abort();
    demandUi.latest = null;
    byId("demand-models").removeAttribute("aria-busy");
    demandUnavailable("Você está sem conexão.");
  });
  addEventListener("urutau:online", () => {
    if (state.route?.consolidated) void refreshDemand(demandUi.page);
  });
  const dialog = byId("demand-dialog");
  byId("demand-filters").addEventListener("submit", event => {
    event.preventDefault();
    void refreshDemand(0);
  });
  dialog.addEventListener("close", () => {
    const trace = demandUi.trace;
    demandUi.traceRequest?.abort();
    demandUi.traceRequest = null;
    demandUi.trace = null;
    if (trace && state.route?.consolidated) {
      const key = demandBatchKey(trace.batch);
      const button = [...byId("demand-models").querySelectorAll("[data-batch]")].find(node => node.dataset.batch === key);
      (button ?? byId("production-demand-link")).focus({ preventScroll: true });
    }
  });
  byId("demand-close").addEventListener("click", () => dialog.close());
}
