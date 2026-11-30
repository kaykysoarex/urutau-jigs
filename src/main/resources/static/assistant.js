
"use strict";

const assistantUi = { busy: false, messages: [], keys: [], frame: 0, mobilePosition: null, follow: true };
const assistantMobile = matchMedia("(max-width: 700px), (pointer: coarse)");
const assistantSections = {
  overview: "OVERVIEW", manual: "MANUAL", ai: "AI", history: "HISTORY", orders: "ORDERS",
  customers: "CUSTOMERS", production: "PRODUCTION", catalog: "CATALOG", prices: "PRICES", settings: "SETTINGS"
};

function assistantHasConversation() {
  return assistantUi.busy || assistantUi.messages.length > 0 || Boolean(byId("assistant-message").value.trim());
}

function assistantMark() {
  const mark = element("span", "assistant-mark");
  mark.append(icon("sparkles"));
  return mark;
}

function assistantInline(host, text) {
  const tokens = /\*\*([^*\n]+)\*\*|\[([^\]\n]+)\]\(#([a-z0-9-]+)\)/gu;
  let end = 0;
  for (const match of text.matchAll(tokens)) {
    host.append(text.slice(end, match.index));
    if (match[1]) {
      host.append(element("strong", "", match[1]));
    } else if (Object.hasOwn(routes, match[3])) {
      const anchor = link(match[2], "#" + match[3]);
      anchor.addEventListener("click", () => closeAssistant(false));
      host.append(anchor);
    } else {
      host.append(match[0]);
    }
    end = match.index + match[0].length;
  }
  host.append(text.slice(end));
}

function assistantTable(lines) {
  const cells = line => line.trim().replace(/^\||\|$/gu, "").split("|").map(value => value.trim());
  const header = cells(lines[0]);
  if (header.length < 2 || header.length > 6 || !lines[0].includes("|") || !lines[1]) return null;
  const separator = cells(lines[1]);
  if (separator.length !== header.length || !separator.every(cell => /^:?-{3,}:?$/u.test(cell))) return null;
  const table = element("table");
  const head = table.createTHead().insertRow();
  for (const title of header) {
    const cell = element("th");
    cell.scope = "col";
    assistantInline(cell, title);
    head.append(cell);
  }
  const body = table.createTBody();
  let consumed = 2;
  while (lines[consumed]?.includes("|")) {
    const row = cells(lines[consumed]);
    if (row.length !== header.length) break;
    const tr = body.insertRow();
    for (const cell of row) assistantInline(tr.insertCell(), cell);
    consumed++;
  }
  return { table, consumed };
}

function assistantCopy(text) {
  const copy = element("div", "assistant-copy");
  const lines = text.split(/\r?\n/u);
  const marker = /^\s*(?:([-*•])|(\d+)\.)\s+(.+)$/u;
  for (let index = 0; index < lines.length;) {
    if (!lines[index].trim()) { index++; continue; }
    const table = assistantTable(lines.slice(index));
    if (table) {
      copy.append(table.table);
      index += table.consumed;
      continue;
    }
    const item = marker.exec(lines[index]);
    if (item) {
      const ordered = Boolean(item[2]);
      const list = element(ordered ? "ol" : "ul");
      if (ordered) list.start = Number(item[2]);
      for (let current; (current = marker.exec(lines[index] ?? "")) && Boolean(current[2]) === ordered; index++) {
        const row = element("li");
        assistantInline(row, current[3]);
        list.append(row);
      }
      copy.append(list);
      continue;
    }
    const paragraph = element("p");
    assistantInline(paragraph, lines[index++]);
    while (index < lines.length && lines[index].trim() && !marker.test(lines[index])
      && !assistantTable(lines.slice(index))) {
      paragraph.append("\n");
      assistantInline(paragraph, lines[index++]);
    }
    copy.append(paragraph);
  }
  return copy;
}

function assistantProposal(proposal) {
  const destructive = ["ORDER_CANCEL", "DRAFT_DISCARD"].includes(proposal.operation);
  const card = assistantCard(proposal.card, true);
  card.classList.toggle("destructive", destructive);
  const pending = proposal.status === "Pendente";
  const status = element("p", "draft-status", pending ? "Aguardando confirmação · válida até " : proposal.status);
  if (pending) {
    const time = element("time", "", new Intl.DateTimeFormat("pt-BR", {
      timeStyle: "short", timeZone: "America/Sao_Paulo"
    }).format(new Date(proposal.expiresAt)));
    time.dateTime = proposal.expiresAt;
    status.append(time);
  }
  card.append(status);
  if (!pending) return card;
  const decisions = element("div", "draft-actions");
  for (const [label, confirm] of [["Confirmar", true], ["Cancelar", false]]) {
    const style = confirm ? destructive ? "assistant-danger" : "primary" : "secondary";
    const button = element("button", "button " + style, label);
    button.type = "button";
    button.dataset.assistantDecision = "";
    button.disabled = assistantUi.busy;
    button.addEventListener("click", () => void decideAssistantProposal(proposal, confirm));
    decisions.append(button);
  }
  card.append(decisions);
  return card;
}

function assistantMessage(message) {
  const admin = message.role === "admin";
  const row = element("div", "chat-row " + (admin ? "admin" : "assistant"));
  row.setAttribute("role", "group");
  row.setAttribute("aria-label", admin ? "Você" : "URUTAU AI");
  const bubble = element("div", "chat-bubble");
  if (admin) bubble.append(element("p", "", message.text));
  else {
    row.append(assistantMark());
    bubble.append(assistantCopy(message.text));
    for (const card of message.cards ?? []) bubble.append(assistantCard(card));
    if (message.proposal) bubble.append(assistantProposal(message.proposal));
  }
  row.append(bubble);
  return row;
}

function renderAssistant(messages) {
  const log = byId("assistant-log");
  const scroll = byId("assistant-scroll");
  const keys = messages.map(message => JSON.stringify([message.role, message.text]));
  const previous = assistantUi.messages;
  const follow = assistantUi.follow;
  const top = scroll.getBoundingClientRect().top;
  const anchor = follow ? null : [...log.children].find(row => row.getBoundingClientRect().bottom > top);
  const anchorOffset = anchor?.getBoundingClientRect().top;
  const discard = keys.length && assistantUi.keys[0] !== keys[0] ? assistantUi.keys.indexOf(keys[0]) : 0;
  for (let index = 0; index < discard; index++) log.firstElementChild.remove();
  for (const [index, message] of messages.entries()) {
    if (JSON.stringify(previous[index + Math.max(0, discard)]) === JSON.stringify(message)) continue;
    const row = assistantMessage(message);
    if (log.children[index]) log.children[index].replaceWith(row);
    else log.append(row);
  }
  while (log.children.length > messages.length) log.lastElementChild.remove();
  assistantUi.messages = messages;
  assistantUi.keys = keys;
  byId("assistant-empty").hidden = messages.length > 0;
  if (follow) scroll.scrollTop = scroll.scrollHeight;
  else if (anchor?.isConnected && scroll.clientHeight) scroll.scrollTop += anchor.getBoundingClientRect().top - anchorOffset;
  window.urutauPwa?.renderUpdate();
}

function assistantCard(card, proposal = false) {
  const section = element("section", proposal ? "assistant-card assistant-proposal" : "assistant-card");
  section.append(element("h3", "", card.title));
  const badge = card.commercialStatus ? orderStatusBadge(card.commercialStatus) : null;
  const label = badge?.textContent;
  if (badge) section.append(badge);
  const list = element("ul");
  for (const detail of card.details) {
    if (badge && (detail === label || detail === card.commercialStatus || detail === "Estado atual: " + label
      || detail === "CONFIRMADO" && ["EM_PRODUCAO", "ENTREGUE"].includes(card.commercialStatus))) continue;
    const result = detail.startsWith("Resultado: ") ? detail.slice("Resultado: ".length) : null;
    const next = badge && Object.keys(commercialStatus).find(code => commercialStatus[code].label === result);
    const row = element("li");
    if (next) row.append("Resultado: ", orderStatusBadge(next));
    else if (proposal && detail.includes(" → ")) {
      const boundary = detail.indexOf(" → ") + " → ".length;
      row.classList.add("assistant-change");
      row.append(detail.slice(0, boundary), element("strong", "", detail.slice(boundary)));
    } else row.textContent = detail;
    list.append(row);
  }
  if (list.childElementCount) section.append(list);
  if (card.actions?.length) {
    const actions = element("div", "draft-actions");
    for (const item of card.actions) {
      if (item.kind === "download" && /^\d+$/u.test(item.target)) {
        actions.append(link(item.label, issuedPdfPath(item.target, true), "button secondary"));
      } else if (item.kind === "whatsapp" && /^\d{10,15}$/u.test(item.target)) {
        const anchor = link(item.label, `https://wa.me/${item.target}`, "button secondary");
        anchor.target = "_blank";
        anchor.rel = "noopener noreferrer";
        actions.append(anchor);
      } else {
        const button = element("button", "button secondary", item.label);
        button.type = "button";
        button.addEventListener("click", () => void openAssistantAction(item));
        actions.append(button);
      }
    }
    section.append(actions);
  }
  return section;
}

async function openAssistantAction({ kind, target }) {
  closeAssistant(false);
  if ((kind === "draft" || kind === "preview") && /^[0-9a-f-]{36}$/u.test(target)) {
    await openDraft(target, draftUi.current?.id === target && !draftIsDirty());
    if (kind === "preview" && draftUi.current?.id === target) await showPdfPreview();
    return;
  }
  if (kind === "nav" && Object.hasOwn(routes, target)) {
    location.hash = target;
    return;
  }
  if (!/^\d+$/u.test(target)) return;
  const id = Number(target);
  if (!Number.isSafeInteger(id) || id < 1) return;
  if (kind === "production") {
    history.pushState(null, "", "#producao");
    await navigate();
    return showProductionOrder(id);
  }
  if (kind === "pdf") return showIssuedPdf(id);
  if (kind === "share") return openQuoteShare(id);
  if (kind === "product") {
    history.pushState(null, "", "#catalogo");
    await navigate();
    await loadCatalog();
    const product = state.catalog?.find(model => model.id === id);
    if (product) openCatalogEditor(product);
    return;
  }
  if (["customer", "customer-history", "order"].includes(kind)) {
    history.pushState(null, "", kind === "order" ? "#pedidos" : "#clientes");
    await navigate();
    if (kind === "order") await openCommercialOrder(id, "detail");
    else await openCustomer(id, kind === "customer-history");
  }
}

async function decideAssistantProposal(proposal, confirm) {
  if (!await assistantRequest(`/api/assistant/proposals/${encodeURIComponent(proposal.id)}/decision`,
    { method: "POST", body: { confirm } }, confirm ? "Confirmando operação…" : "Cancelando proposta…")) return;
  const current = assistantUi.messages.find(message => message.proposal?.id === proposal.id)?.proposal;
  if (current?.status !== "Confirmada") return;
  await loadCatalog();
  const draft = draftUi.current;
  if (draft?.version != null) {
    try {
      const reopened = await api(`/api/quote-drafts/${draft.id}`);
      if (reopened.summary.version !== draft.version) {
        draft.conflict = true;
        updateDraftStatus();
      }
    } catch (error) {
      if (error.status === 404 && draftUi.current === draft && !draftIsDirty()) completeDraftIssue();
    }
  }
  if (state.route?.page === "history") void loadHistory(0);
  if (state.route?.page === "orders") void loadOrders(0);
  if (state.route?.page === "overview") void refreshDashboard();
  if (state.route?.page === "production") void refreshProduction(productionUi.page);
  if (state.route?.page === "customers") void loadCustomers(0);
  if (state.route?.page === "manual" || state.route?.page === "ai") void updatePreview();
}

const assistantSuggestions = {
  production: [
    ["Consultar fabricação consolidada", "boxes", "Mostre a lista consolidada de fabricação."],
    ["Ver necessidades do primeiro pedido", "list", "Quais são as necessidades do primeiro pedido da fila?"],
    ["Consultar pedidos atrasados", "clock", "Mostre as necessidades dos pedidos atrasados."]
  ],
  customers: [
    ["Buscar cliente pelo nome", "search", "Busque um cliente"],
    ["Consultar histórico de compras", "archive", "Mostre o histórico de pedidos do cliente"],
    ["Cadastrar novo cliente", "user", "Cadastre um cliente"]
  ],
  orders: [
    ["Consultar pedidos em produção", "factory", "Quais pedidos estão em produção?"],
    ["Ver pedidos entregues", "check", "Quais pedidos foram entregues?"],
    ["Consultar pedidos pendentes", "clock", "Quais pedidos estão aguardando confirmação?"]
  ],
  catalog: [
    ["Cadastrar nova isca", "file-plus", "Cadastre um novo modelo"],
    ["Consultar modelos disponíveis", "boxes", "Mostre os modelos disponíveis."],
    ["Consultar preços", "tag", "Mostre a tabela de preços."]
  ],
  prices: [
    ["Consultar preços", "tag", "Mostre a tabela de preços."],
    ["Ver mínimo de lojista", "info", "Qual é o mínimo de lojista?"],
    ["Consultar modelos disponíveis", "boxes", "Mostre os modelos disponíveis."]
  ],
  history: [
    ["Consultar orçamentos pendentes", "clock", "Mostre os orçamentos pendentes."],
    ["Ver o maior orçamento do mês", "tag", "Qual foi o orçamento de maior valor deste mês?"],
    ["Consultar rascunhos", "file-text", "Quais rascunhos tenho?"]
  ],
  quotes: [
    ["Consultar rascunhos", "file-text", "Quais rascunhos tenho?"],
    ["Ver mínimo de lojista", "info", "Qual é o mínimo de lojista?"],
    ["Consultar preços", "tag", "Mostre a tabela de preços."]
  ],
  overview: [
    ["Ver resumo do mês", "tag", "Como está minha empresa neste mês?"],
    ["Comparar períodos", "receipt", "Compare as vendas deste mês com o mês passado."],
    ["Ver prioridades", "clock", "Quais são minhas prioridades hoje?"]
  ]
};

function updateAssistantContext() {
  const route = state.route;
  byId("assistant-context").textContent = route?.title ?? "Visão geral";
  const suggestions = assistantSuggestions[route?.page] ?? (quotePage(route?.page)
    ? assistantSuggestions.quotes : assistantSuggestions.overview);
  byId("assistant-suggestions").replaceChildren(...suggestions.map(([label, glyph, text]) => {
    const button = element("button", "assistant-suggestion");
    button.type = "button";
    button.append(icon(glyph), element("span", "", label), icon("chevron-right"));
    button.addEventListener("click", () => {
      const field = byId("assistant-message");
      if (route?.page === "production" && assistantUi.busy) return;
      field.value = text;
      updateAssistantComposer();
      if (route?.page === "production") byId("assistant-form").requestSubmit();
      else field.focus();
    });
    return button;
  }));
}

function setAssistantFeedback(text, error = false) {
  const feedback = byId("assistant-feedback");
  feedback.textContent = text;
  feedback.classList.toggle("form-error", error);
  byId("assistant-form").querySelector(".assistant-activity").hidden = !text || error;
}

function updateAssistantComposer() {
  const field = byId("assistant-message");
  if (field.offsetWidth) {
    field.style.height = "auto";
    field.style.height = field.scrollHeight + "px";
  }
  byId("assistant-send").disabled = assistantUi.busy || !field.value.trim();
  const scroll = byId("assistant-scroll");
  if (scroll.clientHeight && assistantUi.follow) scroll.scrollTop = scroll.scrollHeight;
  window.urutauPwa?.renderUpdate();
}

function setAssistantBusy(busy) {
  assistantUi.busy = busy;
  byId("assistant-new").disabled = busy;
  for (const button of byId("assistant-log").querySelectorAll("[data-assistant-decision]")) button.disabled = busy;
  updateAssistantComposer();
}

async function assistantRequest(url, options, progress) {
  if (assistantUi.busy) return false;
  setAssistantBusy(true);
  setAssistantFeedback(progress);
  try {
    const request = typeof options === "function" ? await options() : options;
    if (!request) return false;
    renderAssistant(await api(url, request));
    setAssistantFeedback("");
    return true;
  } catch (error) {
    if (error.status === 409 && url.startsWith("/api/assistant/proposals/")) {
      try { renderAssistant(await api("/api/assistant")); } catch { /* Preserve the original decision error. */ }
    }
    setAssistantFeedback(error.message, true);
    return false;
  } finally {
    setAssistantBusy(false);
  }
}

function positionAssistant() {
  if (assistantUi.frame) return;
  assistantUi.frame = requestAnimationFrame(() => {
    assistantUi.frame = 0;
    const button = byId("assistant-launch");
    if (button.hidden || byId("assistant-panel").open) return;
    button.style.setProperty("--assistant-offset", "0px");
    if (state.route?.page === "overview" || innerWidth >= 960) return;
    const box = button.getBoundingClientRect();
    if (!box.width) return;
    const xValues = [box.left + 4, box.left + box.width / 2, box.right - 4];
    const important = "button,a,input,select,textarea,summary,[role='button'],.summary-values,.summary-total,.summary-actions,.production-position,.production-demand,.production-card h2,.production-card .order-meta,.production-metrics dd,.demand-batches strong,.demand-batches span,.demand-batches small,#demand-scope,.dashboard-kpi strong,.dashboard-kpi small,.dashboard-row-heading,.dashboard-chart-detail,.dashboard-card h2,.sidebar";
    const overlaps = (y) => xValues.some(x => [y + 4, y + box.height / 2, y + box.height - 4].some(point =>
      document.elementsFromPoint(x, point).some(node => node !== button && !button.contains(node) && node.closest(important))));
    for (let offset = 0; box.top - offset >= 64; offset += 20) {
      if (!overlaps(box.top - offset)) {
        button.style.setProperty("--assistant-offset", `${offset}px`);
        return;
      }
    }
  });
}

function openAssistant() {
  const panel = byId("assistant-panel");
  const launch = byId("assistant-launch");
  if (panel.open) return;
  updateAssistantContext();
  const mobile = assistantMobile.matches;
  panel.dataset.mode = mobile ? "mobile" : "desktop";
  if (mobile) {
    assistantUi.mobilePosition = { x: window.scrollX, y: window.scrollY };
    document.documentElement.classList.add("assistant-modal-open");
    panel.showModal();
  } else {
    panel.show();
  }
  launch.setAttribute("aria-expanded", "true");
  launch.tabIndex = -1;
  byId("assistant-title").focus({ preventScroll: true });
  updateAssistantComposer();
  if (assistantUi.follow) byId("assistant-scroll").scrollTop = byId("assistant-scroll").scrollHeight;
  void assistantRequest("/api/assistant", {}, "Carregando conversa…");
}

function closeAssistant(restoreFocus = true) {
  const panel = byId("assistant-panel");
  if (!panel.open) return;
  panel.close();
  if (assistantUi.mobilePosition) {
    const { x, y } = assistantUi.mobilePosition;
    document.documentElement.classList.remove("assistant-modal-open");
    window.scrollTo(x, y);
    assistantUi.mobilePosition = null;
  }
  const launch = byId("assistant-launch");
  launch.setAttribute("aria-expanded", "false");
  launch.removeAttribute("tabindex");
  if (restoreFocus) launch.focus({ preventScroll: true });
  positionAssistant();
}

function bindAssistant() {
  const panel = byId("assistant-panel");
  const field = byId("assistant-message");
  const form = byId("assistant-form");
  const scroll = byId("assistant-scroll");
  renderAssistant([]);
  byId("assistant-launch").addEventListener("click", openAssistant);
  for (const id of ["assistant-close", "assistant-minimize"]) {
    byId(id).addEventListener("click", () => closeAssistant());
  }
  panel.addEventListener("cancel", event => {
    event.preventDefault();
    closeAssistant();
  });
  panel.addEventListener("keydown", event => {
    if (panel.dataset.mode === "desktop" && event.key === "Escape") {
      event.preventDefault();
      closeAssistant();
    }
  });
  scroll.addEventListener("scroll", () => {
    if (panel.open) assistantUi.follow = scroll.scrollHeight - scroll.scrollTop - scroll.clientHeight <= 42;
  }, { passive: true });
  byId("assistant-new").addEventListener("click", async () => {
    const pending = assistantUi.messages.some(message => message.proposal?.status === "Pendente");
    if (pending && !window.confirm("Iniciar nova conversa e encerrar a proposta em aberto?")) return;
    assistantUi.follow = true;
    if (await assistantRequest("/api/assistant", { method: "DELETE" }, "Iniciando nova conversa…")) {
      field.value = "";
      updateAssistantComposer();
      if (panel.open) field.focus();
    }
  });
  form.addEventListener("submit", async event => {
    event.preventDefault();
    const message = field.value.trim();
    if (!message || assistantUi.busy) return;
    const page = state.route?.page;
    const section = assistantSections[page] ?? "OVERVIEW";
    const prepare = async () => {
      if (quotePage(page) && draftIsDirty() && !await flushDraft()) {
        setAssistantFeedback("Sincronize o rascunho antes de usar a assistente nesta página.", true);
        return null;
      }
      const sameWorkspace = state.route?.page === page && quotePage(page);
      const draftId = sameWorkspace && draftUi.current?.version != null ? draftUi.current.id : null;
      return { method: "POST", body: { section, message, draftId } };
    };
    if (await assistantRequest("/api/assistant/messages", prepare, "Consultando informações…")
        && field.value.trim() === message) {
      field.value = "";
      if (panel.open) field.focus({ preventScroll: true });
    }
    updateAssistantComposer();
  });
  field.addEventListener("keydown", event => {
    if (panel.dataset.mode === "mobile" || event.key !== "Enter" || event.shiftKey || event.isComposing
        || event.keyCode === 229 || event.ctrlKey || event.altKey || event.metaKey) return;
    event.preventDefault();
    if (!byId("assistant-send").disabled) form.requestSubmit();
  });
  field.addEventListener("input", updateAssistantComposer);
  const resize = () => {
    positionAssistant();
    if (panel.open) {
      updateAssistantComposer();
      if (assistantUi.follow) scroll.scrollTop = scroll.scrollHeight;
    }
  };
  addEventListener("scroll", positionAssistant, { passive: true });
  addEventListener("resize", resize);
  window.visualViewport?.addEventListener("resize", resize);
  if (typeof ResizeObserver === "function") new ResizeObserver(positionAssistant).observe(byId("main"));
}
