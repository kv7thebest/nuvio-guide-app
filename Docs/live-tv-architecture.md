# TV ao vivo — mapa de integração (cmp-rewrite)

Este documento registra o primeiro incremento de implementação da aba **TV ao vivo** no Compose Multiplatform. A implementação deve consumir exclusivamente os addons instalados e habilitados no perfil ativo; não deve introduzir URL de provedor fixa nem playlist M3U estática.

## Arquivos existentes e responsabilidades

| Área | Arquivo | Papel observado |
|---|---|---|
| Enumeração das abas | `composeApp/src/commonMain/kotlin/com/nuvio/app/AppScreenTab.kt` | Enum `AppScreenTab` e conversões para a navegação nativa. |
| Navegação visual | `composeApp/src/commonMain/kotlin/com/nuvio/app/MainTabsDestination.kt` | Itens da barra clássica e da barra flutuante. |
| Conteúdo das abas | `composeApp/src/commonMain/kotlin/com/nuvio/app/AppShellComponents.kt` | `AppTabHost`, `AppTabState`, `AppTabRequests` e `AppTabActions`; o `when(tab)` instancia Home, Search, Library e Settings. |
| Estado/ativação e rotas | `composeApp/src/commonMain/kotlin/com/nuvio/app/MainAppContent.kt` | Estado de aba selecionada, reações a clique, integração com `NativeTabBridge` e montagem do destino principal. |
| Abas preservadas | `composeApp/src/commonMain/kotlin/com/nuvio/app/RootTabHost.kt` | Mantém estado e ciclo de vida das abas visitadas. |
| Navegação nativa | `composeApp/src/commonMain/kotlin/com/nuvio/app/core/ui/NativeTabBridge.kt` | Enum e ponte de seleção de abas nativas; deve receber o novo destino. |
| Manifestos/addons | `composeApp/src/commonMain/kotlin/com/nuvio/app/features/addons/AddonRepository.kt` | Estado dos addons instalados, habilitação por perfil e atualização dos manifestos. |
| Modelos de manifesto | `composeApp/src/commonMain/kotlin/com/nuvio/app/features/addons/AddonModels.kt` | `AddonManifest`, recursos, tipos, catálogos e hints. |
| Parser de manifesto | `composeApp/src/commonMain/kotlin/com/nuvio/app/features/addons/AddonManifestParser.kt` | Lê recursos/catálogos sem descartar campos desconhecidos do manifesto. |
| HTTP de addons | `composeApp/src/commonMain/kotlin/com/nuvio/app/features/addons/AddonHttpClient.kt` | Transporte HTTP já usado para buscar respostas dos addons. |
| Streams de VOD | `composeApp/src/commonMain/kotlin/com/nuvio/app/features/streams/StreamsRepository.kt` | Pipeline existente de busca/resolução de streams de conteúdo. Não assumir que seu token de VOD identifica canais ao vivo. |
| Modelo de stream | `composeApp/src/commonMain/kotlin/com/nuvio/app/features/streams/StreamModels.kt` | `StreamItem` e metadados de reprodução reutilizáveis quando compatíveis. |
| Parser de streams | `composeApp/src/commonMain/kotlin/com/nuvio/app/features/streams/StreamParser.kt` | Conversão de respostas Stremio para streams do app. |
| Player | `composeApp/src/commonMain/kotlin/com/nuvio/app/features/player/PlayerScreen.kt`, `PlayerScreenArgs.kt`, `PlayerScreenContent.kt` | Entrada e implementação do player existente. A integração deve encaminhar URL, headers e addon de origem sem criar outro player. |
| Rotas | `composeApp/src/commonMain/kotlin/com/nuvio/app/navigation/Routes.kt` | Rotas serializáveis e `PlayerRoute`; avaliar rota/estado de detalhe do canal sem conflitar com rotas existentes. |
| Build de teste | `.github/workflows/pr-full-debug-build.yml` | Já possui `workflow_dispatch` e executa `:androidApp:assembleFullDebug`, publicando o APK como artifact por 7 dias. Não é necessário duplicar o workflow. |

## Desenho do incremento funcional

1. **Descoberta dinâmica:** derivar a lista de provedores de `AddonRepository.uiState`, considerando apenas addons ativos com manifesto. Identificar suporte a TV por recursos `tv`, `channel` ou `channels` e por catálogos de tipo equivalente. Não excluir addons híbridos que também declarem `movie`/ `series`.
2. **Consulta Stremio:** para cada addon compatível, consultar o catálogo declarado usando o tipo e o ID reais do manifesto; obter metadados e depois solicitar `stream/{type}/{id}.json` usando o transporte/base URL daquele addon. Não presumir que todo canal use o mesmo tipo ou rota além do contrato declarado.
3. **Identidade isolada:** a identidade de item deve ser composta por addon + canal + evento/ID (por exemplo, `addonId|channelId|eventId`). Não deduplicar globalmente só por nome, URL ou título: addons diferentes podem fornecer streams diferentes para o mesmo canal.
4. **EPG tolerante:** aproveitar campos de programação/descrição realmente retornados pelo addon. Quando ausentes, exibir estado neutro e horário local formatado com APIs multiplataforma; ausência de EPG não pode impedir a listagem ou a reprodução.
5. **Interface:** nova aba em `AppScreenTab`, barra clássica/flutuante e ponte nativa; tela própria com busca e filtros Todos, addon e categoria. O conteúdo deve permanecer isolado por perfil e seguir o padrão de estado/ciclo de vida das outras abas.
6. **Reprodução:** encaminhar a stream selecionada ao player existente, preservar headers e metadados de origem e tentar streams alternativos do mesmo item em caso de falha, sem atravessar para outro canal/addon por colisão de identidade.
7. **Testes:** cobrir addons híbridos, recursos/catálogos alternativos, múltiplos addons com o mesmo canal, eventos distintos, ausência de EPG, resposta sem streams e fallback de reprodução.

## Licença e atribuição

Manter o arquivo `LICENSE` (GPL-3.0), avisos de copyright e créditos/atribuições existentes ao NuvioMedia/NuvioMobile. Novos arquivos derivados devem seguir a licença do projeto e não remover os créditos upstream.

## Escopo deste PR

Este PR é o incremento de mapeamento/contrato antes da alteração ampla da navegação e do player. Ele registra os pontos reais de extensão e evita duplicar infraestrutura já existente, especialmente o workflow manual de APK debug. A implementação funcional seguirá em commits incrementais sobre esta branch, com testes e build antes da integração.
