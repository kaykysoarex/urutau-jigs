"""Verifica os selos comerciais e seus estados em Chromium e WebKit."""
import argparse
from pathlib import Path
import sys
from uuid import uuid4

from playwright.sync_api import expect, sync_playwright

sys.dont_write_bytecode = True
from test_bulk_colors import isolated_application, login
from test_assistant_admin import send

STATES = {
    "PENDENTE": ("Aguardando confirmação", "rgb(254, 243, 199)", "rgb(146, 64, 14)", "clock"),
    "EM_PRODUCAO": ("Em produção", "rgb(219, 234, 254)", "rgb(29, 78, 216)", "factory"),
    "ENTREGUE": ("Entregue", "rgb(220, 252, 231)", "rgb(22, 101, 52)", "check"),
    "CANCELADO": ("Cancelado", "rgb(254, 226, 226)", "rgb(185, 28, 28)", "x"),
}


def assert_status(host, state):
    badge = host.locator(f'[data-commercial-status="{state}"]').first
    label, background, text, symbol = STATES[state]
    expect(badge).to_have_text(label)
    expect(badge).to_be_visible()
    expect(badge).to_have_css("background-color", background)
    expect(badge).to_have_css("color", text)
    expect(badge.locator("svg")).to_have_attribute("aria-hidden", "true")
    expect(badge.locator("use")).to_have_attribute("href", f"/icons.svg#{symbol}")
    assert badge.evaluate("(node) => node.scrollWidth <= node.clientWidth + 1")
    assert badge.locator("span").evaluate("(node) => node.scrollWidth <= node.clientWidth + 1")
    return badge


def assert_no_horizontal_scroll(page, dialog=None):
    assert page.locator("html").evaluate("(node) => node.scrollWidth <= node.clientWidth + 1")
    if dialog:
        assert page.locator(dialog).evaluate("(node) => node.scrollWidth <= node.clientWidth + 1")


def post(page, headers, path, body, expected=200):
    response = page.request.post(path, headers=headers, data=body)
    assert response.status == expected, (path, response.status, response.text())
    return response.json()


def seed_records(page, customer_name):
    session = page.request.get("/api/session").json()
    headers = {session["csrfHeader"]: session["csrfToken"]}
    customer = post(page, headers, "/api/customers", {"name": customer_name})
    models = page.request.get("/api/catalog").json()
    spinner = next(p for p in models if p["name"] == "Spinner")
    items = [{"variantId": spinner["variants"][0]["id"], "quantity": 5}]
    review = post(page, headers, "/api/quotes/preview", {"items": items})
    records = {}
    for state in STATES:
        issued = post(page, headers, "/api/quotes", {"items": items, "client": {"name": customer_name},
            "customer": {"id": customer["id"]}, "requestId": str(uuid4()), "reviewToken": review["reviewToken"]}, 201)
        number = issued["number"]
        records[state] = number
        if state in ("EM_PRODUCAO", "ENTREGUE"):
            post(page, headers, f"/api/orders/{number}/confirm", {})
        if state == "ENTREGUE":
            post(page, headers, f"/api/orders/{number}/deliver", {})
        if state == "CANCELADO":
            post(page, headers, f"/api/orders/{number}/cancel", {"reason": "Cenário visual em banco descartável"})
    return records


def exercise(page, name, output, mode):
    records = seed_records(page, name)
    page.goto("/#visao-geral")
    for state in STATES:
        assert_status(page.locator(".overview-status"), state)
    assert_no_horizontal_scroll(page)

    page.goto("/#pedidos")
    indicator = page.locator(".order-counts")
    for state in STATES:
        assert_status(indicator, state)
    page.locator("#order-search").fill(name)
    for state, number in records.items():
        card = page.locator(f'#orders-list [data-order-number="{number}"]')
        assert_status(card, state)
        assert card.locator(".order-card-heading").evaluate("""(node) => {
          const name = node.querySelector("h2").getBoundingClientRect();
          const badge = node.querySelector(".commercial-status").getBoundingClientRect();
          return Math.min(name.right, badge.right) <= Math.max(name.left, badge.left) + 1 ||
            Math.min(name.bottom, badge.bottom) <= Math.max(name.top, badge.top) + 1;
        }""")
    expect(page.locator('#orders-list .order-card')).to_have_count(4)
    assert_no_horizontal_scroll(page)
    if output:
        page.locator("#page-orders").screenshot(path=output / f"{mode}-pedidos.png")

    for state, number in records.items():
        card = page.locator(f'#orders-list [data-order-number="{number}"]')
        card.get_by_role("button", name="Ver detalhes").click()
        details = page.locator("#order-dialog")
        assert_status(details, state)
        assert_no_horizontal_scroll(page, "#order-dialog")
        if output and state == "EM_PRODUCAO":
            details.screenshot(path=output / f"{mode}-detalhes.png")
        page.locator("#order-close").click()

    page.locator("#order-status").select_option("ENTREGUE")
    expect(page.locator("#orders-list .order-card")).to_have_count(1)
    assert_status(page.locator("#orders-list"), "ENTREGUE")
    page.goto("/#meus-orcamentos")
    for state, number in records.items():
        row = page.locator("#history-content tbody tr").filter(has_text=f"Nº {number:05}")
        assert_status(row, state)
    assert_no_horizontal_scroll(page)

    page.goto("/#clientes")
    page.locator("#customer-search").fill(name)
    page.locator("#customers-list .order-card").filter(has_text=name).get_by_role("button", name="Ver cadastro").click()
    customer = page.locator("#customer-dialog")
    assert_status(customer.locator(".order-facts"), "PENDENTE")
    customer.get_by_text("Histórico de orçamentos", exact=True).click()
    for state, number in records.items():
        assert_status(customer.locator(f'[data-order-number="{number}"]'), state)
    assert_no_horizontal_scroll(page, "#customer-dialog")
    page.locator("#customer-close").click()

    page.goto("/#producao")
    assert_status(page.locator("#production-metrics"), "EM_PRODUCAO")
    page.locator("#production-search").fill(name)
    queue = page.locator("#production-list")
    expect(queue.locator(".production-card")).to_have_count(1)
    assert_status(queue, "EM_PRODUCAO")
    queue.get_by_role("button", name="Ver detalhes da produção").click()
    assert_status(page.locator("#production-dialog"), "EM_PRODUCAO")
    assert_no_horizontal_scroll(page, "#production-dialog")
    page.locator("#production-close").click()

    page.locator("#assistant-launch").click()
    assistant = page.locator("#assistant-panel")
    for state, number in records.items():
        send(page, f"Abra o orçamento número {number}.")
        card = assistant.locator(".assistant-card").filter(has_text=name).last
        assert_status(card, state)
    send(page, "Qual é o primeiro pedido da fila de produção?")
    assert_status(assistant.locator(".assistant-card").filter(has_text="º na fila").last, "EM_PRODUCAO")
    send(page, "Mostre os orçamentos deste mês.")
    summary_cards = assistant.locator(".chat-row.assistant").last.locator(".assistant-card").filter(has_text=name)
    for state in STATES:
        assert_status(summary_cards, state)
    assert_no_horizontal_scroll(page, "#assistant-panel")
    assert page.locator('[data-commercial-status="PRONTO_PARA_ENTREGA"]').count() == 0


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("jar", type=Path)
    cli.add_argument("--engine", choices=("chromium", "webkit"), default="chromium")
    cli.add_argument("--channel")
    cli.add_argument("--output", type=Path)
    args = cli.parse_args()
    if args.output:
        args.output.mkdir(parents=True, exist_ok=True)
    with isolated_application(args.jar.resolve(strict=True)) as (url, user, password), sync_playwright() as runtime:
        with getattr(runtime, args.engine).launch(channel=args.channel) as browser:
            for width, height, label in ((320, 720, "mobile"), (1440, 900, "desktop")):
                with browser.new_context(base_url=url, viewport={"width": width, "height": height},
                                         is_mobile=width == 320, has_touch=width == 320) as context:
                    page = context.new_page()
                    login(page, user, password)
                    name = "Cliente Fictício de " + ("Mobilidade " if width == 320 else "Desktop ") + "SobrenomeMuitoCompridoParaValidar"
                    exercise(page, name, args.output, f"{args.engine}-{label}")
                    print(f"{args.engine} {width}×{height}: cores, rótulos, ícones, consultas, modais e assistente validados.", flush=True)


if __name__ == "__main__":
    main()
