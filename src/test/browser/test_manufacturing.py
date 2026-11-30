"""Exercita fabricação, correções, tentativas sem resposta e recuperação em navegador."""
from argparse import ArgumentParser
from pathlib import Path
import sys

from playwright.sync_api import expect, sync_playwright

sys.dont_write_bytecode = True
from test_bulk_colors import isolated_application, login
from test_orders import issue
from test_production import post, send


WIDTHS = (320, 360, 375, 390, 393, 414, 430)


def exercise(page, name, output, mobile):
    first = issue(page, "Oficina fictícia para validação da fabricação")["number"]
    post(page, f"/api/orders/{first}/confirm", {})
    page.goto("/#fabricacao-consolidada")
    model = page.locator(".demand-model").filter(has_text="Spinner")
    model.locator("summary").click()
    register = model.get_by_role("button", name="Registrar fabricação")
    expect(register).to_be_enabled()
    register.click()
    dialog = page.locator("#manufacturing-dialog")
    expect(dialog).to_be_visible()
    expect(dialog.locator("#manufacturing-quantity")).to_have_attribute("inputmode", "numeric")
    dialog.get_by_role("button", name="5", exact=True).click()
    expect(dialog.locator("#manufacturing-review")).to_contain_text("Total após registro")
    assert dialog.evaluate("node => node.scrollWidth <= node.clientWidth + 1")
    if output:
        dialog.screenshot(path=output / f"{name}-registro.png")
    dialog.get_by_role("button", name="Confirmar", exact=True).click()
    expect(dialog).to_be_hidden()
    expect(model.locator(".manufacturing-balance")).to_contain_text("Disponíveis")
    expect(register).to_be_disabled()
    if output:
        model.screenshot(path=output / f"{name}-consolidado.png")

    model.get_by_role("button", name="Consultar histórico").click()
    row = page.locator("#manufacturing-history-list li").first
    expect(row).to_contain_text("5 unidades")
    expect(row).to_contain_text("Manual")
    row.get_by_role("button", name="Ver lote e correções").click()
    expect(dialog).to_be_visible()
    dialog.locator("#manufacturing-lot-events summary").click()
    expect(dialog.locator("#manufacturing-lot-events")).to_contain_text("Original: 5 unidades")
    dialog.locator("#manufacturing-quantity").fill("3")
    dialog.locator("#manufacturing-observation").fill("Contagem revisada na oficina")
    expect(dialog.locator("#manufacturing-review")).to_contain_text("Quantidade corrigida")
    if output:
        dialog.screenshot(path=output / f"{name}-correcao.png")
    dialog.get_by_role("button", name="Confirmar", exact=True).click()
    expect(dialog).to_be_hidden()
    expect(row).to_contain_text("5 → 3")

    page.goto("/#fabricacao-consolidada")
    if model.get_attribute("open") is None:
        model.locator("summary").click()
    register.click()
    dialog.locator("#manufacturing-quantity").fill("2")
    expect(dialog.locator("#manufacturing-review")).to_contain_text("Total após registro")

    def commit_without_response(route):
        result = route.fetch()
        assert result.ok
        route.abort()

    page.route("**/api/manufacturing/lots", commit_without_response)
    dialog.get_by_role("button", name="Confirmar", exact=True).click()
    expect(dialog.get_by_role("button", name="Consultar tentativa")).to_be_visible()
    assert page.evaluate("Object.keys(sessionStorage).some(key => key.startsWith('urutau-fabricacao-pendente:'))")
    page.unroute("**/api/manufacturing/lots", commit_without_response)
    dialog.get_by_role("button", name="Consultar tentativa").click()
    expect(dialog).to_be_hidden()
    expect(register).to_be_disabled()

    second = issue(page, "Segundo pedido fictício de fabricação")["number"]
    post(page, f"/api/orders/{second}/confirm", {})
    page.locator("#assistant-launch").click()
    send(page, "Fabriquei 2 Spinner de 12g na cor 03.")
    proposal = page.locator("#assistant-log").get_by_role("button", name="Confirmar", exact=True).last
    expect(proposal).to_be_visible()
    if output:
        page.locator("#assistant-panel").screenshot(path=output / f"{name}-assistente.png")
    proposal.click()
    expect(page.locator("#assistant-log")).to_contain_text("Fabricação registrada.")
    page.locator("#assistant-close").click()

    page.goto("/#visao-geral")
    page.get_by_role("tab", name="Produção", exact=True).click()
    expect(page.locator("#productivity-content")).to_contain_text("Fabricadas hoje")
    expect(page.locator("#productivity-content")).to_contain_text("Spinner · 7 unidades")
    page.locator("#productivity-content summary").click()
    expect(page.locator("#productivity-content details[open]")).to_be_visible()
    if output:
        page.locator("#dashboard-view-production").screenshot(path=output / f"{name}-produtividade.png")

    post(page, f"/api/orders/{first}/cancel", {"reason": "Ensaio isolado de reconciliação"})
    page.goto("/#fabricacao-consolidada")
    expect(model).to_be_visible()
    if model.get_attribute("open") is None:
        model.locator("summary").click()
    expect(model.locator(".manufacturing-warning")).to_contain_text("excedente")
    expect(register).to_be_disabled()

    if mobile:
        for width in WIDTHS:
            page.set_viewport_size({"width": width, "height": 780})
            assert page.locator("html").evaluate("node => node.scrollWidth <= node.clientWidth + 1"), width
            for button in model.locator(".manufacturing-actions button:visible").all():
                bounds = button.bounding_box()
                assert bounds["width"] >= 43.5 and bounds["height"] >= 43.5, (width, bounds)
        page.set_viewport_size({"width": 844, "height": 390})
        assert page.locator("html").evaluate("node => node.scrollWidth <= node.clientWidth + 1")
    print(f"{name}: registro, correção, perda da resposta, confirmação pela IA, produtividade e reconciliação validados.", flush=True)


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
        for width, height, mode in ((390, 844, "celular"), (1440, 900, "desktop")):
            with isolated_application(args.jar.resolve(strict=True)) as (url, user, password):
                with browser.new_context(base_url=url, viewport={"width": width,"height": height}, is_mobile=width < 500,
                                         has_touch=width < 500, service_workers="block") as context:
                    if width < 500:
                        context.add_init_script("Object.defineProperty(navigator, 'standalone', {value: true});")
                    page = context.new_page()
                    login(page, user, password)
                    exercise(page, f"{args.engine}-{mode}", args.output, width < 500)


if __name__ == "__main__":
    main()
