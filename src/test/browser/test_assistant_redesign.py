"""Valida interface, composição, histórico e propostas da assistente flutuante."""
import argparse
import re
from pathlib import Path
import sys

from playwright.sync_api import expect, sync_playwright

sys.dont_write_bytecode = True
from test_assistant_admin import decide, send
from test_bulk_colors import isolated_application, login
from test_orders import issue


def check_panel(page):
    assert page.locator("#assistant-panel").evaluate("""panel => {
        const box = panel.getBoundingClientRect();
        const form = panel.querySelector("form").getBoundingClientRect();
        const view = visualViewport;
        return panel.scrollWidth <= panel.clientWidth + 1 && box.left >= view.offsetLeft - 1 &&
            box.right <= view.offsetLeft + view.width + 1 && box.top >= view.offsetTop - 1 &&
            form.bottom <= view.offsetTop + view.height + 1 && form.top < form.bottom;
    }""")
    assert page.locator("#assistant-scroll").evaluate("node => node.scrollWidth <= node.clientWidth + 1")


def capture(page, output, label, moment):
    if output:
        page.screenshot(path=output / f"{label}-{moment}.png")


def open_panel(page):
    with page.expect_response(lambda response: response.url.endswith("/api/assistant")
                              and response.request.method == "GET"):
        page.locator("#assistant-launch").click()
    expect(page.locator("#assistant-title")).to_be_focused()
    expect(page.locator("#assistant-feedback")).to_be_empty()


def exercise(page, name, mobile, output, label):
    launch = page.locator("#assistant-launch")
    panel = page.locator("#assistant-panel")
    field = page.locator("#assistant-message")
    submit = page.locator("#assistant-send")
    scroller = page.locator("#assistant-scroll")
    log = page.locator("#assistant-log")
    quote = issue(page, name)["number"]
    page.goto("/#producao")
    open_panel(page)
    expect(panel).to_have_attribute("data-mode", "mobile" if mobile else "desktop")
    expect(page.locator("#assistant-context")).to_have_text("Produção")
    expect(page.locator("#assistant-empty")).to_contain_text("Como posso ajudar?")
    expect(page.locator(".assistant-suggestion")).to_have_count(3)
    expect(submit).to_be_disabled()
    check_panel(page)
    capture(page, output, label, "inicio")
    with page.expect_response("**/api/assistant/messages"):
        page.get_by_role("button", name="Consultar fabricação consolidada").click()
    expect(log).to_contain_text("Nenhuma isca demandada")
    field.fill("Mostre a fila de produção.")
    if mobile:
        field.evaluate("node => node.setSelectionRange(node.value.length, node.value.length)")
        field.press("Enter")
        assert field.input_value().endswith("\n")
        field.fill("Mostre a fila\n de produção.")
        page.evaluate("""() => {
            Object.defineProperty(visualViewport, "height", { configurable: true, value: 300 });
            Object.defineProperty(visualViewport, "offsetTop", { configurable: true, value: 60 });
            visualViewport.dispatchEvent(new Event("resize"));
        }""")
        expect(page.locator("body")).to_have_class(re.compile(r"\bkeyboard-open\b"))
        check_panel(page)
        capture(page, output, label, "teclado-simulado")
        page.evaluate("""() => {
            delete visualViewport.height;
            delete visualViewport.offsetTop;
            visualViewport.dispatchEvent(new Event("resize"));
        }""")
    else:
        field.evaluate("node => node.setSelectionRange(node.value.length, node.value.length)")
        field.press("Shift+Enter")
        assert field.input_value().endswith("\n")
        field.fill("Mostre a fila\n de produção.")
        assert panel.evaluate("dialog => !dialog.matches(':modal') && dialog.getBoundingClientRect().width === 440")

    held = []
    hold = "**/api/assistant/messages"
    page.route(hold, lambda route: held.append(route))
    with page.expect_request(hold):
        submit.click() if mobile else field.press("Enter")
    expect(page.locator("#assistant-feedback")).to_have_text("Consultando informações…")
    expect(page.locator(".assistant-activity")).to_be_visible()
    expect(submit).to_be_disabled()
    page.locator("#assistant-form").evaluate("form => form.requestSubmit()")
    assert len(held) == 1
    with page.expect_response(hold):
        held[0].continue_()
    page.unroute(hold)
    expect(field).to_have_value("")
    expect(page.locator("#assistant-empty")).to_be_hidden()
    expect(log).to_contain_text("Fila ativa")
    expect(log.locator(".chat-row.admin").last).to_have_text("Mostre a fila de produção.")
    page.get_by_role("button", name="Minimizar").click()
    expect(panel).to_be_hidden()
    expect(launch).to_be_focused()
    page.goto("/#pedidos")
    open_panel(page)
    expect(page.locator("#assistant-context")).to_have_text("Pedidos")
    expect(log).to_contain_text("Fila ativa")
    if not mobile:
        page.get_by_role("link", name="Visão geral", exact=True).click()
        expect(panel).to_be_visible()
        expect(page.locator("#assistant-context")).to_have_text("Visão geral")

    send(page, f"Cancele o orçamento número {quote} porque revisão de teste.")
    proposal = log.locator(".assistant-proposal").last
    expect(proposal).to_have_class("assistant-card assistant-proposal destructive")
    expect(proposal).to_contain_text("Resultado")
    expect(proposal.locator("time")).to_be_visible()
    capture(page, output, label, "confirmacao")
    decide(page, "Cancelar")
    expect(log).to_contain_text("Proposta cancelada.")
    assert page.request.get(f"/api/orders/{quote}").json()["commercial"]["status"] == "PENDENTE"
    send(page, f"Cancele o orçamento número {quote} porque revisão de teste.")
    existing = page.request.get("/api/assistant").json()[-1]["proposal"]["id"]
    page.once("dialog", lambda native: native.accept())
    with page.expect_response(lambda response: response.url.endswith("/api/assistant")
                              and response.request.method == "DELETE"):
        page.get_by_role("button", name="Nova conversa").click()
    expect(page.locator("#assistant-empty")).to_be_visible()
    csrf = page.request.get("/csrf").json()
    assert page.request.post(f"/api/assistant/proposals/{existing}/decision",
        headers={csrf["headerName"]: csrf["token"]}, data={"confirm": True}).status == 409

    response = (
        "Pedido revisado. **Consulte os valores**.\n\n"
        "- 3 iscas\n- R$ 81,00\n\n"
        "| Modelo | Valor |\n| --- | --- |\n| Jig Peixinho | R$ 81,00 |\n\n"
        "[Abrir Pedidos](#pedidos) [Externo](https://example.test/) <b>texto literal</b>\n\n"
        + "\n\n".join(f"Detalhe {number}. " + "ReferênciaComercialSemEspaços" * 7 for number in range(10))
    )
    messages = [{"role": "admin", "text": "Mensagem de teste."},
                {"role": "assistant", "text": response}]
    page.route(hold, lambda route: route.fulfill(json=messages))
    field.fill(("Uma mensagem longa\n" * 60)[:1000])
    assert len(field.input_value()) == 1000
    assert 44 <= field.evaluate("node => node.getBoundingClientRect().height") <= 113
    submit.click()
    expect(log.locator("strong")).to_have_text("Consulte os valores")
    expect(log.locator("table tbody")).to_contain_text("R$ 81,00")
    expect(log.locator(".assistant-copy ul li")).to_have_count(2)
    expect(log.get_by_role("link", name="Abrir Pedidos")).to_have_attribute("href", "#pedidos")
    expect(log.get_by_role("link", name="Externo")).to_have_count(0)
    expect(log).to_contain_text("<b>texto literal</b>")
    expect(log.locator("b")).to_have_count(0)
    expect(field).to_have_value("")
    geometry = scroller.evaluate("node => ({height: node.scrollHeight, visible: node.clientHeight, top: node.scrollTop, following: assistantUi.follow})")
    assert geometry["height"] > geometry["visible"] and geometry["height"] - geometry["visible"] - geometry["top"] <= 2, geometry
    scroller.evaluate("node => node.scrollTop = 160")
    scroller.evaluate("node => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))")
    saved_top = scroller.evaluate("node => node.scrollTop")
    messages.extend([{"role": "admin", "text": "Outra pergunta."}, {"role": "assistant", "text": "Outro resultado."}])
    field.fill("Outra pergunta.")
    submit.click()
    expect(log).to_contain_text("Outro resultado.")
    assert abs(scroller.evaluate("node => node.scrollTop") - saved_top) <= 2
    check_panel(page)
    scroller.evaluate("node => node.scrollTop = 0")
    capture(page, output, label, "conversa")
    page.unroute(hold)
    page.keyboard.press("Escape")
    expect(panel).to_be_hidden()
    expect(launch).to_be_focused()

    if mobile:
        page.goto("/#novo-orcamento")
        expect(page.locator("#manual-layout")).to_be_visible()
        position = 260
        page.wait_for_function("target => document.documentElement.scrollHeight - window.innerHeight >= target", arg=position)
        page.evaluate("target => window.scrollTo(0, target)", position)
        page.wait_for_function("target => Math.abs(window.scrollY - target) <= 1", arg=position)
        open_panel(page)
        assert page.locator("html").evaluate("node => getComputedStyle(node).overflowY === 'hidden'")
        page.locator("#assistant-close").click()
        page.wait_for_function("target => Math.abs(window.scrollY - target) <= 1", arg=position)


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("jar", type=Path)
    cli.add_argument("--engine", choices=("chromium", "webkit"), default="chromium")
    cli.add_argument("--channel")
    cli.add_argument("--output", type=Path)
    args = cli.parse_args()
    if args.output:
        args.output.mkdir(parents=True, exist_ok=True)
    with isolated_application(args.jar.resolve(strict=True)) as (url, username, password), sync_playwright() as runtime:
        with getattr(runtime, args.engine).launch(channel=args.channel) as browser:
            for mobile, viewport in ((True, {"width": 320, "height": 720}), (False, {"width": 1440, "height": 900})):
                profile = runtime.devices["iPhone 13" if args.engine == "webkit" else "Pixel 7"] if mobile else {}
                options = {**profile, "viewport": viewport, "base_url": url, "reduced_motion": "reduce", "service_workers": "block"}
                with browser.new_context(**options) as context:
                    if mobile:
                        context.add_init_script('Object.defineProperty(navigator, "standalone", {value: true});')
                    page = context.new_page()
                    login(page, username, password)
                    mode = "mobile" if mobile else "desktop"
                    exercise(page, "Cliente fictício " + mode, mobile, args.output, f"{args.engine}-{mode}")
                    print(f"{args.engine} {mode}: layout, teclado, continuidade, segurança e propostas validados.", flush=True)


if __name__ == "__main__":
    main()
