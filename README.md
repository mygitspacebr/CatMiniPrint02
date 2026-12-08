# Cat Mini Print

App Android (Kotlin, sem Android Studio) para imprimir nas mini impressoras
térmicas "Cat Printer" via Bluetooth Low Energy: modelos MXW01, GB01, GB02,
GB03, MX05, MX06 e MX10, entre outros da mesma família.

## Recursos

- Buscar impressoras por Bluetooth LE e conectar (a impressora aparece
  como MXW01, GB01 etc.).
- Imprimir **texto** (renderizado com a fonte do sistema, com acentos).
- Imprimir **foto/imagem** da galeria (conversão para 1 bit com dithering
  Floyd-Steinberg).
- Imprimir **QR Code** (gerado com ZXing).
- **Impressão em lote**: fila com textos, imagens e QR Codes, impressos
  em sequência com avanço de papel entre os itens.
- **Rotação** da impressão: 0°, 90°, 180° ou 270°.
- Seleção de modelo (o MX10 usa comandos de avanço de papel de 2 bytes;
  os demais usam 1 byte).

## Como funciona (protocolo)

As impressoras falam BLE no serviço `0xae30`, característica de dados
`0xae01`. Os pacotes seguem o formato `51 78 CMD 00 LEN_LO LEN_HI DATA
CRC8 FF`, com CRC-8 (poli 0x07) calculado somente sobre o campo DATA.
Cada linha de imagem tem 384 pixels (48 bytes), 1 bit por pixel, com os
bits de cada byte invertidos. O app envia o modo de imagem, as sequências
de "lattice", as linhas da imagem e o avanço de papel no final.

Referências do protocolo (engenharia reversa pública):
- Biblioteca Thermal_Printer, de bitbank2 (Larry Bank).
- Projeto Cat-Printer, de NaitLee.

## Compilação (GitHub Actions, sem Android Studio)

1. Envie todos os arquivos deste projeto para o repositório
   `mygitspacebr/CatMiniPrint02`, branch `main`.
2. Adicione o arquivo `.github/workflows/build-apk.yml` pelo site do
   GitHub (o Muse GitHub App não consegue criar arquivos de workflow
   pela API).
3. Cada push dispara a Action "Build APK". O APK fica em
   Actions > Artifacts > `app-debug-apk` (`app-debug.apk`).
4. Instale o APK no celular, ligue a impressora, abra o app, toque em
   "Buscar impressora", escolha a MXW01 e toque em "Conectar".

## Teste

O teste real precisa da impressora física por perto: o app não consegue
imprimir sem ela. Comece imprimindo um texto curto; se sair em branco
ou falhar, confira no registro do app as mensagens de conexão e tente
outro modelo no seletor (algumas variantes mudam pequenos detalhes
do protocolo).

### v2.0 — o protocolo certo para a MXW01

A v1.1 conectava, mas a MXW01 continuava sem imprimir nada — nem o
avanço de papel funcionava. A causa eram dois problemas:

1. **A MXW01 fala outro protocolo.** As impressoras GB01/GB02/GT01/
   MX05 usam pacotes `51 78` com os dados na característica AE01. A
   MXW01 (família V5X, como a JK01) usa pacotes `22 21`, comandos
   diferentes (densidade `A2`, início `A9`, fim `AD`) e os dados de
   imagem na característica AE03, com os bits em LSB-first. O app
   mandava pacotes `51 78` e a impressora simplesmente ignorava tudo.
   A v2.0 implementa o protocolo V5X (referência: projeto
   inkless-pocket-cat, verificado no aparelho) para a MXW01 e mantém
   o protocolo antigo para os outros modelos.
2. **Os UUIDs do Bluetooth estavam com um dígito errado** (`...9a34fb`
   em vez de `...9b34fb`), o que impedia o app de encontrar o serviço
   da impressora. Corrigido na v2.0.

Antes de imprimir na MXW01, **pressione o botão da impressora para
acordá-la**. O teste "Testar avanço de papel" imprime linhas em
branco (não existe comando de avanço nesse protocolo).

### v2.1 — conexão BLE em ordem

A v2.0 ainda não imprimia. Revisando o código, achei mais dois
problemas reais na conexão, que podem explicar o silêncio total:

1. **O app pedia o MTU e a descoberta de serviços ao mesmo tempo.**
   O Android descarta a segunda operação quando as duas são pedidas
   juntas — então a descoberta podia nunca acontecer e o app nunca
   encontrava o serviço da impressora, mesmo com o Bluetooth ligado.
   Agora o MTU é pedido primeiro e a descoberta só começa quando ele
   responde (com uma segunda chance após 2 s se ele não responder).
2. **A confirmação de início de impressão podia se perder** entre a
   thread do Bluetooth e a thread da impressão. Agora os sinalizadores
   são compartilhados corretamente entre as duas.
3. **O tamanho dos blocos de dados passa a usar o MTU confirmado**
   (antes assumia 185; agora começa em 23, o padrão, e sobe para 180
   quando a impressora confirma o MTU maior).

### v2.2 — respostas da impressora no Android 12 e anteriores

A v2.1 também não imprimiu. Achei o problema: o app só tratava as
respostas da impressora pela função que só existe a partir do
Android 13. No Android 12 e anteriores, o sistema chama outra
função (sem o valor da notificação), que o app não tratava — então
as respostas (confirmação de início, confirmação de impressão,
firmware, serial) nunca chegavam ao app. O app mandava os comandos,
esperava 5 s por uma confirmação que nunca vinha e desistia.

Agora as duas funções existem e mandam para o mesmo tratamento.
O registro também passa a mostrar a versão do Android do celular
na conexão, para facilitar o diagnóstico.

### v2.3 — ícone, bateria, menu, odômetro, backup e avanço de papel

- **Ícone novo:** rosto de gato em traços brancos sobre azul, baseado
  na imagem enviada (vetor gerado a partir do desenho original).
  Ícone adaptativo (qualquer formato de máscara do launcher).
- **Bateria:** a carga (%) aparece no canto superior esquerdo da tela
  inicial, abaixo do nome do app. Vem da resposta de status A1 da
  impressora; até a primeira resposta, mostra "--%".
- **Menu (três pontinhos, canto superior direito):** Odômetro, Backup
  (Exportar / Importar), Ajuda e Sobre.
- **Odômetro:** total impresso em metros, com duas casas decimais
  (ex.: 0,00m). Conta 0,127 mm por linha a 200 DPI, incluindo os
  avanços de papel. O valor fica guardado no aparelho.
- **Backup:** exporta o total impresso para um arquivo JSON e importa
  de volta, para troca de celular.
- **Ajuda:** tela com todas as funções do app e como usá-las.
- **Sobre:** logo, nome, versão, "Criação: Ricardo Barabas",
  "Código: Muse IA" e "© 2026–[ano corrente]" (o ano final é dinâmico).
- **Avançar papel +3 mm:** botão na tela inicial que avança 3 mm por
  toque (24 linhas). Não há botão de recuar: a impressora não tem
  comando nem mecanismo para voltar o papel — o papel só anda para
  frente.

### v2.4 — botão Voltar e chave fixa de assinatura

- **Botão Voltar:** seta para a esquerda no canto superior esquerdo,
  ao lado do nome da tela, em Odômetro, Backup, Ajuda e Sobre. Volta
  para a tela inicial.
- **Chave fixa de assinatura (debug):** todo build passa a ser assinado
  com a mesma chave, guardada em `app/debug.keystore.b64` (a API do
  GitHub não aceita arquivo binário, por isso a chave vai em base64 e
  o workflow a decodifica antes do build). Com isso, o APK novo
  instala por cima do anterior sem precisar desinstalar.
  Atenção: a v2.3 foi assinada com uma chave gerada na hora pelo
  servidor do GitHub, diferente desta — então a v2.4 ainda precisa
  de uma desinstalação da v2.3 antes de instalar. Da v2.4 em diante,
  as atualizações instalam por cima. Antes de desinstalar, use o
  Backup para salvar o total impresso e importe de volta depois.

### v2.5 — nome do backup e avanço de papel exato

- **Nome do arquivo de backup:** agora sai como
  `CatMiniPrint-BKP-aaaammdd-hhmmss.json` (exemplo:
  `CatMiniPrint-BKP-20261206-193045.json`), com a data e a hora da
  exportação, para não sobrescrever backups anteriores.
- **Avanço de papel +3 mm corrigido:** antes o botão andava 16 mm no
  total — os 3 mm pedidos mais ~13 mm de um avanço extra que a
  impressora faz sozinha ao fim de todo trabalho de impressão
  (disparado pelo comando AD de finalizar; a ferramenta de referência
  avisa que desconectar cedo "corta esse avanço"). Descontar linhas
  não resolveria, porque o extra (13 mm) é maior que os 3 mm pedidos.
  Agora só o botão de avanço manda as linhas sem o AD final, então o
  papel anda só os 3 mm. Impressões normais, teste de avanço e lote
  continuam com o AD como antes.

### v2.6 — botão de avanço volta como na v2.4

- **Avanço de papel +3 mm revertido:** a correção da v2.5 não
  funcionou — sem o AD a impressora não imprime as linhas em branco
  (o botão não fazia nada; ela só imprime as linhas quando o trabalho
  é finalizado com o AD). O botão volta a funcionar como na v2.4
  (impressão normal com AD), avançando 16 mm no total: os 3 mm
  pedidos mais os ~13 mm do avanço extra de fim de impressão da
  impressora. O nome do arquivo de backup da v2.5 foi mantido.

### v2.10 — DotMatrix Mono

- **Nova fonte DotMatrix Mono:** entra no menu drop down de tipo de
  fonte (agora são sete opções). É uma fonte matricial de pontos
  redondos, inspirada nas impressoras matriciais dos anos 1980
  (Epson FX-80), e a mais forte e legível das três matriciais do app:
  deposita bem mais tinta que a Doto peso 900 e que a 8Pin Matrix.
  Vale para a impressão de texto e para os textos do lote.
- **Licença aberta (OFL 1.1):** é do projeto DotMatrix
  (github.com/Gissio/font_DotMatrix). O workflow baixa o arquivo
  `DotMatrixMono-Regular.ttf` de uma versão fixada desse repositório
  (commit 41362e6e1caed4938a54dd6f6b9b305956e0d07c) para
  `app/src/main/assets/fonts/`, junto com as outras fontes. O workflow
  precisa do passo "Download fonts" atualizado (arquivo
  `build-apk-v210.yml`); sem ele o app compila, mas a DotMatrix Mono
  cai para a Padrão.

### v2.9 — Doto mais forte

- **Doto com peso 900:** os pontos da Doto ficavam muito pequenos
  depois de impressos (peso 500). A Doto é uma fonte variável, então
  o peso subiu para 900, o máximo — os pontos ficam bem maiores e o
  texto mais visível, sem perder o desenho redondo. Não precisa de
  arquivo novo nem de mudar o workflow: o peso é um ajuste do mesmo
  arquivo. Vale para todos os tamanhos de letra.

### v2.8 — tipo de fonte e tamanhos menores

- **Tipo de fonte:** menu drop down na tela inicial, com Padrão,
  Roboto, Roboto Mono, Doto, DotGothic16 e Courier Prime. Vale para
  a impressão de texto e para os textos do lote. Padrão e Roboto são
  a mesma fonte no celular (a padrão do sistema é a Roboto).
- **Tamanhos menores:** o menu de tamanho da fonte ganha 2 mm,
  2,5 mm e 3 mm (agora vai de 2 mm a 45 mm). O padrão continua 5 mm.
  A Doto fica mais parecida com uma impressora matricial de verdade
  com a letra de 2,5 mm (tamanho 10 CPI das matriciais).
- **Como as fontes chegam no app:** Doto, DotGothic16 e Courier Prime
  são fontes gratuitas (licença OFL) baixadas pelo workflow, de uma
  versão fixada do repositório Google Fonts, para
  `app/src/main/assets/fonts/` antes do build. O workflow precisa do
  passo "Download fonts" (arquivo `build-apk-v28.yml`); sem ele o app
  compila, mas as fontes baixadas caem para a Padrão. Roboto e Roboto Mono
  são do próprio Android e não precisam de arquivo.

- **Hodômetro:** o menu e a tela passam a usar "Hodômetro" em vez de
  "Odômetro" (só o nome visível mudou; por dentro continua igual).
- **Tamanho da fonte do texto:** menu drop down na tela inicial, com
  a altura da letra na impressão: 5 mm, 8 mm, 12 mm, 18 mm, 25 mm,
  35 mm e 45 mm (máximo). A altura é medida na letra (como o "A") e
  não depende da densidade da tela do celular — antes era fixa em
  36 sp, o que dava uns 5,5 mm no Moto G20; o padrão continua 5 mm.
- **Alinhamento do texto:** menu drop down na tela inicial, com
  Esquerda, Centro e Direita. Vale para a impressão de texto e para
  os textos do lote.
- **Ajuda:** texto atualizado com o Hodômetro, o tamanho da fonte e
  o alinhamento; fonte da tela de Ajuda aumentada de 14 sp para
  16 sp (uns 15% a mais).

## Licença

Código escrito do zero para este projeto. O protocolo usado é documentado
publicamente nas referências acima.
