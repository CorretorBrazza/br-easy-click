# Publicação — BR Easy Click

Checklist do Lote A (pronto para gerar o AAB assinado) e pendências do Lote B.

## 1. Criar a chave de upload

No seu computador (não no repositório):

```bash
keytool -genkeypair -v \
  -keystore upload-keystore.jks \
  -alias breasyclick \
  -keyalg RSA -keysize 2048 -validity 10000
```

Guarde o `.jks` e as senhas em local seguro. Perder a chave impede atualizações no Play.

## 2. Configurar os secrets no GitHub

Em **Settings → Secrets and variables → Actions**:

| Nome | Conteúdo |
| --- | --- |
| `KEYSTORE_BASE64` | saída de `base64 -w0 upload-keystore.jks` |
| `KEYSTORE_PASSWORD` | senha do keystore |
| `KEY_ALIAS` | alias usado no `keytool` (ex.: `breasyclick`) |
| `KEY_PASSWORD` | senha da chave |

Variáveis opcionais (Settings → Variables):

| Nome | Conteúdo |
| --- | --- |
| `ADMOB_APP_ID` | App ID real do AdMob (`ca-app-pub-...~...`) |
| `ADMOB_REWARDED_UNIT_ID` | unidade recompensada real (`ca-app-pub-.../...`) |

Sem os secrets de assinatura o CI gera somente o APK de debug. Com eles, gera também
`br-easy-click-release-aab` (AAB assinado) para enviar ao Play Console.

## 3. Rodar o build

Faça o push na `main` (ou use **Actions → Android CI → Run workflow**). Baixe o AAB
em **Artifacts**. O APK de debug continua disponível para testes rápidos.

## 4. Play Console — antes de enviar

- [ ] Conta de desenvolvedor verificada e taxa paga.
- [ ] Criar o app, enviar o AAB em **Produção → Criar nova versão**.
- [ ] Preencher **Ficha da loja** (nome, descrição, ícone 512×512, capturas).
- [ ] **Classificação de conteúdo** e **Público-alvo** (app de produtividade, não é jogo).
- [ ] **Segurança dos dados**: declarar que textos lidos na tela ficam no aparelho.
- [ ] **Política de privacidade** publicada (URL obrigatória).
- [ ] **Declaração de acessibilidade**: explicar que o serviço executa as rotinas
      criadas pelo próprio usuário; anexar vídeo demonstrando o uso.
- [ ] **Justificativa do foreground service** `specialUse`: painel flutuante de
      automação iniciado pelo usuário.
- [ ] **Anúncios**: declarar que o app contém anúncios e configurar o UMP/consentimento
      (Lote B) para usuários da UE.
- [ ] Teste interno fechado: contas pessoais novas podem exigir 12 testadores por 14 dias.

## 5. Lote B (pendente)

- Billing/assinatura PRO real (o `BillingManager` existe, mas ainda não está ligado).
- UMP/consentimento do Google e mensagens de privacidade.
- Tela de privacidade dentro do app e exclusão de dados.
- Formulários e textos definitivos do Play Console.
