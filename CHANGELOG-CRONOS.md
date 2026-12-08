# Changelog do Cronos

Mudanças de cada versão do Cronos (fork não oficial do Project Nox). O formato segue o [Keep a Changelog](https://keepachangelog.com/pt-BR/1.1.0/) e as versões seguem o [Versionamento Semântico](https://semver.org/lang/pt-BR/).

Cada versão tem uma tag `cronos-v<versão>` no GitHub. A release é montada a partir da seção da versão neste arquivo.

## 0.1.0-alpha.5

Duas correções vindas de páginas reais. Nenhuma das duas foi vista rodando num aparelho antes desta versão; a segunda foi conferida só na geometria de uma página de teste.

### Corrigido
- Quando o tradutor principal falha e o tradutor reserva assume, a página deixava de ser traduzida inteira se uma única fala voltasse igual ao original (um nome, uma interjeição). Agora o app fica com o que o reserva traduziu.
- Quando o texto não cabe seguindo o contorno do balão, ele é montado num retângulo de reserva. Esse retângulo era a caixa em volta do balão inteiro, e em balões irregulares (um canto estreito, um balão cortado pela borda do quadro) o texto passava da parede. Agora é o maior retângulo que cabe dentro do contorno. Na página de teste, os 11 retângulos antigos passavam da parede (de 18 a 62 px); com o novo, 1 passa, por 3 px.

### Observações
- Nos balões que caem nesse retângulo de reserva a letra pode ficar menor, porque o espaço de dentro do contorno é menor que a caixa inteira.

## 0.1.0-alpha.4

Encaixe do texto traduzido dentro dos balões. As mudanças foram medidas em capítulos reais antes de entrar.

### Mudado
- O texto traduzido fica centralizado onde o texto original estava, na vertical e na horizontal, em vez de no centro calculado do balão. Em dois capítulos de teste, as falas com o centro mais de 10% fora caíram de cerca de 25% para cerca de 13%.
- Em balões compostos (dois balões grudados, reentrâncias, balões vizinhos cortados), o texto fica no trecho do balão onde o original estava e deixa de invadir o balão vizinho. No capítulo de teste, as páginas com texto saindo do balão caíram de 10 para 4 em 29.
- A letra fica maior quando o balão tem espaço: as margens de segurança, que eram somadas várias vezes, viraram uma só.

### Servidor do PC
- Dois balões grudados lado a lado, que eram lidos como um só e saíam com as duas falas misturadas, agora são separados. Atualize o servidor ([cronos-servidor](https://github.com/thierrysuceli/cronos-servidor)) para ter essa parte.

### Observações
- O novo encaixe do contorno vale para páginas traduzidas a partir desta versão. Capítulos já traduzidos (no aparelho ou baixados da nuvem) mantêm o contorno antigo até serem traduzidos de novo; a centralização e o tamanho da letra valem para todos.
- Testado em mangá paginado. Em webtoon (tira longa) estas mudanças ainda não foram medidas.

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
