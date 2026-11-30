"use strict";

const manufacturingUi = { balances: new Map(), page: 0, historyRequest: null, reportRequest: null, editor: null };
const manufacturingLabel = row => row.model + " · " + row.weight + " g · Cor " + row.color;
const manufacturingDialog = () => byId("manufacturing-dialog");
const amountLabel = amount => numberFormat.format(amount);

function manufacturingButton(label, callback) {
  const button = element("button", "button secondary", label);
  button.type = "button";
  button.addEventListener("click", callback);
  return button;
}

function updateManufacturingBalances(rows) {
  manufacturingUi.balances = new Map(rows.map(row => [row.variant.id, row]));
}

function manufacturingBatch(batch) {
  const row = manufacturingUi.balances.get(batch.combination.variantId);
  const detail = element("div", "manufacturing-balance");
  const actions = element("div", "manufacturing-actions");
  if (row) {
    const counts = [
      ["Fabricadas no histórico", row.recorded], ["Disponíveis", row.available]
    ];
    if (row.held) counts.push(["Em reconciliação", row.held]);
    detail.append(orderFacts(counts.map(([label, value]) => [label, amountLabel(value)])));
    if (row.provisionalPercent != null) detail.append(element("small", "order-meta",
      amountLabel(row.provisionalPercent) + "% de progresso provisório da variante na fila completa"));
    if (row.held) detail.append(element("small", "manufacturing-warning", row.potentialExcess
      ? "Possível excedente de " + unitLabel(row.potentialExcess) + " após saída de pedidos. Registro em espera."
      : "Destino das unidades em revisão após saída de pedidos. Registro em espera."));
    const register = manufacturingButton("Registrar fabricação", () => openManufacturingEditor(row.variant));
    register.className = "button primary";
    register.disabled = row.eligible == null || row.eligible === 0;
    actions.append(register);
  } else {
    detail.append(element("small", "order-meta", "Saldo de fabricação indisponível."));
  }
  actions.append(manufacturingButton("Consultar histórico", () => {
    const filters = byId("manufacturing-history-filters");
    filters.elements.variant.value = batch.combination.variantId;
    filters.elements.period.value = "MES";
    manufacturingUi.page = 0;
    const scope = byId("manufacturing-history-scope");
    scope.textContent = "Histórico de " + demandBatchLabel(batch);
    scope.hidden = false;
    location.hash = "historico-fabricacao";
  }));
  return { detail, actions };
}

function showManufacturingTotals(data) {
  const host = byId("manufacturing-totals");
  const rollup = data.current;
  host.replaceChildren(element("h3", "", "Fabricação de toda a fila"), orderFacts([
    ["Fabricadas no histórico", amountLabel(rollup.recorded)], ["Disponíveis", amountLabel(rollup.available)],
    ["Em reconciliação", amountLabel(rollup.held)], ["Produção hoje", amountLabel(data.today)],
    ["Produção nesta semana", amountLabel(data.week)]
  ]), element("p", "order-meta", rollup.provisionalPercent == null
    ? "Progresso provisório indisponível para esta situação da fila."
    : amountLabel(rollup.provisionalPercent) + "% de progresso provisório consolidado. O atendimento por pedido depende de distribuição."));
}

function manufacturingFilters(form) {
  const query = new URLSearchParams();
  for (const [name, value] of new FormData(form)) {
    if (value.trim() && (!["from", "through"].includes(name) || form.elements.period.value === "PERSONALIZADO")) query.set(name, value.trim());
  }
  return query;
}

async function loadManufacturingHistory(page = 0) {
  if (!state.route?.manufacturingHistory) return;
  manufacturingUi.historyRequest?.abort();
  const controller = new AbortController();
  manufacturingUi.historyRequest = controller;
  const host = byId("manufacturing-history-list");
  const pager = byId("manufacturing-history-pages");
  pager.hidden = true;
  host.replaceChildren(element("p", "order-meta", "Consultando histórico…"));
  const picker = byId("manufacturing-model");
  void loadCatalog().then(() => {
    if (!controller.signal.aborted) setOptions(picker, (state.catalog ?? []).map(row => [row.id, row.name]), "Todos", picker.value);
  });
  const filters = manufacturingFilters(byId("manufacturing-history-filters"));
  filters.set("page", page);
  try {
    const result = await api("/api/manufacturing/history?" + filters, { signal: controller.signal });
    if (controller.signal.aborted) return;
    manufacturingUi.page = page;
    if (!result.content.length) {
      host.replaceChildren(element("p", "order-meta", "Nenhum lançamento corresponde aos filtros."));
      return;
    }
    const list = element("ul", "orders-list manufacturing-history-list");
    for (const row of result.content) {
      const card = element("li", "panel panel-body");
      const status = row.status === "CORRECAO" ? "Correção" : row.status === "ESTORNADO" ? "Estornado"
        : row.status === "CORRIGIDO" ? "Corrigido" : "Registrado";
      const details = [
        ["Situação", status], ["Quantidade", row.status === "CORRECAO" ? row.previous + " → " + row.quantity + " (" + row.difference + ")" : unitLabel(row.quantity)],
        ["Administrador", row.actor], ["Origem", row.origin === "MANUAL" ? "Manual" : "URUTAU AI"]
      ];
      card.append(element("strong", "", manufacturingLabel(row.variant)), element("p", "order-meta", orderDate(row.at)), orderFacts(details));
      if (row.observation) card.append(element("p", "order-meta", row.observation));
      card.append(manufacturingButton("Ver lote e correções", () => void openManufacturingCorrection(row.lot)));
      list.append(card);
    }
    host.replaceChildren(list);
    if (result.more || page > 0) {
      const previous = manufacturingButton("Página anterior", () => void loadManufacturingHistory(page - 1));
      previous.disabled = page === 0;
      const next = manufacturingButton("Próxima página", () => void loadManufacturingHistory(page + 1));
      next.disabled = !result.more;
      pager.hidden = false;
      pager.replaceChildren(previous, element("span", "", "Página " + (page + 1)), next);
    }
  } catch (error) {
    if (!controller.signal.aborted) host.replaceChildren(element("p", "manufacturing-warning", error.message));
  }
}

function attemptKey() {
  return "urutau-fabricacao-pendente:" + state.session?.username;
}

function readManufacturingAttempt() {
  try { return sessionStorage.getItem(attemptKey()); } catch { return null; }
}

function storeManufacturingAttempt(id) {
  try {
    if (id) sessionStorage.setItem(attemptKey(), id);
    else sessionStorage.removeItem(attemptKey());
  } catch { /* A tentativa ativa continua na memória da página. */ }
}

function openManufacturingEditor(variant, lot = null) {
  if (window.urutauPwa?.isOffline()) return toast("Conecte-se antes de registrar fabricação.");
  const unresolved = readManufacturingAttempt();
  manufacturingUi.editor = { variant, lot, id: unresolved || generateRequestId(), unresolved: Boolean(unresolved), request: null, busy: false, ready: null };
  byId("manufacturing-dialog-title").textContent = lot ? "Lote e correções" : "Registrar fabricação";
  byId("manufacturing-combination").textContent = manufacturingLabel(variant);
  byId("manufacturing-quantity-label").textContent = lot ? "Quantidade correta do lote" : "Quantidade neste lote";
  byId("manufacturing-observation-label").textContent = lot ? "Justificativa da correção" : "Observação opcional";
  const quantity = byId("manufacturing-quantity");
  quantity.min = lot ? "0" : "1";
  quantity.value = lot ? lot.effectiveQuantity : "";
  byId("manufacturing-observation").value = "";
  byId("manufacturing-observation").required = Boolean(lot);
  byId("manufacturing-quick").hidden = Boolean(lot);
  byId("manufacturing-review").replaceChildren();
  byId("manufacturing-lot-events").replaceChildren();
  formFeedback("manufacturing-feedback", unresolved ? "Há uma tentativa sem confirmação local. Consulte o resultado antes de prosseguir." : "");
  syncManufacturingForm();
  if (!manufacturingDialog().open) manufacturingDialog().showModal();
}

async function openManufacturingCorrection(id) {
  try {
    const rows = await api("/api/manufacturing/lots/" + encodeURIComponent(id));
    if (!state.route?.manufacturingHistory) return;
    const original = rows[0];
    openManufacturingEditor(original.variant, original);
    const history = element("details", "order-audit");
    history.append(element("summary", "", "Lançamento original e correções (" + rows.length + ")"));
    const list = element("ul");
    for (const row of rows) {
      const text = row.id === original.id ? "Original: " + unitLabel(row.quantity)
        : "Correção: " + row.previous + " → " + row.quantity + " · " + row.observation;
      list.append(element("li", "", text + " · " + orderDate(row.at) + " · " + row.actor + " · " + row.origin));
    }
    history.append(list);
    byId("manufacturing-lot-events").append(history);
  } catch (error) { toast(error.message); }
}

function syncManufacturingForm() {
  const editor = manufacturingUi.editor;
  if (!editor) return;
  const locked = editor.busy || editor.unresolved;
  byId("manufacturing-quantity").disabled = locked;
  byId("manufacturing-observation").disabled = locked;
  for (const button of byId("manufacturing-quick").querySelectorAll("button")) button.disabled = locked;
  byId("manufacturing-confirm").disabled = editor.busy || !editor.ready || editor.unresolved;
  byId("manufacturing-check").hidden = !editor.unresolved;
  byId("manufacturing-check").disabled = editor.busy;
  byId("manufacturing-close").disabled = editor.busy;
  byId("manufacturing-cancel").disabled = editor.busy;
}

async function reviewManufacturing() {
  const editor = manufacturingUi.editor;
  if (!editor || editor.busy || editor.unresolved) return;
  editor.request?.abort();
  editor.ready = null;
  syncManufacturingForm();
  const quantity = byId("manufacturing-quantity");
  const observation = byId("manufacturing-observation").value.trim();
  const review = byId("manufacturing-review");
  review.replaceChildren();
  formFeedback("manufacturing-feedback", "");
  if (!quantity.value || !quantity.validity.valid || !Number.isSafeInteger(quantity.valueAsNumber) || editor.lot && !observation) return;
  const amount = quantity.valueAsNumber;
  const body = editor.lot ? { requestId: editor.id, lot: editor.lot.lot, revision: editor.lot.revision, quantity: amount, reason: observation }
    : [{ variant: editor.variant.id, quantity: amount, observation }];
  const controller = new AbortController();
  editor.request = controller;
  review.append(element("p", "order-meta", "Calculando a prévia…"));
  try {
    const response = await api(editor.lot ? "/api/manufacturing/corrections/preview" : "/api/manufacturing/preview",
      { method: "POST", body, signal: controller.signal });
    if (controller.signal.aborted || editor !== manufacturingUi.editor) return;
    if (editor.lot) {
      review.replaceChildren(orderFacts([["Quantidade anterior", response.previous], ["Quantidade corrigida", response.quantity], ["Diferença", response.difference]]));
      if (response.held) review.append(element("p", "manufacturing-warning", "O lote continua fora da disponibilidade."));
      editor.ready = body;
    } else {
      const row = response[0];
      review.replaceChildren(orderFacts([["Anteriores", row.recorded], ["Novo lote", row.quantity], ["Total após registro", row.projected]]));
      if (row.warning) review.append(element("p", "manufacturing-warning", row.warning));
      else editor.ready = { requestId: editor.id, items: body, expected: response };
    }
  } catch (error) {
    if (!controller.signal.aborted) review.replaceChildren(element("p", "manufacturing-warning", error.message));
  } finally {
    if (!controller.signal.aborted) syncManufacturingForm();
  }
}

async function submitManufacturing(event) {
  event.preventDefault();
  const editor = manufacturingUi.editor;
  if (!editor?.ready || editor.busy || editor.unresolved) return;
  editor.busy = true;
  storeManufacturingAttempt(editor.id);
  syncManufacturingForm();
  formFeedback("manufacturing-feedback", "Confirmando no servidor…");
  try {
    await api(editor.lot ? "/api/manufacturing/corrections" : "/api/manufacturing/lots", { method: "POST", body: editor.ready });
    finishManufacturing(editor.lot ? "Correção registrada." : "Fabricação registrada.");
  } catch (error) {
    editor.busy = false;
    editor.unresolved = error.status == null || error.status === 0 || error.status >= 500;
    if (!editor.unresolved) {
      storeManufacturingAttempt(null);
      editor.ready = null;
      byId("manufacturing-review").replaceChildren();
    }
    formFeedback("manufacturing-feedback", editor.unresolved
      ? "A tentativa está sem confirmação. Consulte o resultado antes de repetir." : error.message + " Gere uma nova prévia ao editar os campos.");
    syncManufacturingForm();
  }
}

async function checkManufacturingAttempt() {
  const editor = manufacturingUi.editor;
  if (!editor?.unresolved || editor.busy) return;
  editor.busy = true;
  syncManufacturingForm();
  try {
    await api("/api/manufacturing/attempts/" + encodeURIComponent(editor.id));
    finishManufacturing("Tentativa localizada e confirmada.");
  } catch (error) {
    editor.busy = false;
    if (error.status === 404) {
      editor.unresolved = false;
      formFeedback("manufacturing-feedback", "Ainda não há confirmação. Se repetir, a tentativa manterá o mesmo identificador.");
    } else formFeedback("manufacturing-feedback", "Ainda não foi possível consultar a tentativa. " + error.message);
    syncManufacturingForm();
  }
}

function finishManufacturing(message) {
  storeManufacturingAttempt(null);
  manufacturingDialog().close();
  toast(message);
  void refreshProduction();
  if (state.route?.page === "overview") void loadManufacturingProductivity();
}

async function loadManufacturingProductivity() {
  if (state.route?.page !== "overview" || dashboard.tab !== "production") return;
  manufacturingUi.reportRequest?.abort();
  const controller = new AbortController();
  manufacturingUi.reportRequest = controller;
  const host = byId("productivity-content");
  host.replaceChildren(element("p", "order-meta", "Consultando produtividade…"));
  const filters = manufacturingFilters(byId("productivity-filters"));
  try {
    const data = await api("/api/manufacturing/productivity?" + filters, { signal: controller.signal });
    if (controller.signal.aborted) return;
    const range = orderCalendar(data.from) + " a " + orderCalendar(data.through);
    host.replaceChildren(orderFacts([
      ["Fabricadas hoje", amountLabel(data.today)], ["Nesta semana", amountLabel(data.week)],
      ["Neste mês", amountLabel(data.month)], ["Total do período", amountLabel(data.selected)], ["Média diária do período", amountLabel(data.dailyAverage)],
      ["Progresso provisório atual", data.current.provisionalPercent == null ? "Indisponível" : data.current.provisionalPercent + "%"]
    ]), element("p", "order-meta", range + " · Produção registrada, com correções aplicadas."));
    if (!data.selected) {
      host.append(element("p", "order-meta", "Nenhum lote efetivo no período."));
      return;
    }
    const list = element("ul", "manufacturing-productivity");
    const high = Math.max(1, ...data.models.map(model => model.units));
    for (const model of data.models) {
      const bar = document.createElement("progress");
      bar.max = high;
      bar.value = model.units;
      bar.setAttribute("aria-label", model.name);
      const item = element("li");
      item.append(element("span", "", model.name + " · " + unitLabel(model.units)), bar);
      list.append(item);
    }
    const days = element("details", "order-audit");
    days.append(element("summary", "", "Histórico diário"));
    const daily = element("ul", "manufacturing-productivity");
    const peak = Math.max(1, ...data.daily.map(row => row.units));
    for (const row of data.daily) {
      const item = element("li");
      const label = orderCalendar(row.date);
      const bar = document.createElement("progress");
      bar.max = peak;
      bar.value = row.units;
      bar.setAttribute("aria-label", label);
      item.append(element("span", "", label + " · " + unitLabel(row.units)), bar);
      daily.append(item);
    }
    days.append(daily);
    host.append(list, days);
  } catch (error) {
    if (!controller.signal.aborted) host.replaceChildren(element("p", "manufacturing-warning", error.message));
  }
}

function bindManufacturing() {
  const dialog = manufacturingDialog();
  byId("manufacturing-form").addEventListener("submit", submitManufacturing);
  byId("manufacturing-quantity").addEventListener("input", reviewManufacturing);
  byId("manufacturing-observation").addEventListener("input", reviewManufacturing);
  byId("manufacturing-quick").addEventListener("click", event => {
    const button = event.target.closest("button[data-units]");
    if (!button) return;
    byId("manufacturing-quantity").value = button.dataset.units;
    void reviewManufacturing();
  });
  byId("manufacturing-check").addEventListener("click", checkManufacturingAttempt);
  for (const id of ["manufacturing-close", "manufacturing-cancel"]) byId(id).addEventListener("click", () => dialog.close());
  dialog.addEventListener("cancel", event => { if (manufacturingUi.editor?.busy) event.preventDefault(); });
  dialog.addEventListener("close", () => {
    manufacturingUi.editor?.request?.abort();
    manufacturingUi.editor = null;
  });
  const history = byId("manufacturing-history-filters");
  const productivity = byId("productivity-filters");
  for (const form of [history, productivity]) {
    form.elements.period.addEventListener("change", () => {
      const custom = form.elements.period.value === "PERSONALIZADO";
      for (const field of form.querySelectorAll(".manufacturing-custom")) field.hidden = !custom;
      for (const name of ["from", "through"]) form.elements[name].required = custom;
    });
  }
  history.addEventListener("submit", event => { event.preventDefault(); void loadManufacturingHistory(); });
  productivity.addEventListener("submit", event => { event.preventDefault(); void loadManufacturingProductivity(); });
  byId("manufacturing-clear").addEventListener("click", () => {
    history.reset();
    history.elements.variant.value = "";
    history.elements.period.dispatchEvent(new Event("change"));
    byId("manufacturing-history-scope").hidden = true;
    void loadManufacturingHistory();
  });
  addEventListener("urutau:offline", () => {
    manufacturingUi.historyRequest?.abort();
    manufacturingUi.reportRequest?.abort();
    byId("manufacturing-history-list").textContent = "Histórico indisponível sem conexão.";
    byId("productivity-content").textContent = "Produtividade indisponível sem conexão.";
    byId("manufacturing-totals").textContent = "Fabricação indisponível sem conexão.";
  });
}
