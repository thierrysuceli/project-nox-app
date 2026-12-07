# Cronos (alpha de teste)

O Cronos é um fork **não oficial** do [Project Nox](https://github.com/ProjectNox-org/project-nox-app). Ele traduz capítulos de mangá, manhwa e webtoon enquanto você lê, com a ajuda de um servidor que roda no seu PC.

> **Não é afiliado ao Project Nox.** Este fork existe só para testes. A ideia é propor depois essas mudanças ao Project Nox. Problemas do Cronos devem ser relatados aqui, não no repositório do Nox.

**Estado:** alpha. Espere erros de tradução e de diagramação. O par principal testado é inglês → português, mas os outros idiomas continuam disponíveis.

## O que muda em relação ao Nox

- **Servidor de OCR no PC:** acha os balões, lê o texto, apaga a letra original e devolve a página limpa para o celular.
- **Tradução ao vivo:** as páginas são traduzidas na hora em que você chega nelas.
- **Correção em segundo plano:** a página aparece logo e depois se ajusta sozinha, quando o modelo de layout termina.
- **Diagramação:** o texto segue o formato do balão, com cor, contorno e degradê da letra original e fonte diferente para grito, narração e onomatopeia.
- **Logos e títulos difíceis de apagar** ficam como estão, com a tradução numa legenda pequena.
- **Opção experimental** "Mesclar letra com o desenho", desligada por padrão.
- **Traduções na nuvem:** um capítulo traduzido vira um pacote pequeno, só com texto, posições e retalhos de limpeza, que outras pessoas baixam em vez de traduzir de novo.
  - Um ícone de nuvem marca os capítulos que já têm tradução compartilhada.
  - Se houver mais de uma versão, você escolhe de quem usar.
  - Quem compartilha escolhe um apelido e pode remover a própria versão.
  - Por enquanto a nuvem é fechada: o endereço e a senha ficam com os testadores. Preencha em Configurações → Tradução → Traduções na nuvem.

## Como testar

### 1. Servidor no PC (Windows)

1. Baixe o repositório do servidor: [cronos-servidor](https://github.com/thierrysuceli/cronos-servidor).
2. Rode `Instalar-Servidor-OCR.bat` uma vez. Precisa de internet.
   - Ele baixa o Python, as bibliotecas e os modelos, direto das fontes originais.
   - Com placa NVIDIA usa CUDA. Sem ela, usa a placa de vídeo pelo DirectML ou o processador, que é mais lento.
3. Rode `Ligar-Servidor-OCR.bat` e deixe a janela aberta.
   - Na primeira vez, o Windows pergunta sobre o firewall: permita em "Redes privadas".

### 2. App no celular (Android)

1. Instale o APK da [página de releases](https://github.com/thierrysuceli/project-nox-app/releases) deste repositório.
   - Para a maioria dos celulares, use o arquivo `Cronos-<versão>-arm64-v8a.apk`.
   - Ele instala ao lado do Nox oficial, sem substituí-lo.
   - Quem tem a alpha 1 ou a alpha 2: a partir da 0.1.0-alpha.3 o app tem identificador próprio e instala como um app novo. Faça um backup na versão antiga (Mais → Backup e restauração) e restaure na nova. Depois, a versão antiga pode ser desinstalada.
2. No app, vá em Configurações → Tradução → OCR e escolha "Servidor no PC".
3. Toque em "Procurar servidor no Wi-Fi" e digite a senha que aparece na janela do servidor.

## Versões

Cada versão tem uma tag `cronos-v<versão>` e uma release com os APKs assinados. O que mudou em cada uma está no [CHANGELOG-CRONOS.md](CHANGELOG-CRONOS.md).

## Licença

- O código do app segue a licença do Project Nox: **AGPL-3.0-only**. Veja `LICENSE` e `NOTICE`, que não foram alterados.
- As partes de terceiros mantêm suas próprias licenças, listadas em `LICENSES/`.

## Modelos usados pelo servidor

Os modelos **não são redistribuídos** aqui. O instalador baixa cada um da fonte original, e cada um tem a sua licença.

| Uso | Modelo | Licença / observação |
|---|---|---|
| Achar balões | YOLO11 de segmentação ([mednasserallah/manga109-segmentation-bubble-onnx](https://huggingface.co/mednasserallah/manga109-segmentation-bubble-onnx)) | Treinado no Manga109: **só uso não comercial / acadêmico** |
| Máscara das letras | comic-text-detector ([mayocream/comic-text-detector-onnx](https://huggingface.co/mayocream/comic-text-detector-onnx)) | GPL-3.0 (projeto original de dmMaze) |
| Apagar letra sobre desenho | LaMa para mangá ([mayocream/lama-manga-onnx](https://huggingface.co/mayocream/lama-manga-onnx)) | Veja a página do modelo |
| Ler texto | PP-OCRv6 via [RapidOCR](https://github.com/RapidAI/RapidOCR) e [Kellenok/PP-OCRv6_manga](https://huggingface.co/Kellenok/PP-OCRv6_manga) | Apache-2.0 |
| Segunda leitura do japonês | manga-ocr-base-CPT-flex (muscgab), ONNX de [hon-lu](https://huggingface.co/hon-lu/manga-ocr-base-CPT-flex-onnx-fp16) | **CC BY-NC-SA 4.0: só uso não comercial** |
| Layout e ordem de leitura (opcional) | [koharu RF-DETR](https://huggingface.co/mayocream/koharu-layout-highres) | Apache-2.0. Derivado de modelo treinado no Manga109 (uso acadêmico). Gerado no próprio PC com `exportar_layout.py` |
| Acesso de fora de casa | [cloudflared](https://github.com/cloudflare/cloudflared) | Apache-2.0 |

Por causa desses modelos, o conjunto **deve ser usado só de forma gratuita e não comercial**.

## Autores do Cronos

- Thierry ([@thierrysuceli](https://github.com/thierrysuceli)), dono do projeto.
- Claude (Anthropic), colaborador.

## Créditos

- [Project Nox](https://github.com/ProjectNox-org/project-nox-app), e os projetos em que ele se baseia: Mihon e Tachiyomi.
- Manga109 e Manga109-s; MangaSegmentation (Minshan Xie et al., CVPR 2025).
- PaddleOCR, RapidOCR, LaMa, comic-text-detector, RF-DETR e Koharu.
