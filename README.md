# BR Easy Click

Automação de cliques por macro no Android (acessibilidade), focada em **produtividade**.

## Estado atual
- Modelos de macro/passo/condição/ação (`@Serializable`, `schemaVersion`)
- Bridge de acessibilidade (`AutomationBridge`) + `AutomationAccessibilityService`
- Engine com máquina de estados (IDLE/ARMED/RUNNING/COMPLETED/STOPPED/ERROR)
- Detecção de texto na árvore de acessibilidade (`TextFinder`)
- Execução de gesto com fallback: toque por coordenada, por texto e por centro do nó
- Intervalo global entre toques (padrão 700 ms) com presets no editor e no painel
- Repetição configurável: uma vez, N vezes, por um tempo ou até parar
- Regra "Se..." com espera da condição, várias ações por ramo, senão e ações Parar/Voltar ao início
- Edição de rotina que preserva a ordem: abre preenchida, salva no mesmo lugar e mostra os passos de dentro da regra
- Editor de regra persistente: editar condições, ações do "se" e do "senão" (inclusive trocar o tipo e marcar pontos na tela) com aplicação imediata — girar a tela ou ir capturar não perde nada
- Desfazer alterações e aviso "Salvar alterações?" ao sair; rotina marcada como "em edição" na lista
- Passos com ids únicos (migração e carga reparam ids repetidos), evitando editar um passo e mudar outro
- Caminhos por id verificados em toda edição: caminho antigo não altera o passo errado
- Captura por toque estilo autoclicker: cada toque na tela vira um ponto exato
- Overlay flutuante com marcadores, contador de ações e ocultação durante a execução
- Rascunho único compartilhado entre o editor e o painel flutuante (persistente)
- Onboarding de permissões (Acessibilidade, Overlay, Notificações, Bateria)
- Contador diário/limites (Free/Paid) e anúncio recompensado integrado
- Build em API 36 (Android 16) e CI gerando APK debug + AAB assinado

## Modelo (confirmado)
- **Free:** 5 macros salvas, 5 execuções/dia + 5 por vídeo recompensado (máx. 2/dia) = teto 15/dia.
- **Paid:** 20 macros, execuções ilimitadas.
- **Foco:** apps nativos de produtividade. **Jogos não são alvo** (bloqueio por categoria quando detectável).

## Decisões técnicas
- Pacote: `com.breasyclick`
- UI: XML/Views (MVP)
- `targetPackage` obrigatório na macro
- Coordenadas percentuais (`xPct/yPct`) para portabilidade de tela
- Bridge desacoplada do Service (testável)
- Polling híbrido (poll + wakeup por evento de acessibilidade)
- Logs locais apenas (sem envio), com limpeza pelo usuário

## Privacidade / Política
- O serviço de acessibilidade é usado para executar macros criadas pelo usuário.
- O app não coleta nem envia conteúdo de tela.
- Logs podem conter texto lido da tela para depuração e ficam apenas no dispositivo.

## Build e publicação
- O CI em `.github/workflows/android-apk.yml` roda testes unitários e gera o APK debug.
- Com os secrets `KEYSTORE_*` configurados, também gera o AAB assinado para o Play.
- Passo a passo de assinatura, secrets e checklist do Play em [RELEASE.md](RELEASE.md).

## Play Store (pendências de processo)
- Preencher o formulário de declaração de Acessibilidade justificando: “automação por macro definida pelo usuário em apps de produtividade”.
- Justificar `FOREGROUND_SERVICE_SPECIAL_USE` no Play Console conforme o uso real.
- Publicar política de privacidade.
- Ads rewarded: MVP usa recompensa client-side; SSV é fase 2 (backend).
- Billing/assinatura PRO real, UMP/consentimento e tela de privacidade ficam para o Lote B.

## Referências estudadas
- Azx8788/AutoClicker (referência de motor/overlay; **sem LICENSE no repo** — não copiar código)
- Samo-samo/LibreTap (**GPL-3.0** — não copiar código)
- nucjag/emias_clicker (referência de conceito texto→ação; sem LICENSE visível)
