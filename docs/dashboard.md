# Visão geral

O painel reúne o desempenho comercial de um período e a situação operacional atual. O mês em curso é o período inicial. Os dados são consultados sob demanda, com áreas de carregamento independentes. O aplicativo informa quando perde conexão e limpa os dados do painel.

Na **Visão geral**, **Comercial** abre com o valor confirmado, os indicadores, a evolução, os status e a conversão. Use **Comparar períodos** para ver a base anterior e as diferenças. O detalhe do gráfico pode ser selecionado por toque ou pelos botões Anterior e Próximo.

**Produção** mostra a fila ativa, os vencimentos, o primeiro pedido e a maior demanda, com atalhos para a FIFO e a fabricação consolidada. **Análises** reúne rankings, clientes, tabelas comerciais, atividades e o Resumo inteligente. Escolha uma categoria no ranking para mudar entre modelos, gramaturas, cores, combinações e clientes. O período selecionado é compartilhado entre Comercial e Análises. Abra **Precisa da sua atenção** em qualquer aba para acessar os avisos e seus registros.

## Períodos e comparação

Os filtros são Hoje, Ontem, Esta semana, Este mês, Mês anterior, Últimos 30 dias, Últimos 90 dias, Este ano e Personalizado. As datas são inclusivas na interface. As consultas convertem a data civil de America/Sao_Paulo para limites UTC semiabertos e cortam o dia em andamento no horário da consulta. A semana começa na segunda-feira. O intervalo personalizado termina até hoje e pode abranger até cinco anos.

A comparação começa no dia equivalente da semana, mês ou ano anterior para os períodos correntes. Os demais intervalos usam os dias imediatamente anteriores. A comparação entre meses completos usa cada mês completo. Para períodos em andamento, a comparação usa o mesmo número de dias e horário local quando disponíveis e termina no último dia do período anterior caso ele seja mais curto.

A diferença é o valor atual menos o anterior. A variação percentual é a diferença dividida pelo valor anterior, multiplicada por 100. Para a conversão, a diferença absoluta aparece em pontos percentuais. Um valor anterior igual a zero tem diferença absoluta, mas sem variação percentual. Ticket e conversão aparecem como indisponíveis quando seus denominadores estão vazios. As setas indicam direção.

## Fórmulas e universos

| Indicador | Critério |
| --- | --- |
| Valor confirmado | Soma dos valores originais de pedidos comercialmente confirmados e não cancelados, pela confirmação. Inclui os pedidos entregues. |
| Pedidos confirmados | Contagem desses pedidos. |
| Iscas comercializadas | Soma das unidades originais desses pedidos. |
| Ticket médio | Valor confirmado dividido pela quantidade desses pedidos, com duas casas decimais. |
| Orçamentos emitidos | Todos os orçamentos emitidos no período, pela data de emissão. |
| Clientes novos | Cadastros criados no período. |
| Clientes recorrentes | Clientes vinculados com um pedido vigente no período e pelo menos dois pedidos vigentes até o fim do recorte. Um cadastro pode ser novo e recorrente no mesmo período. |
| Conversão | Orçamentos da população emitida que hoje têm pedido confirmado não cancelado, divididos por todos os orçamentos emitidos no período. |
| Valor pendente | Soma dos totais dos orçamentos da população emitida que aguardam confirmação. |
| Participação por classificação | Pedidos da classificação original divididos pelo total de pedidos confirmados no período. A seção também informa unidades e valores de cada tabela. |

A conversão e o gráfico de status mostram a situação atual dos orçamentos da população emitida. Uma confirmação posterior ao período conta para a conversão daquela emissão. Um cancelamento posterior tira o registro do numerador e o mantém na população. O gráfico conta uma vez cada orçamento, inclusive quando ele deu origem a um pedido. Os atalhos aplicam o estado correspondente na página de destino.

O gráfico de evolução agrupa por dia, semana ou mês, com zeros nos intervalos sem movimentação. A seleção automática favorece dias até 45 dias de período, semanas até 182 e meses acima disso. O agrupamento diário manual está disponível até 366 dias e o semanal até 731. Valores monetários e agregações são calculados pelo Java e pelo banco. A seleção do ponto no gráfico muda a leitura exibida.

Os rankings mostram cinco itens por página. Produtos são agrupados pelo identificador do modelo ou variante e pelos atributos históricos da dimensão. Quando o mesmo modelo tem várias descrições históricas no período, o ranking exibe a primeira por ordenação alfabética e abre o cadastro pelo identificador. Clientes cadastrados são agrupados por ID. Cada orçamento sem vínculo fica separado e tem atalho para seu registro. Alterações de preço e tabela mínima preservam os valores e a classificação dos documentos emitidos.

## Operação e assistente

A central de produção considera a fila FIFO inteira. O card usa os serviços de produção e consolidação para identificar prazos, primeiro pedido e maior demanda ativa. A central de atenção mostra alertas atuais de prazos, propostas pendentes, modelos com preços incompletos ou divergentes em gramaturas ativas e rascunhos ainda abertos do administrador autenticado.

Atividades recentes mostram até dez movimentos registrados em orçamentos, pedidos e nas auditorias de clientes e catálogo. Alterações legadas sem registro disponível não aparecem. Os eventos trazem data, horário, autor quando registrado e atalhos para a área correspondente.

O botão **Gerar análise gerencial** prepara o resumo a partir de regras no Java. Ele reúne compras, comparação, produtos mais vendidos, recorrência, demanda atual e prioridades. As consultas gerenciais da assistente flutuante compartilham os serviços do painel e podem manter o último período explícito na sessão. O [catálogo de capacidades da assistente](assistente.md) traz exemplos.

As rotas autenticadas estão em /api/dashboard. As respostas usam Cache-Control: no-store. O resumo depende de ação explícita. As consultas gerenciais do painel não enviam dados para Gemini. A versão usa as configurações existentes do Railway.

Em **Produção**, a produtividade usa um período operacional próprio. Os totais de hoje, da semana e do mês seguem America/Sao_Paulo. A média usa todos os dias do intervalo selecionado, inclusive dias sem registro. As correções atualizam a produção líquida na data original do lote e permanecem no histórico com sua própria data. As barras por modelo e por dia representam fabricação registrada. O progresso provisório depende do saldo elegível da fila atual. Consulte as [regras de fabricação e reconciliação](producao.md).
