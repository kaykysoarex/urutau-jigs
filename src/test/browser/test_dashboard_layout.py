"""Audita as três abas nas dimensões do briefing e com conteúdo extenso em H2 isolado."""
import argparse
from pathlib import Path
import sys

from playwright.sync_api import expect, sync_playwright

sys.dont_write_bytecode = True
from test_bulk_colors import isolated_application, login
from test_dashboard import TABS, expand, show_tab
from test_orders import issue
from test_production import post


SIZES = (
    (320, 568), (360, 800), (375, 667), (390, 844), (393, 852), (414, 896), (430, 932),
    (568, 320), (844, 390), (768, 1024), (1024, 768), (1366, 768), (1440, 900), (1920, 1080)
)
LONG_MODEL = "Modelo artesanal com descrição longa " + "EdiçãoEspecial" * 6
LONG_CLIENT = "Loja fictícia para teste de leitura " + "SobrenomeComprido" * 5
LARGE_AMOUNT = 1234567890123.45
GEOMETRY = """
() => {
    const root = document.documentElement;
    const scope = document.getElementById("page-overview");
    const top = document.querySelector(".topbar").getBoundingClientRect();
    const launch = document.getElementById("assistant-launch").getBoundingClientRect();
    const issues = [];
    if (root.scrollWidth > root.clientWidth + 1) issues.push("rolagem horizontal");
    if (launch.top < top.top || launch.bottom > top.bottom || launch.right > root.clientWidth)
        issues.push("assistente fora da barra de navegação");
    const interactive = "button, a, summary, select, input";
    const amounts = ".dashboard-kpi-main > strong, .dashboard-kpi > strong, .dashboard-rank-value, .dashboard-chart-detail strong";
    const visible = node => {
        if (!node.getClientRects().length || node.closest("[hidden]")) return false;
        for (let details = node.closest("details"); details; details = details.parentElement.closest("details")) {
            if (!details.open && !details.querySelector(":scope > summary").contains(node)) return false;
        }
        return true;
    };
    const nodes = [...scope.querySelectorAll(interactive + ", " + amounts)].filter(visible);
    for (const node of nodes) {
        const rect = node.getBoundingClientRect();
        const label = node.id || node.textContent.trim() || node.tagName;
        if (rect.width && (rect.left < -1 || rect.right > root.clientWidth + 1))
            issues.push("controle fora da área: " + label);
        if (node.matches(interactive) && (rect.width < 43.5 || rect.height < 43.5))
            issues.push("alvo de toque pequeno: " + label);
        if (node.matches(amounts) && node.scrollWidth > node.clientWidth + 1)
            issues.push("valor com corte: " + label);
    }
    const controls = nodes.filter(node => node.matches(interactive));
    controls.forEach((first, index) => {
        const a = first.getBoundingClientRect();
        for (const second of controls.slice(index + 1)) {
            if (first.contains(second) || second.contains(first)) continue;
            const b = second.getBoundingClientRect();
            if (Math.min(a.right, b.right) - Math.max(a.left, b.left) > 1
                && Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top) > 1)
                issues.push("controles sobrepostos: " + first.textContent + " / " + second.textContent);
        }
    });
    const active = scope.querySelector("[role=tabpanel]:not([hidden])");
    if (!active || scope.querySelectorAll("[role=tab][aria-selected=true]").length !== 1)
        issues.push("seleção de abas inválida");
    return issues;
}
"""


def fixture(page):
    first = issue(page, "Loja fictícia da oficina")["number"]
    post(page, f"/api/orders/{first}/confirm", {"expectedOn": "2020-01-02"})
    issue(page, "Proposta fictícia pendente")


def use_stress_fixtures(page):
    """Mantém os contratos reais da API e injeta extremos só nas respostas de layout."""
    ranking_samples = {}

    def provide(route):
        original = route.fetch()
        data = original.json()
        endpoint = route.request.url.split("/api/dashboard/")[-1].split("?")[0]
        if endpoint == "commercial":
            data["current"].update(amount=LARGE_AMOUNT, ticket=LARGE_AMOUNT, newCustomers=99999, returningCustomers=29999)
            data["previous"]["amount"] = LARGE_AMOUNT - 123456.53
            data["changes"]["amount"].update(difference=123456.53, percent=10.02, direction="AUMENTO")
            data["conversion"]["pendingAmount"] = LARGE_AMOUNT
        if endpoint == "operations":
            data["queue"]["first"]["clientName"] = LONG_CLIENT
            data["queue"].update(demandedUnits=999999, overdue=46, dueToday=8, upcoming=19)
            data["topModel"]["name"] = LONG_MODEL
        if endpoint in ("products", "customers"):
            if data["content"]:
                ranking_samples[endpoint] = data["content"][0]
            original_item = ranking_samples[endpoint]
            data["content"] = [{**original_item, "name": (LONG_MODEL if endpoint == "products" else LONG_CLIENT) + f" {number}",
                                "amount": LARGE_AMOUNT, "units": 333333} for number in range(1, 6)]
            data["more"] = data["page"] == 0
        if endpoint == "events":
            data = [{**data[0], "label": f"{LONG_CLIENT} · Pedido nº {number}"} for number in range(1, 11)]
        if endpoint == "evolution":
            data["points"][-1].update(amount=LARGE_AMOUNT, orders=33333, units=999999)
        route.fulfill(response=original, json=data)

    for endpoint in ("commercial", "operations", "products", "customers", "events", "evolution"):
        page.route(f"**/api/dashboard/{endpoint}*", provide)


def check(page, engine, size, suffix):
    issues = page.evaluate(GEOMETRY)
    assert not issues, (engine, size, suffix, issues)


def matrix(browser, engine, url, user, password, output):
    inspections = 0
    for mobile in (True, False):
        selected = [(w, h) for w, h in SIZES if (w <= 430 or h <= 390) == mobile]
        with browser.new_context(base_url=url, viewport={"width": selected[0][0], "height": selected[0][1]},
                                 is_mobile=mobile, has_touch=mobile, service_workers="block") as context:
            if mobile:
                context.add_init_script("""
                  const original = window.matchMedia.bind(window);
                  window.matchMedia = query => query.includes('display-mode: standalone')
                    ? original('all') : original(query);
                """)
            page = context.new_page()
            login(page, user, password)
            if mobile:
                fixture(page)
            use_stress_fixtures(page)
            page.goto("/#visao-geral")
            expect(page.locator(".dashboard-kpi-main > strong")).to_have_text("R$\u00a01.234.567.890.123,45")
            for width, height in selected:
                page.set_viewport_size({"width": width, "height": height})
                for label, name in TABS:
                    show_tab(page, label)
                    if name == "commercial":
                        expect(page.locator(".dashboard-chart-detail strong")).to_have_text("R$\u00a01.234.567.890.123,45")
                    if name == "production":
                        expect(page.locator(".dashboard-production-first")).to_contain_text(LONG_CLIENT)
                    if name == "analysis":
                        expect(page.locator("#dashboard-products")).to_contain_text(LONG_MODEL)
                    page.evaluate("window.scrollTo(0, 0)")
                    check(page, engine, (width, height), name)
                    if output and (width, height) in ((320, 568), (390, 844), (1440, 900)):
                        page.screenshot(path=output / f"{engine}-{width}x{height}-{name}.png", full_page=True, animations="disabled")
                    inspections += 1
            show_tab(page, "Análises")
            page.locator("#dashboard-ranking-category").select_option("CLIENTES")
            expect(page.locator("#dashboard-customers li")).to_have_count(5)
            page.locator("#dashboard-customers").get_by_role("button", name="Mais resultados").click()
            expect(page.locator("#dashboard-customers").get_by_role("button", name="Resultados anteriores")).to_be_visible()
            expand(page.locator("#dashboard-events-details"))
            expect(page.locator("#dashboard-events li")).to_have_count(10)
            check(page, engine, selected[-1], "paginação e atividade extensa")
            inspections += 1
            if mobile:
                page.set_viewport_size({"width": 320, "height": 568})
                expand(page.locator("#dashboard-attention-details"))
                expect(page.locator("#dashboard-operational-alerts li").first).to_contain_text("Pedidos atrasados")
                check(page, engine, (320, 568), "alertas expandidos")
                page.locator("#dashboard-attention-details summary").click()
                inspections += 1
                page.evaluate("""() => {
                  document.documentElement.style.fontSize = '200%';
                  document.documentElement.style.setProperty('--safe-top','24px');
                  document.documentElement.style.setProperty('--safe-right','12px');
                  document.documentElement.style.setProperty('--safe-bottom','18px');
                }""")
                page.locator("#dashboard-ranking-category").select_option("MODELO")
                expect(page.locator("#dashboard-products")).to_contain_text(LONG_MODEL)
                for label, name in TABS:
                    show_tab(page, label)
                    page.evaluate("window.scrollTo(0, 0)")
                    check(page, engine, (320, 568), f"{name} com texto a 200%, standalone e áreas seguras simuladas")
                    inspections += 1
                page.evaluate("window.scrollTo(0, document.documentElement.scrollHeight)")
                check(page, engine, (320, 568), "botão da assistente no fim da página")
                page.locator("#assistant-launch").click()
                expect(page.locator("#assistant-panel")).to_be_visible()
                page.locator("#assistant-close").click()
                inspections += 1
    print(f"{engine}: {inspections} inspeções do dashboard, sem achados.", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("--engine", choices=("chromium", "webkit"), default="chromium")
    parser.add_argument("--channel")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.output:
        args.output.mkdir(parents=True, exist_ok=True)
    with isolated_application(args.jar.resolve(strict=True)) as (url, user, password), \
            sync_playwright() as runtime, getattr(runtime, args.engine).launch(channel=args.channel) as browser:
        matrix(browser, args.engine, url, user, password, args.output)


if __name__ == "__main__":
    main()
