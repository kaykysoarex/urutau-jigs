"""Exercita fabricação consolidada, rastreabilidade e contexto contra o JAR."""
from argparse import ArgumentParser
from pathlib import Path
import sys

from playwright.sync_api import expect, sync_playwright

sys.dont_write_bytecode = True
from test_bulk_colors import isolated_application, login
from test_orders import issue
from test_production import post, send


def exercise(page, user, password, output, label):
    login(page, user, password)
    name = f"Cliente fictício {label}"
    first = issue(page, name + " Oficina")["number"]
    second = issue(page, name + " Loja")["number"]
    pending = issue(page, name + " Pendente")["number"]
    first_order = post(page, f"/api/orders/{first}/confirm", {"expectedOn": "2020-01-02"})["commercial"]["orderNumber"]
    post(page, f"/api/orders/{second}/confirm", {})
    page.goto("/#producao")
    expect(page.locator("#production-list .production-card")).to_have_count(2)
    page.get_by_role("link", name="Fabricação consolidada", exact=True).click()
    expect(page.locator("#demand-metrics")).to_contain_text("10")
    model = page.locator(".demand-model").filter(has_text="Spinner")
    model.locator("summary").click()
    expect(model.locator(".demand-weight")).to_have_text("12 g · 10 unidades")
    assert page.locator("html").evaluate("node => node.scrollWidth <= node.clientWidth + 1")
    if output:
        page.locator("#page-production").screenshot(path=output / f"{label}-consolidado.png")
    model.get_by_role("button", name="Ver pedidos", exact=False).click()
    dialog = page.locator("#demand-dialog")
    expect(dialog).to_contain_text("10 unidades · 2 pedidos relacionados")
    expect(dialog.get_by_text("Pedido nº", exact=False).first).to_contain_text(f"{first_order:05}")
    expect(dialog).to_contain_text("1º na fila")
    expect(dialog).to_contain_text("Atrasado")
    assert dialog.evaluate("node => node.scrollWidth <= node.clientWidth + 1")
    if output:
        dialog.screenshot(path=output / f"{label}-rastreabilidade.png")
    dialog.get_by_role("button", name="Abrir pedido").first.click()
    expect(page.locator("#order-dialog")).to_contain_text(name + " Oficina")
    page.locator("#order-close").click()

    page.goto("/#fabricacao-consolidada")
    filters = page.locator("#demand-filters")
    filters.locator("[name=search]").fill(name + " Loja")
    filters.locator("[name=weight]").fill("12")
    filters.locator("[name=color]").fill("03")
    filters.locator("[name=sort]").select_option("FIFO")
    filters.get_by_role("button", name="Aplicar filtros").click()
    expect(page.locator("#demand-scope")).to_contain_text("Fila completa: 2 pedidos · 10 unidades")
    expect(page.locator(".demand-model")).to_contain_text("5 unidades")
    if model.get_attribute("open") is None:
        model.locator("summary").click()
    model.get_by_role("button", name="Ver pedidos", exact=False).click()
    expect(dialog).to_contain_text("5 unidades · 1 pedido relacionado")
    expect(dialog).to_contain_text("2º na fila")
    dialog.get_by_role("button", name="Fechar").click()
    filters.locator("[name=deadline]").select_option("ATRASADO")
    filters.get_by_role("button", name="Aplicar filtros").click()
    expect(page.locator("#demand-feedback")).to_contain_text("Nenhuma combinação")
    filters.locator("[name=deadline]").select_option("")
    filters.locator("[name=search]").fill("")
    filters.get_by_role("button", name="Aplicar filtros").click()

    post(page, f"/api/orders/{pending}/confirm", {})
    page.evaluate("document.dispatchEvent(new Event('visibilitychange'))")
    expect(page.locator(".demand-model")).to_contain_text("15 unidades")
    post(page, f"/api/orders/{first}/deliver", {})
    page.get_by_role("button", name="Atualizar fabricação").click()
    expect(page.locator(".demand-model")).to_contain_text("10 unidades")
    page.locator("#assistant-launch").click()
    with page.expect_response("**/api/assistant/messages"):
        page.get_by_role("button", name="Consultar fabricação consolidada").click()
    log = page.locator("#assistant-log")
    expect(log).to_contain_text("10 iscas demandadas")
    send(page, "Quantas Spinner preciso produzir?")
    send(page, "Separe por gramatura.")
    expect(log).to_contain_text("12 g · 10 unidades")
    send(page, "Quais clientes pediram a cor 03?")
    expect(log.locator(".chat-row.assistant").last).to_contain_text(name + " Loja")
    if output:
        page.locator("#assistant-panel").screenshot(path=output / f"{label}-assistente.png")
    log.get_by_role("button", name="Abrir fabricação consolidada").last.click()
    expect(page.locator("#production-demand")).to_be_visible()
    page.get_by_role("link", name="Fila FIFO", exact=True).click()
    expect(page.locator("#production-list .production-card")).to_have_count(2)
    other = issue(page, name + " Comparação", "Urunaja", 10, "01")["number"]
    post(page, f"/api/orders/{other}/confirm", {})
    page.goto("/#fabricacao-consolidada")
    page.locator("#assistant-launch").click()
    send(page, "Compare a demanda do Spinner e da Urunaja.")
    table = log.locator("table").last
    expect(table.get_by_role("row").filter(has_text="Spinner")).to_contain_text("10")
    expect(table.get_by_role("row").filter(has_text="Urunaja")).to_contain_text("5")
    assert page.locator("html").evaluate("node => node.scrollWidth <= node.clientWidth + 1")
    send(page, "Quantas iscas da cor 03 ou 04 estão demandadas?")
    expect(log.locator(".chat-row.assistant").last).to_contain_text("Informe uma gramatura e uma cor")


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("--engine", choices=("chromium", "webkit"), default="chromium")
    parser.add_argument("--channel")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.output:
        args.output.mkdir(parents=True, exist_ok=True)
    with sync_playwright() as runtime, getattr(runtime, args.engine).launch(channel=args.channel) as browser:
        for width, height, label in ((320, 720, "mobile"), (1440, 900, "desktop")):
            with isolated_application(args.jar.resolve(strict=True)) as (url, user, password):
                with browser.new_context(base_url=url, viewport={"width": width, "height": height},
                                         is_mobile=width == 320, has_touch=width == 320,
                                         service_workers="block") as context:
                    exercise(context.new_page(), user, password, args.output, f"{args.engine}-{label}")
                    print(f"{args.engine} {label}: consolidação, filtros, FIFO, atualização e assistente validados.", flush=True)


if __name__ == "__main__":
    main()
