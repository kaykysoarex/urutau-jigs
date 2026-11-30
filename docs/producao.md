# Produção na versão 0.3.7

A página **Operacional → Produção** mostra as necessidades de fabricação dos pedidos comercialmente confirmados que continuam em produção. A página **Pedidos** mantém as ações comerciais. Use **Abrir em Pedidos** nos detalhes da fila para acompanhar, cancelar ou registrar a entrega pelo fluxo existente.

## Fila FIFO

A fila é derivada de `commercial_order`, `commercial_quote` e `commercial_quote_item`. Cada pedido ativo corresponde ao orçamento confirmado, com identificador próprio no cadastro comercial. A condição de entrada é o estado `CONFIRMADO` e a ausência de entrega. Pendentes, cancelados e entregues ficam no histórico correspondente.

O banco calcula a posição com `ROW_NUMBER()` sobre a data original de confirmação e, em caso de empate, sobre o número do pedido, ambos crescentes. Pesquisa, filtros de prazo e paginação são aplicados depois dessa ordenação. A posição continua sendo a da fila completa. Os pedidos anteriores à atualização entram automaticamente na mesma ordem.

As consultas são de leitura. A fila não cria registros próprios. Os indicadores e a página de resultados usam uma leitura consistente. O horário de confirmação exibido usa o mesmo mapeamento de datas da página Pedidos.

## Prazo e indicadores

A referência comercial é **America/Sao_Paulo**. Um prazo anterior à data local está atrasado. A data atual vence hoje. Os dois dias corridos seguintes aparecem como prazo próximo. Os demais prazos futuros estão dentro do prazo. Um campo vazio aparece como **Sem prazo definido**.

O cadastro comercial oferece uma data prevista sem tipo específico de prazo. Produção apresenta essa informação como **prazo comercial previsto**. Alertas e filtros preservam o FIFO. Os indicadores contam pedidos ativos, iscas demandadas, pedidos atrasados, próximos e vencendo hoje, e identificam o primeiro pedido. As iscas demandadas são a soma dos itens dos pedidos ativos.

## Lista de fabricação

Os detalhes usam as descrições comerciais gravadas na emissão. O servidor consolida linhas repetidas da mesma combinação e descrição dentro do pedido. A lista mantém modelo, gramatura e cor históricos e sinaliza a disponibilidade atual sem alterar os registros originais. Os valores comerciais são os gravados na emissão.

## Fabricação consolidada

Alterne entre **Fila FIFO** e **Fabricação consolidada** na própria página Produção. A consolidação usa a mesma consulta de elegibilidade e agrupa os itens por identificador do modelo, identificador da variante, gramatura e cor históricas. Linhas repetidas somam suas unidades. Quando o nome do modelo muda, os itens continuam agrupados pelo identificador. O cartão usa a descrição do pedido mais antigo no recorte e informa os nomes históricos quando há mais de um. A disponibilidade vem do catálogo atual.

Os indicadores do recorte mostram pedidos distintos, iscas demandadas, modelos, combinações e as lideranças por demanda. Ao filtrar por modelo, gramatura, cor, situação de prazo ou disponibilidade, o painel indica também o total da fila completa. A pesquisa consulta os nomes histórico e atual do modelo, o cliente, o número do pedido, a gramatura e a cor. A ordenação pode usar nome, quantidade, gramatura, cor ou a posição do pedido mais antigo da combinação.

**Ver pedidos** consulta as origens da combinação no mesmo recorte. Cada linha indica cliente, número, unidades, confirmação, posição FIFO e prazo. A soma de todas as páginas corresponde ao subtotal consultado. Os identificadores de pedido, orçamento e variante podem ser usados para futuras operações de fabricação. Nesta etapa, as unidades representam demanda comercial.

Os totais são calculados em Java a partir de uma consulta agrupada por pedido e combinação na mesma transação de leitura. A API pagina modelos e pedidos relacionados em blocos de 12. Os saldos de fabricação são da variante na fila completa, inclusive ao aplicar filtros comerciais à lista.

## Registro e correções

Em **Fabricação consolidada**, expanda o modelo e use **Registrar fabricação** na combinação. Digite a quantidade ou use os atalhos de 5, 10, 20 e 50. A prévia calcula os valores anterior, novo e acumulado no servidor. Confirme para gravar. O limite é a demanda ativa da variante menos o saldo disponível do grupo atual. Uma combinação desativada pode ser fabricada enquanto aparece na demanda elegível.

Em **Histórico de fabricação**, use os filtros para localizar o lançamento. **Ver lote e correções** abre a sequência original e permite registrar uma correção com justificativa. Uma correção aplica somente a diferença. Zero estorna toda a quantidade do lote. Correções para cima exigem capacidade disponível e ficam bloqueadas em lotes retidos para reconciliação. Cada revisão preserva o lançamento e as revisões anteriores.

### Saldo e reconciliação

O saldo fabricado histórico é a soma de lançamentos e correções. A disponibilidade considera apenas lotes posteriores à mais recente primeira saída de um pedido confirmado da variante, por entrega ou cancelamento. Um lote guarda o identificador do evento de saída vigente no momento do registro.

Quando um pedido sai, os lotes válidos anteriores ficam em reconciliação. A tela sinaliza possível excedente quando a soma supera a demanda atual. O destino dessas unidades ainda não é conhecido. A variante com saldo retido fica bloqueada para novos registros até uma futura reconciliação ou até que correções justificadas de erros comprovados levem esse saldo a zero. Uma nova confirmação não libera unidades retidas. O cancelamento de um orçamento que nunca foi confirmado não afeta o saldo.

A porcentagem provisória é o saldo disponível dividido pela demanda ativa, arredondado para baixo, quando existe demanda e a situação permite. A fila conserva a ordem comercial. Cada lote tem um identificador próprio, permitindo relacioná-lo futuramente a diversos itens de pedidos. A disponibilidade indica quantidade elegível para futura distribuição sem transições automáticas de status.

### Persistência e concorrência

A migração Flyway V13 cria três tabelas. `manufacturing_operation` registra identidade idempotente, assinatura do conteúdo, autor, origem e instante UTC. `manufacturing_entry` preserva variante, modelo, gramatura e cor, evento de saída, quantidade anterior, nova, diferença e justificativa. A correção referencia o lote original e tem uma revisão própria. `manufacturing_guard` serializa lançamentos, correções e transições comerciais que afetam demanda. O bloqueio é transacional e compartilhado entre instâncias.

Uma proposta com várias variantes grava todos os lançamentos juntos. A confirmação revalida capacidade e prévia ou revisão. Repetir a mesma tentativa e conteúdo devolve o resultado gravado. Se a resposta se perder, use **Consultar tentativa** antes de repetir. O navegador guarda apenas o identificador pendente na sessão local e os endpoints exigem acesso administrativo. O registro fica indisponível offline.

Os tipos de auditoria são `MANUFACTURING_REGISTER` e `MANUFACTURING_CORRECT`. A tela e a URUTAU AI usam os mesmos serviços de gravação. O esquema inicia com o histórico vazio.

## Atualização e acesso

O módulo atualiza ao abrir a página, ao voltar para ela e a cada 30 segundos enquanto a aba está visível. **Atualizar fila** consulta a versão atual sob demanda. Perda de conexão usa o fluxo do PWA e falhas de consulta mostram indisponibilidade. O PWA guarda somente os recursos públicos já definidos por sua lista de cache.

`GET /api/production` retorna indicadores e até 12 pedidos por página. `GET /api/production/{number}` retorna os detalhes de um pedido ativo. Ambos exigem autenticação administrativa e usam `Cache-Control: no-store`. As confirmações, cancelamentos, prazos e entregas continuam sendo gravações dos serviços comerciais com seus controles de acesso e histórico.

`GET /api/production/consolidated` retorna indicadores e modelos paginados. `GET /api/production/consolidated/orders` recebe variante, gramatura e cor históricas, além dos mesmos filtros, e retorna pedidos em ordem FIFO. As respostas são autenticadas e usam `Cache-Control: no-store`. A aba ativa é atualizada periodicamente e o painel indica indisponibilidade quando a consulta falha.

A URUTAU AI usa os mesmos serviços Java para fila, demanda consolidada, prazos e pedidos relacionados. Consultas sucessivas podem manter os identificadores do modelo e o recorte da conversa. Consulte a [matriz da assistente](assistente.md).
