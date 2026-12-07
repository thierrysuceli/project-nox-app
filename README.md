# Cronos

Leitor de mangá, manhwa e webtoon para Android que **traduz os capítulos enquanto você lê**, com a ajuda de um servidor de OCR que roda no seu PC.

> [!IMPORTANT]
> **O Cronos é um fork não oficial do [Project Nox](https://github.com/ProjectNox-org/project-nox-app).** Ele não é afiliado, endossado nem mantido pela equipe do Project Nox. O nome "Nox" e a marca do Project Nox pertencem aos seus donos.
>
> Problemas e sugestões do Cronos devem ser relatados [aqui](https://github.com/thierrysuceli/project-nox-app/issues), **não** no repositório do Nox.

**Estado:** alpha de teste. Espere erros de tradução e de diagramação. O par mais testado é inglês → português, mas os outros idiomas do Nox continuam disponíveis.

## Diferenciais

Tudo o que o Project Nox já faz continua no Cronos. Estes são os acréscimos:

| Diferencial | O que muda para quem lê |
|---|---|
| **Tradução ao vivo** | Lê o capítulo online já traduzido, página por página, sem baixar antes |
| **Servidor de OCR no PC** | O trabalho pesado (achar balões, ler, apagar a letra) roda no PC, com placa de vídeo; o celular só mostra o resultado |
| **Limpeza com LaMa no PC** | Um modelo maior apaga a letra que fica em cima do desenho |
| **Correção em segundo plano** | A página aparece logo e se ajusta sozinha quando o modelo de layout termina |
| **Letra com a cara do original** | Cor, contorno e degradê da letra original, e fonte própria para grito, narração e onomatopeia |
| **Traduzir o capítulo inteiro** | Segurando o botão, o capítulo é traduzido em segundo plano, com a contagem de páginas no botão |
| **Traduções na nuvem** | Quem lê depois baixa a tradução pronta (~10 KB por página), sem OCR e sem tradutor |

## De onde vem

O Cronos parte do código do Project Nox, que por sua vez se baseia no Yomotsu, no Mihon/Tachiyomi, no Aniyomi e em outros projetos de código aberto (a lista completa está no [NOTICE](NOTICE)). Tudo o que o Nox já faz continua no Cronos. O que o Cronos acrescenta é a tradução ao vivo com servidor no PC e o compartilhamento de traduções.

A intenção é propor essas mudanças de volta ao Project Nox. O README original do Nox está guardado em [README-NOX.md](README-NOX.md).

## Como usar

### 1. Servidor no PC (Windows)

1. Baixe o repositório do servidor: [cronos-servidor](https://github.com/thierrysuceli/cronos-servidor).
2. Rode `Instalar-Servidor-OCR.bat` uma vez. Precisa de internet.
   - Ele baixa o Python, as bibliotecas e os modelos, direto das fontes originais.
   - Com placa NVIDIA usa CUDA. Sem ela, usa a placa de vídeo pelo DirectML ou o processador, que é mais lento.
3. Rode `Ligar-Servidor-OCR.bat` e deixe a janela aberta.
   - Na primeira vez, o Windows pergunta sobre o firewall: permita em "Redes privadas".

### 2. App no celular (Android 8 ou mais novo)

1. Baixe o APK da [página de releases](https://github.com/thierrysuceli/project-nox-app/releases).
   - Para a maioria dos celulares, use `Cronos-<versão>-arm64-v8a.apk`.
   - Ele instala ao lado do Nox oficial, sem substituí-lo.
   - Quem tem a alpha 1 ou a alpha 2: a partir da 0.1.0-alpha.3 o app tem identificador próprio e instala como um app novo. Faça um backup na versão antiga (Mais → Backup e restauração) e restaure na nova.
2. No app, vá em Configurações → Tradução → OCR e escolha "Servidor no PC".
3. Toque em "Procurar servidor no Wi-Fi" e digite a senha que aparece na janela do servidor.
4. Na lista de capítulos, toque no botão de tradução para ler traduzindo. Segure o botão para traduzir o capítulo inteiro.

### 3. Traduções na nuvem (opcional, só testadores)

Em Configurações → Tradução → Traduções na nuvem, preencha o endereço, a senha e um apelido. Por enquanto a nuvem é fechada: o endereço e a senha ficam com os testadores.

- Um ícone de nuvem marca os capítulos que já têm tradução compartilhada. Se houver mais de uma versão, você escolhe de quem usar.
- Para compartilhar, toque na nuvem do capítulo traduzido. Você pode atualizar ou remover a sua versão quando quiser.

## Versões

Cada versão tem uma tag `cronos-v<versão>` e uma release com os APKs assinados com a chave do Cronos. O que mudou em cada uma está no [CHANGELOG-CRONOS.md](CHANGELOG-CRONOS.md).

## Licença

- O Cronos segue a licença do Project Nox: **[AGPL-3.0-only](LICENSE)**. O código-fonte completo do app e do [servidor](https://github.com/thierrysuceli/cronos-servidor) está publicado.
- Os avisos de copyright e as licenças do Project Nox e dos projetos de base foram mantidos sem alteração: [NOTICE](NOTICE), [LICENSE-APACHE](LICENSE-APACHE) e [LICENSES/](LICENSES/). As modificações do Cronos estão descritas no fim do [NOTICE](NOTICE).
- As partes de terceiros mantêm suas próprias licenças.

### Modelos usados pelo servidor

Os modelos **não são redistribuídos** aqui. O instalador do servidor baixa cada um da fonte original, e cada um tem a sua licença.

| Uso | Modelo | Licença / observação |
|---|---|---|
| Achar balões | YOLO11 de segmentação ([mednasserallah/manga109-segmentation-bubble-onnx](https://huggingface.co/mednasserallah/manga109-segmentation-bubble-onnx)) | Treinado no Manga109: **só uso não comercial / acadêmico** |
| Máscara das letras | comic-text-detector ([mayocream/comic-text-detector-onnx](https://huggingface.co/mayocream/comic-text-detector-onnx)) | GPL-3.0 (projeto original de dmMaze) |
| Apagar letra sobre desenho | LaMa para mangá ([mayocream/lama-manga-onnx](https://huggingface.co/mayocream/lama-manga-onnx)) | Veja a página do modelo |
| Ler texto | PP-OCRv6 via [RapidOCR](https://github.com/RapidAI/RapidOCR) e [Kellenok/PP-OCRv6_manga](https://huggingface.co/Kellenok/PP-OCRv6_manga) | Apache-2.0 |
| Segunda leitura do japonês | manga-ocr-base-CPT-flex (muscgab), ONNX de [hon-lu](https://huggingface.co/hon-lu/manga-ocr-base-CPT-flex-onnx-fp16) | **CC BY-NC-SA 4.0: só uso não comercial** |
| Layout e ordem de leitura (opcional) | [koharu RF-DETR](https://huggingface.co/mayocream/koharu-layout-highres) | Apache-2.0. Derivado de modelo treinado no Manga109 (uso acadêmico). Gerado no próprio PC |
| Acesso de fora de casa | [cloudflared](https://github.com/cloudflare/cloudflared) | Apache-2.0 |

Por causa desses modelos, o conjunto **deve ser usado só de forma gratuita e não comercial**.

## Créditos

- **[Project Nox](https://github.com/ProjectNox-org/project-nox-app)**, a base do Cronos, e os seus colaboradores.
- Os projetos em que o Nox se baseia: [Yomotsu](https://github.com/kiritsuguxs/yomotsu), [Mihon](https://github.com/mihonapp/mihon) / Tachiyomi, [Aniyomi](https://github.com/aniyomiorg/aniyomi) e os demais listados no [NOTICE](NOTICE).
- Manga109 e Manga109-s; MangaSegmentation (Minshan Xie et al., CVPR 2025).
- PaddleOCR, RapidOCR, LaMa, comic-text-detector, RF-DETR e Koharu.

## Autores do Cronos

- Thierry ([@thierrysuceli](https://github.com/thierrysuceli)), dono do projeto.
- Claude (Anthropic), colaborador.

---

## English

**Cronos** is an **unofficial fork of [Project Nox](https://github.com/ProjectNox-org/project-nox-app)**, not affiliated with or endorsed by the Project Nox team. It adds live translation of manga/manhwa/webtoon chapters while reading, backed by an OCR server running on your PC, plus sharing of finished translations. Please report Cronos issues [here](https://github.com/thierrysuceli/project-nox-app/issues), not to Project Nox.

Cronos is licensed under **AGPL-3.0-only**, like Project Nox. All upstream copyright and license notices are kept intact in [NOTICE](NOTICE), [LICENSE-APACHE](LICENSE-APACHE) and [LICENSES/](LICENSES/); Cronos's changes are described at the end of [NOTICE](NOTICE). The original Project Nox README is kept in [README-NOX.md](README-NOX.md).
