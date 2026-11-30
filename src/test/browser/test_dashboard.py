"""Valida Visão geral e suas ações com o JAR, H2 isolado e navegadores reais."""
import argparse
from pathlib import Path
import sys

from playwright.sync_api import expect, sync_playwright

sys.dont_write_bytecode = True
from test_bulk_colors import isolated_application, login
from test_orders import issue
from test_production import post, send


TABS = (("Comercial", "commercial"), ("Produção", "production"), ("Análises", "analysis"))


def show_tab(page, label):
    tab = page.get_by_role("tab", name=label, exact=True)
    tab.click()
    expect(tab).to_have_attribute("aria-selected", "true")
    panel = page.get_by_role("tabpanel", name=label, exact=True)
    expect(panel).to_be_visible()
    expect(page.get_by_role("tabpanel")).to_have_count(1)
    return panel


def expand(details):
    if details.get_attribute("open") is None:
        details.locator("summary").click()
    expect(details.locator("summary")).to_be_visible()


def exercise(page, label, output):
    requests = []
    page.on("request", lambda request: requests.append(request.url))
    page.goto("/#visao-geral")
    expect(page.locator("#dashboard-commercial")).to_contain_text("Valor confirmado")
    expect(page.locator("#dashboard-evolution")).to_contain_text("Sem movimentação comercial")
    expect(page.locator("#dashboard-status")).to_contain_text("Nenhum orçamento emitido")
    expect(page.locator("#dashboard-attention-preview")).to_have_text("Nenhum aviso no momento")
    expect(page.get_by_role("tabpanel", name="Comercial")).to_be_visible()
    assert not any("/api/dashboard/" + item in url for item in ("products", "customers", "events") for url in requests)
    page.get_by_role("tab", name="Comercial").press("ArrowRight")
    expect(page.get_by_role("tab", name="Produção")).to_be_focused()
    expect(page.get_by_role("tabpanel", name="Produção")).to_be_visible()
    page.get_by_role("tab", name="Produção").press("End")
    expect(page.get_by_role("tab", name="Análises")).to_be_focused()
    expect(page.get_by_role("tabpanel", name="Análises")).to_be_visible()
    page.get_by_role("tab", name="Análises").press("Home")
    expect(page.get_by_role("tab", name="Comercial")).to_be_focused()
    expect(page.get_by_role("tabpanel", name="Comercial")).to_be_visible()
    assert not any("/api/dashboard/summary" in url or "/api/assistant/messages" in url for url in requests)

    first = issue(page, "Loja fictícia da oficina")["number"]
    pending = issue(page, "Cliente fictício pendente", "Urunaja", 10, "01")["number"]
    delivered = issue(page, "Cliente fictício com entrega", "Urunaja", 10, "02")["number"]
    post(page, f"/api/orders/{first}/confirm", {"expectedOn": "2020-01-01"})
    post(page, f"/api/orders/{delivered}/confirm", {})
    post(page, f"/api/orders/{delivered}/deliver", {})
    registered = post(page, "/api/customers", {"name": "Loja fictícia da oficina"})
    csrf = page.request.get("/csrf").json()
    association = page.request.put(f"/api/orders/{first}/customer", data={"id": registered["id"]},
                                   headers={csrf["headerName"]: csrf["token"]})
    assert association.ok, association.text()

    page.get_by_role("button", name="Atualizar painel").click()
    commercial = page.locator("#dashboard-commercial")
    expect(commercial.locator(".dashboard-kpi-main")).to_contain_text("R$")
    expect(page.locator("#dashboard-conversion")).to_contain_text("Valor pendente")
    expect(page.locator("#dashboard-status")).to_contain_text("Em produção")
    expect(page.locator("#dashboard-attention-preview")).to_contain_text("1 pedido atrasado")
    expect(page.locator("#dashboard-operational-alerts")).to_be_hidden()
    expect(page.locator(".dashboard-comparison summary")).to_have_text("Comparar períodos")
    expand(page.locator(".dashboard-comparison"))
    expect(page.locator(".dashboard-comparison-list")).to_contain_text("Diferença")
    page.locator(".dashboard-comparison summary").click()
    assert page.locator("html").evaluate("node => node.scrollWidth <= node.clientWidth + 1")
    if output:
        page.screenshot(path=output / f"depois-{label}.png", full_page=True, animations="disabled")

    page.locator("#dashboard-series-metric").select_option("orders")
    page.locator("#dashboard-granularity").select_option("SEMANA")
    expect(page.locator(".dashboard-chart-detail strong")).to_have_text("2")
    canvas = page.locator("#dashboard-evolution canvas")
    expect(canvas).to_be_visible()
    can_select_another = page.locator(".dashboard-graph-navigation button").first.is_enabled()
    interact = canvas.tap if page.viewport_size["width"] < 500 else canvas.click
    interact(position={"x": 53, "y": 46})
    expect(page.locator(".dashboard-chart-detail > span")).not_to_be_empty()
    if can_select_another:
        expect(page.locator(".dashboard-chart-detail strong")).not_to_have_text("2")
    if page.locator(".dashboard-graph-navigation button").last.is_enabled():
        page.locator(".dashboard-graph-navigation button").last.click()
        expect(page.locator(".dashboard-chart-detail > span")).not_to_be_empty()
    show_tab(page, "Análises")
    expect(page.locator("#dashboard-customers")).to_be_hidden()
    expect(page.locator("#dashboard-products")).to_contain_text("Spinner")
    page.locator("#dashboard-ranking-category").select_option("GRAMATURA")
    expect(page.locator("#dashboard-products")).to_contain_text("12 g")
    page.locator("#dashboard-ranking-category").select_option("COR")
    expect(page.locator("#dashboard-products")).to_contain_text("Cor 03")
    page.locator("#dashboard-ranking-category").select_option("COMBINACAO")
    expect(page.locator("#dashboard-products")).to_contain_text("Spinner · 12 g · Cor 03")
    page.locator("#dashboard-ranking-category").select_option("MODELO")
    page.get_by_role("button", name="Ver modelo").first.click()
    expect(page.locator("#catalog-dialog")).to_be_visible()
    page.locator("#catalog-dialog button").first.click()

    page.goto("/#visao-geral")
    show_tab(page, "Análises")
    page.locator("#dashboard-ranking-category").select_option("CLIENTES")
    expect(page.locator("#dashboard-products")).to_be_hidden()
    expect(page.locator("#dashboard-customers")).to_contain_text("Sem cadastro vinculado")
    page.get_by_role("button", name="Ver histórico do cliente").click()
    expect(page.locator("#customer-body .customer-histories details[open]")).to_contain_text("Histórico de pedidos")
    expect(page.locator("#customer-body .customer-histories details[open]")).to_contain_text("Em produção")
    page.locator("#customer-close").click()
    page.goto("/#visao-geral")
    show_tab(page, "Comercial")
    page.locator("#dashboard-preset").select_option("MES_ANTERIOR")
    expect(page.locator("#dashboard-evolution")).to_contain_text("Sem movimentação comercial")
    show_tab(page, "Produção")
    expect(page.locator("#dashboard-filters")).to_be_hidden()
    expect(page.locator("#dashboard-operations")).to_contain_text("Loja fictícia da oficina")
    expect(page.get_by_role("link", name="Fila FIFO", exact=True)).to_be_visible()
    expect(page.get_by_role("link", name="Fabricação consolidada", exact=True)).to_be_visible()
    show_tab(page, "Análises")
    expect(page.locator("#dashboard-preset")).to_have_value("MES_ANTERIOR")
    expect(page.locator("#dashboard-ranking-category")).to_have_value("CLIENTES")
    show_tab(page, "Comercial")
    page.locator("#dashboard-preset").select_option("PERSONALIZADO")
    page.locator("#dashboard-from").fill("2026-01-02")
    page.locator("#dashboard-through").fill("2026-01-01")
    page.get_by_role("button", name="Aplicar período").click()
    expect(page.locator("#dashboard-filter-error")).to_contain_text("Informe duas datas")
    page.locator("#dashboard-through").fill("2026-01-02")
    page.get_by_role("button", name="Aplicar período").click()
    expect(page.locator("#dashboard-period-label")).to_contain_text("02/01/2026")
    show_tab(page, "Análises")
    expect(page.locator("#dashboard-from")).to_have_value("2026-01-02")
    expect(page.locator("#dashboard-period-label")).to_contain_text("02/01/2026")
    with page.expect_request(lambda req: "/api/dashboard/summary?" in req.url and "from=2026-01-02" in req.url):
        page.get_by_role("button", name="Gerar análise gerencial").click()
    expect(page.locator("#dashboard-summary")).to_contain_text("02/01/2026")
    expect(page.locator("#dashboard-summary")).to_contain_text("5 iscas demandadas")
    page.locator("#dashboard-preset").select_option("MES")

    page.get_by_role("button", name="Gerar análise gerencial").click()
    expect(page.locator("#dashboard-summary")).to_contain_text("valor comercial")
    expect(page.locator("#dashboard-summary")).to_contain_text("5 iscas demandadas")
    if output:
        page.locator("#dashboard-summary").screenshot(path=output / f"resumo-{label}.png")
    page.locator("#assistant-launch").click()
    send(page, "Qual é o meu ticket médio?")
    expect(page.locator("#assistant-log")).to_contain_text("Ticket médio")
    page.locator("#assistant-close").click()

    show_tab(page, "Comercial")
    page.locator("#dashboard-status").get_by_role("link", name="Entregue", exact=False).click()
    expect(page.locator("#order-status")).to_have_value("ENTREGUE")
    expect(page.locator("#orders-list")).to_contain_text("Cliente fictício com entrega")
    page.goto("/#visao-geral")
    expand(page.locator("#dashboard-attention-details"))
    page.locator("#dashboard-operational-alerts").get_by_role("link", name="Pedidos atrasados", exact=False).click()
    expect(page.locator("#production-deadline")).to_have_value("ATRASADO")
    expect(page.locator("#production-list")).to_contain_text("Loja fictícia da oficina")
    page.goto("/#visao-geral")
    show_tab(page, "Comercial")
    page.get_by_role("link", name="Ver orçamentos pendentes").click()
    expect(page.locator("#history-status")).to_have_value("PENDENTE")
    expect(page.locator("#history-content tbody tr")).to_have_count(1)
    expect(page.locator("#history-content")).to_contain_text(f"{pending:05}")
    page.goto("/#visao-geral")
    expand(page.locator("#dashboard-view-commercial details").last)
    page.get_by_role("link", name="Cadastrar cliente", exact=True).click()
    expect(page.locator("#customer-dialog")).to_be_visible()
    page.locator("#customer-dialog button").first.click()

    page.goto("/#visao-geral")
    show_tab(page, "Análises")
    expand(page.locator("#dashboard-events-details"))
    expect(page.locator("#dashboard-events")).to_contain_text("Pedido entregue")
    page.route("**/api/dashboard/events", lambda route: route.fulfill(status=500, json={"message": "Falha simulada"}))
    with page.expect_response(lambda response: response.url.endswith("/api/dashboard/events") and response.status == 500):
        page.get_by_role("button", name="Atualizar painel").click()
    expect(page.locator("#dashboard-events")).to_contain_text("Falha simulada")
    expect(page.locator("#dashboard-client-metrics")).to_contain_text("Novos clientes")
    assert page.locator("html").evaluate("node => node.scrollWidth <= node.clientWidth + 1")
    page.evaluate("window.dispatchEvent(new Event('urutau:offline'))")
    expect(page.locator("#dashboard-commercial")).to_contain_text("Sem conexão")
    expect(page.locator("#dashboard-customers")).not_to_contain_text("Loja fictícia")
    expect(page.locator("#dashboard-attention-preview")).to_contain_text("indisponível")
    print(f"{label}: períodos, gráficos, rankings, produção, atalhos, IA, isolamento de falhas e estado offline validados.", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("--engine", choices=("chromium", "webkit"), default="chromium")
    parser.add_argument("--channel")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.output:
        args.output.mkdir(parents=True, exist_ok=True)
    with sync_playwright() as runtime, getattr(runtime, args.engine).launch(channel=args.channel) as browser:
        for width, height, mode in ((320, 720, "mobile"), (1440, 900, "desktop")):
            with isolated_application(args.jar.resolve(strict=True)) as (url, user, password):
                with browser.new_context(base_url=url, viewport={"width": width, "height": height},
                                         timezone_id="America/Sao_Paulo", is_mobile=width < 500, has_touch=width < 500,
                                         service_workers="block") as context:
                    page = context.new_page()
                    login(page, user, password)
                    assert context.request.get(f"{url}/api/session").ok
                    exercise(page, f"{args.engine}-{mode}", args.output)


if __name__ == "__main__":
    main()
