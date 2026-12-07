# Changelog do Cronos

Mudanças de cada versão do Cronos (fork não oficial do Project Nox). O formato segue o [Keep a Changelog](https://keepachangelog.com/pt-BR/1.1.0/) e as versões seguem o [Versionamento Semântico](https://semver.org/lang/pt-BR/).

Cada versão tem uma tag `cronos-v<versão>` no GitHub. A release é montada a partir da seção da versão neste arquivo.

## 0.1.0-alpha.3

O primeiro build de release do Cronos, assinado com a chave própria do projeto.

**Atenção:** o app ganhou um identificador próprio (`io.github.thierrysuceli.cronos`). Ele instala como um app novo, ao lado da alpha 1 e da alpha 2, e não traz os dados delas. Para levar a biblioteca, faça um backup na versão antiga (Mais → Backup e restauração → Criar backup) e restaure na nova. A configuração do servidor do PC e da nuvem precisa ser feita de novo.

### Adicionado
- Traduzir o capítulo inteiro: segure o botão de tradução do capítulo e escolha "Traduzir o capítulo inteiro". A tradução roda em segundo plano, como um download, e o botão mostra a contagem de páginas.
  - Tocar no botão durante a tradução: "Abrir no leitor" (o leitor continua de onde parou) ou "Parar a tradução".
  - Também em Configurações → Tradução → "Traduzir o capítulo inteiro" e no botão da janela da nuvem.
- A janela da nuvem mostra quantas páginas o celular já traduziu.
- O app mostra a própria versão do Cronos em "Sobre".

### Mudado
- Pacotes da nuvem bem menores: os retalhos de limpeza vão em WebP em vez de PNG, cerca de um décimo do tamanho. Um capítulo de 34 páginas caiu de ~4,2 MB para ~0,4 MB.
- Se um capítulo muito longo ainda passar do limite da nuvem (4 MB), os retalhos vão com qualidade um pouco menor. Nunca sem eles: sem o retalho, parte do texto original continuaria aparecendo.
- "Relatar um problema" e "Sugerir uma melhoria", em "Sobre", abrem o repositório do Cronos, não o do Nox.

## 0.1.0-alpha.2

### Adicionado
- Traduções na nuvem: um capítulo traduzido vira um pacote pequeno que outras pessoas baixam em vez de traduzir de novo.
  - Ícone de nuvem na lista de capítulos, com o número de versões.
  - Escolher de quem usar, compartilhar a sua versão e remover a sua.
  - Sem tradução no celular, o leitor baixa sozinho a melhor versão da nuvem.
  - Endereço, senha e apelido em Configurações → Tradução → Traduções na nuvem.

## 0.1.0-alpha.1

Primeira alpha de teste do Cronos.

### Adicionado
- Servidor de OCR no PC: acha os balões, lê o texto, apaga a letra original e devolve a página limpa.
- Tradução ao vivo de capítulos online, página por página, enquanto você lê.
- Correção de diagramação em segundo plano, quando o modelo de layout do servidor termina.
- Diagramação que segue o formato do balão, com cor, contorno e fonte por tipo de balão.
- Logos e títulos difíceis de apagar ficam como estão, com a tradução numa legenda.
- Opção experimental "Mesclar letra com o desenho".
