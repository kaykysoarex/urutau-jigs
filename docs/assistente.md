# URUTAU AI administrativa

A assistente flutuante consulta os dados do painel e prepara operações para revisão. A conversa usa a sessão autenticada e é independente da interpretação no gerador com IA.

## Matriz de capacidades

| Domínio | Leitura | Escrita com confirmação | Limites |
| --- | --- | --- | --- |
| Clientes | Busca, estado, histórico, último registro, totais e WhatsApp | Cadastrar, alterar nome ou telefone, desativar, reativar e vincular registro histórico | Ambiguidades exigem nome mais preciso ou telefone. O painel oferece a revisão de duplicidades. |
| Orçamentos | Listas, períodos, linha a linha, tabela, total e maior valor | Criar rascunho, duplicar a partir de orçamento ou pedido e emitir um rascunho revisado | As listas da conversa são resumidas. Ações abrem o registro existente. |
| Rascunhos | Listar, recuperar e estimar, sempre pelo administrador atual | Criar, editar itens e observações, vincular cliente, transferir e descartar | A revisão pendente do gerador deve ser concluída antes da edição pela assistente. |
| Pedidos | Estado, atrasos, prazo, confirmação, entrega e eventos | Confirmar, cancelar, entregar e atualizar prazo ou observações nos estados permitidos | Operações abrangem um registro por proposta. Cancelamento pede justificativa. |
| Catálogo | Modelos ativos e inativos, gramaturas, cores e disponibilidade | Cadastrar, renomear, adicionar combinações e alterar estados de modelos e variantes | Gramaturas são inteiras em gramas. Até 100 combinações por proposta. No chat, indique exceções como “exceto 15g cor 03”. No painel, refine os pares pela prévia visual. |
| Preços | Valores padrão por modelo, valores por gramatura e divergências legadas | Alterar uma gramatura ou aplicar preços a todas as gramaturas dos modelos mencionados | Uma tabela por proposta. O cartão mostra o valor anterior, o novo e as combinações afetadas. |
| Configurações | Mínimo vigente de lojista | Alterar o mínimo | A configuração comercial disponível é o mínimo de lojista. |
| Documentos | Abrir, baixar e compartilhar PDF existente. Abrir prévia de rascunho. | Emissão definitiva depende da aprovação da proposta | O administrador controla o compartilhamento. |
| Indicadores gerenciais | Valor confirmado, ticket, recorrência, conversão por emissão, classificação, rankings, maior pedido e comparação de períodos. Resumo e prioridades da operação atual. | — | Usa os mesmos serviços do [dashboard](dashboard.md), em America/Sao_Paulo. |
| Produção | Fila FIFO, demandas e prazos, histórico de fabricação, produtividade e progresso provisório | Registrar lotes e corrigir lançamentos | As gravações exigem proposta e confirmação. A disponibilidade segue as regras de reconciliação. |
| Navegação | Abrir cliente, pedido, modelo, rascunho ou seção do painel | — | Atalhos apresentam os registros acessíveis pela sessão administrativa. |

Os relatórios exibem totais conforme a data do evento considerado, como emissão, confirmação ou entrega. Consultas resumidas exibem uma amostra e indicam a tela em que o administrador pode consultar os demais resultados. Distribuição individual de lotes, estoque, finanças e infraestrutura ficam fora das ferramentas.

## Ferramentas e parâmetros

O orquestrador interpreta a solicitação e chama um serviço Java específico. Os parâmetros de negócio são validados no servidor. Em solicitações compatíveis, a seleção de intenção é local. Quando necessário, o Gemini recebe vocabulário comercial limitado para selecionar um identificador previamente conhecido. A elaboração de itens reaproveita o interpretador híbrido e o catálogo dinâmico.

| Ferramentas | Parâmetros comerciais |
| --- | --- |
| `CUSTOMERS`, `CUSTOMER_HISTORY`, `CUSTOMER_CREATE`, `CUSTOMER_EDIT`, `CUSTOMER_ACTIVATE`, `CUSTOMER_LINK` | Nome ou telefone, ID resolvido localmente, estado, novo nome ou telefone, referência comercial |
| `RECORD`, `ORDERS`, `QUOTES`, `ORDER_CONFIRM`, `ORDER_CANCEL`, `ORDER_DELIVER`, `ORDER_TERMS` | Número, estado, intervalo, prazo, observação ou justificativa |
| `DRAFTS`, `DRAFT`, `DRAFT_CREATE`, `DRAFT_DUPLICATE`, `DRAFT_UPDATE`, `DRAFT_DISCARD`, `ISSUE` | UUID de rascunho do administrador, origem, cliente, variantes, quantidades e instrução |
| `CATALOG`, `PRODUCT_CREATE`, `PRODUCT_UPDATE` | Produto, gramaturas, códigos de cor, estado, nome e preços iniciais |
| `PRICES`, `PRICE_UPDATE`, `SETTINGS`, `SETTINGS_UPDATE` | Modelo, gramatura, tabela, valor decimal ou padrão vigente e mínimo em unidades |
| `INDICATORS` | Período na sessão, comparação equivalente, indicadores comerciais, rankings, resumo, atenção e operação atual. |
| `DEMAND`, `DEMAND_LINK` | Modelos, gramatura, cor, situação do prazo e referências a pedidos relacionados. Consultas e navegação de fabricação em modo de leitura. |
| `PRODUCTION_QUEUE`, `PRODUCTION_FIRST`, `PRODUCTION_DETAILS`, `PRODUCTION_LINK` | Filtro de prazo, pesquisa de cliente ou número de pedido quando aplicável. Consultas de leitura pelo [serviço de produção](producao.md). |
| `MANUFACTURING_REGISTER`, `MANUFACTURING_CORRECT` | Variante e quantidade por lote. Uma correção exige lote, revisão, quantidade final e justificativa. Propostas podem reunir várias variantes em uma única transação. |

## Confirmação e auditoria

Propostas ficam vinculadas à sessão e ao administrador. O cartão apresenta a operação, o registro, os valores aplicáveis e as consequências. A proposta expira em cinco minutos e é consumida quando confirmada ou cancelada. O endpoint de decisão aceita apenas o identificador e a escolha. O conteúdo aprovado permanece no servidor e as regras comerciais e versões são revalidadas na execução. A transação registra a correlação da operação junto com seus efeitos.

A migração V10 cria a auditoria compartilhada. O campo de origem identifica alterações da URUTAU AI e do painel de catálogo. Dados de contato completos e textos comerciais livres permanecem nos registros de negócio apropriados. A auditoria conserva identificadores, estados ou preços e o resultado. A V11 adiciona datas de criação e atualização para o catálogo. Registros legados sem data conhecida mantêm o campo da criação em branco.

Os endpoints da assistente exigem papel administrativo, cookie de sessão e CSRF para operações de escrita. As respostas usam `no-store`. A sessão mantém até 40 mensagens, aceita até 18 solicitações por minuto e limita cada mensagem a 1.000 caracteres. A seleção de ferramentas aceita apenas identificadores registrados. As requisições externas usam o timeout do adaptador. As operações comerciais não usam respostas brutas do provedor como código, SQL ou parâmetros de infraestrutura.

Na edição de preços, o Java resolve e valida modelos e gramaturas. A proposta absoluta para todas as gramaturas também atualiza o padrão da tabela selecionada. Aumentos e reduções relativos usam o preço vigente de cada gramatura. Gramaturas com preço divergente ou ausente precisam de um valor final explícito. Quando a solicitação menciona uma cor como escopo de alteração, a assistente pede modelo e gramatura. Se o catálogo mudar após a proposta, o administrador precisa revisar o alcance novamente.

## Exemplos

- “Cadastre um novo modelo chamado Isca Exemplo, com gramaturas de 10g, 15g e 20g, cores 01 até 06, preço de lojista R$ 19,00 e consumidor final R$ 30,00.”
- “Adicione a cor 10 em todas as gramaturas da Urunaja.”
- “Altere o preço de lojista da Urunaja para R$ 18,00 em todas as gramaturas.”
- “Altere apenas o preço da Urunaja de 10g.” Em seguida informe a tabela e o valor.
- “Qual é o preço de cada gramatura da Urumax G1?”
- “Aplique o mesmo preço a todas as gramaturas do Spinner.” Informe a tabela e o valor, ou indique que deseja usar o padrão vigente daquela tabela.
- “Qual foi o último pedido do Marcos?” e “Quanto ele já comprou?”
- “Duplique o orçamento número 00015.”
- “Mostre os pedidos em produção.”
- “Mostre a lista consolidada de fabricação.”
- “Quantas Urunaja preciso produzir?”, “Separe por gramatura.”, “E as cores de 10g?” e “Quais clientes pediram a cor 04?” podem ser enviadas em sequência.
- “Mostre as necessidades dos pedidos atrasados.” e “Abra a fabricação consolidada.”
- “Mostre os detalhes de fabricação do primeiro pedido.”
- “Fabriquei 3 Urunaja de 10g na cor 03 e 4 Spinner de 12g na cor 01.”
- “Quantas Urunaja de 10g foram fabricadas hoje?” e depois “Registre mais 2 da cor 03.”
- “Corrija meu último registro de 2 para 1 unidades” e depois “Motivo: contagem revisada.”
- “Mostre os registros que fiz hoje.” ou “Qual modelo teve maior produção neste mês?”
- “Quais pedidos possuem prazo para hoje?”
- “Como está minha empresa neste mês?” e “Compare as vendas deste mês com o mês passado.”
- “Qual é o meu ticket médio?” e “E para lojistas?”
- “Qual gramatura possui maior saída?” e “Quais são minhas prioridades hoje?”
