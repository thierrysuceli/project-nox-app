<p align="center">
  <img src="https://raw.githubusercontent.com/ProjectNox-org/.github/main/assets/brand/nox-emblem.webp" alt="Emblema oficial do Project Nox" width="96" />
</p>

<h1 align="center">Project Nox App</h1>

> **Esta é a branch de teste do Cronos**, um fork não oficial e sem vínculo com o Project Nox, feito para testar a tradução ao vivo com servidor de OCR no PC. Veja [CRONOS.md](CRONOS.md).

<p align="center">
  Leitor unificado e de código aberto para <strong>mangás, animes e light novels</strong> no Android.<br />
  Unified open-source reader for <strong>manga, anime, and light novels</strong> on Android.
</p>

<p align="center">
  <strong>Distribuição oficial 100% gratuita</strong> · Não pague por instalações ou atualizações oferecidas como serviço oficial do projeto.
</p>

<p align="center">
  <a href="#-português-brasil">🇧🇷 Português (Brasil)</a> ·
  <a href="#-english">🇺🇸 English</a> ·
  <a href="https://github.com/ProjectNox-org/project-nox-app/releases">Baixar no GitHub / Releases</a>
</p>

---

## 🇧🇷 Português (Brasil)

O Project Nox está em desenvolvimento ativo.

### O que é o Project Nox?

O **Project Nox** é um aplicativo Android gratuito e de código aberto que reúne três ecossistemas de leitura e reprodução em uma única experiência, cada um com sua biblioteca, organização e reprodutor dedicados:

- **Mangás, manhwas, manhuas e quadrinhos:** extensões compatíveis com o ecossistema Mihon/Tachiyomi, leitura local (`.cbz`, `.zip`, `.rar`, `.pdf`, `.epub`), modos paginado e webtoon, downloads e tradução integrada.
- **Animes:** extensões compatíveis com o ecossistema Aniyomi/Yūzōnō, player de vídeo nativo, seleção de qualidade/faixas de áudio e legendas, downloads offline e transmissão via Google Cast.
- **Light novels e web novels:** plugins compatíveis com o padrão LNReader, leitura personalizável, importação/exportação em EPUB, leitura em voz alta (TTS) e tradução automática.

O aplicativo é desenvolvido como fork do [**Yomotsu**](https://github.com/kiritsuguxs/yomotsu), que unifica a base do [**Mihon**](https://github.com/mihonapp/mihon), do [**Aniyomi**](https://github.com/aniyomiorg/aniyomi) e o suporte a light novels.

### Como baixar e instalar

1. Acesse a página oficial de [**Releases do Project Nox App**](https://github.com/ProjectNox-org/project-nox-app/releases) e escolha a versão disponível mais recente *(versões de teste podem estar marcadas como `Pre-release`)*.
2. Baixe o pacote adequado para o seu aparelho:
   - **Universal (recomendado para a maioria das pessoas):** se você não sabe qual é a arquitetura do seu dispositivo, escolha o arquivo **Universal**, que reúne todas as arquiteturas suportadas em um APK maior.
   - **ARM64 (`arm64-v8a`):** alternativa menor para a grande maioria dos celulares e tablets Android modernos.
   - **Demais arquiteturas (`armeabi-v7a`, `x86_64`, `x86`):** disponíveis para aparelhos ARM de 32 bits, dispositivos x86 ou emuladores conforme compatibilidade.
3. No Android, autorize a instalação de aplicativos por fontes desconhecidas para o navegador ou gerenciador de arquivos utilizado e abra o arquivo `.apk`.

- **Requisitos mínimos:** **Android 8.0 (API 26)** ou superior.
- **Integridade:** cada release oficial acompanha hashes SHA-256 em `SHA256SUMS.txt` para conferência antes da instalação.
- **Atualizações:** as assinaturas digitais precisam coincidir entre versões. Se você instalou anteriormente uma compilação local de debug com outra chave, faça um backup da biblioteca antes de migrar para um pacote oficial.
- **Recomendação:** mantenha backups locais periódicos antes de atualizar o aplicativo, especialmente em versões de desenvolvimento ou BETA.

### Principais funcionalidades

#### Mangás

- Leitor paginado e modo webtoon/rolagem contínua, além de suporte a arquivos locais incluindo CBZ, PDF e EPUB.
- Biblioteca organizada por categorias, agrupamento dinâmico, filtros por status/idioma/fonte e mesclagem de obras entre múltiplas fontes.
- Gerenciamento de downloads em fila com persistência em segundo plano.
- Compatibilidade com extensões no padrão Mihon/Tachiyomi (catálogos Protobuf `index.pb` e JSON).
- OCR e tradução automática integrados diretamente no leitor e no pós-download.

#### Animes

- Player nativo baseado em `libmpv`, com controles de velocidade, faixas de áudio e legendas.
- Biblioteca separada, histórico e fila de downloads própria para episódios.
- Compatibilidade com extensões no padrão Aniyomi/Yūzōnō.
- Transmissão para telas compatíveis via Google Cast e controles de reprodução em tela expandida.

#### Novels

- Leitor dedicado com ajustes de tipografia, margens, espaçamento, temas de leitura e rolagem contínua ou paginada.
- Compatibilidade com plugins no formato LNReader (incluindo catálogos `index.pb` e `plugins.min.json`).
- Detecção automática de idioma por capítulo e tradução automática integrada com alternância entre texto traduzido e original.
- Leitura local e offline (conforme suporte da obra baixada, cache ou modelos locais), síntese de voz (TTS) e importação/exportação em EPUB.

#### Nox AutoTranslate

- **Reconhecimento automático de texto (OCR):** detecção e leitura de textos em páginas de mangá com motores locais/offline (`AUTO_SMART`, ML Kit, PaddleOCR/DBNet quando suportado pela arquitetura) e provedores OCR online opcionais configurados pelo usuário.
- **Tradução de mangás e novels:** suporte a motores locais offline (Google ML Kit mediante download de pacotes de idiomas), serviços gratuitos online (Google Tradutor e MyMemory) e APIs externas que requerem credenciais ou chaves próprias configuradas pelo usuário (Google Gemini, Groq Cloud, DeepL, Azure AI Translator, DeepSeek, LibreTranslate e endpoints compatíveis com OpenAI/Ollama/OpenRouter).
- **Tradução offline:** disponível no leitor e nas configurações com gerenciador de pacotes locais, respeitando bloqueio estrito contra envio externo quando ativado.
- **Remoção de texto e diagramação automática:** remoção de texto em balões/caixas com reconstrução visual (OpenCV e inpainting quando disponível) e ajuste automático de fonte, centralização e quebra de linha.
- **Processamento em segundo plano:** fila persistente com retomada automática por checkpoints e controle adaptativo de paralelismo com proteção térmica e de memória.

#### Personalização

- **Estilos de interface independentes:** escolha entre **Nox**, **Mihon**, **Komikku**, **Yōkai** e **Tadami** sem vincular o layout à paleta de cores.
- **Temas e paletas de cores:** modos claro/escuro/AMOLED, suporte a cores dinâmicas do sistema (Monet) e dezenas de paletas pré-configuradas.
- **Planos de fundo personalizados:** fundos cósmicos e shaders animados, ilustrações estáticas e importação de imagens próprias em **PNG** e **GIF**.
- **Organização da biblioteca:** modos de grade (incluindo grade densa), lista única opcional, categorias por mídia, tags/badges configuráveis e agrupamento dinâmico.

#### Discord Rich Presence

- Exibição de atividade de leitura, reprodução e navegação para mangás, animes (com pausa do cronômetro quando o player é pausado), novels e telas do aplicativo.
- Controles granulares de privacidade para ocultar obras +18 (NSFW), respeitar o Modo Incógnito e controlar exibição de título, progresso e capas com enquadramento 1:1.
- Fluxo de conexão via OAuth2 PKCE e suporte opcional a endpoint/bridge RPC autorizado configurado pelo próprio usuário.

#### Telegram

- **Telegram Cloud:** backup e restauração de capítulos/obras no seu próprio chat ou grupo com tópicos, usando cliente TDLib e suporte auxiliar via Bot API.
- **Telegram Drive:** área em configurações para enviar, listar, baixar e gerenciar backups e arquivos armazenados no chat configurado.
- **Telegram Extension:** integração como fonte interna para navegar e ler obras publicadas em canais e tópicos compatíveis configurados pelo usuário.

#### Gamificação e perfil

- **XP, níveis e streak:** acompanhamento local de capítulos lidos, episódios assistidos, sequência de dias ativos e evolução de nível.
- **Conquistas e estatísticas:** catálogo amplo de conquistas desbloqueáveis por raridade/categoria e tela de estatísticas de leitura e reprodução.
- **Nox Showcase:** perfil local personalizável com nome, bio, avatar, banner, conquistas em destaque e exportação do cartão em imagem **PNG**.
- **Feed e descoberta:** aba de descoberta com carregamento paginado das fontes ativas e opção de fixar seções personalizadas (Recentes, Populares e Buscas Salvas).

### Extensões e plugins

- **Sem conteúdo hospedado:** o Project Nox é exclusivamente um aplicativo cliente e não hospeda, distribui nem armazena obras de terceiros.
- **Zero repositórios pré-configurados:** nenhum catálogo de extensões é instalado automaticamente e nenhum repositório externo vem pré-ativado no aplicativo.
- **Liberdade de escolha:** você decide manualmente quais repositórios ou arquivos `.apk`/plugins compatíveis deseja adicionar em **Navegar → Extensões** (suporte aos padrões Mihon/Tachiyomi, Aniyomi/Yūzōnō e LNReader, em Protobuf `.pb` ou JSON).
- Caso deseje utilizar os catálogos mantidos pela organização, confira os repositórios listados na seção **Projetos relacionados**.

### Privacidade e código aberto

- **Armazenamento local:** biblioteca, progresso, histórico, preferências e backups ficam armazenados no próprio dispositivo sob controle do usuário.
- **Transparência no envio online:** traduções e OCR online exigem opção ativa e consentimento transparente no aplicativo; chaves de API e tokens configurados pelo usuário permanecem armazenados localmente e são enviados apenas ao provedor selecionado.
- **Sem telemetria:** as compilações oficiais do aplicativo definem `TELEMETRY_INCLUDED = false`, sem inclusão de Firebase Analytics ou Crashlytics.
- **Código aberto e gratuito:** o código-fonte é público sob licença aberta e todas as versões oficiais são distribuídas gratuitamente. Consulte a [**Política de Privacidade (`PRIVACY.md`)**](PRIVACY.md).

### Suporte

Utilize o canal adequado ao tipo de solicitação:

- **Problemas no aplicativo (crashes, leitor, player, interface, tradução):** abra um relato usando o formulário oficial em [**Reportar bug (`project-nox-app`)**](https://github.com/ProjectNox-org/project-nox-app/issues/new?template=01_bug_report.yml).
- **Sugestões de recursos no aplicativo:** envie em [**Sugerir melhoria (`project-nox-app`)**](https://github.com/ProjectNox-org/project-nox-app/issues/new?template=02_improvement.yml).
- **Falhas de segurança:** envie de forma privada pelos [**Avisos de Segurança do repositório**](https://github.com/ProjectNox-org/project-nox-app/security/advisories/new).
- **Pedidos de novas extensões ou sites que pararam de funcionar:** não são problemas do aplicativo — utilize a central [**`ProjectNox-org/project-nox-requests`**](https://github.com/ProjectNox-org/project-nox-requests) e acompanhe pelo [**Project Nox Tracker**](https://projectnox-org.github.io/project-nox-tracker/).
- **Portal oficial da organização:** [**projectnox-org.github.io**](https://projectnox-org.github.io/).

### Informações técnicas

<details>
<summary>Requisitos e instruções para compilar pelo código-fonte</summary>

- **Requisitos:** **JDK 21** (conforme `.github/.java-version`), **Android SDK 37** (`minSdk 26`, `targetSdk 36`), **Android NDK `28.2.13676358`** e **CMake `3.22.1`**.

```sh
git clone https://github.com/ProjectNox-org/project-nox-app.git
cd project-nox-app
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
./gradlew :app:assembleDebug
```

- Para executar testes unitários e validações de schema localmente:

```sh
./gradlew :core:common:testDebugUnitTest :domain:testDebugUnitTest :app:testDebugUnitTest verifySqlDelightMigration
```

- Para gerar APKs de release assinados com sua própria keystore e atualizador habilitado, configure `storeFile`, `storePassword`, `keyAlias` e `keyPassword` em `local.properties` (ou variáveis de ambiente equivalentes) e execute:

```sh
./gradlew assembleRelease -Penable-updater
```

</details>

### Projetos relacionados

- [**Project Nox · Extensões de Mangá**](https://github.com/ProjectNox-org/manga-extensoes) — catálogo oficial de extensões de mangá para Mihon e compatíveis.
- [**Project Nox · Código-fonte das Extensões de Mangá**](https://github.com/ProjectNox-org/manga-fonte-extensoes) — código em Kotlin e automação de compilação de mangás.
- [**Project Nox · Extensões de Anime**](https://github.com/ProjectNox-org/anime-extensoes) — catálogo oficial de extensões de anime para Aniyomi, Anikku e compatíveis.
- [**Project Nox · Código-fonte das Extensões de Anime**](https://github.com/ProjectNox-org/anime-fonte-extensoes) — código em Kotlin e extractors de animes.
- [**Project Nox · Extensões de Novels**](https://github.com/ProjectNox-org/novel-extensoes) — catálogo oficial de plugins de light novels no formato LNReader e `index.pb`.
- [**Project Nox · Código-fonte das Extensões de Novels**](https://github.com/ProjectNox-org/novel-fonte-extensoes) — código em TypeScript e automação de compilação de novels.
- [**Project Nox · Pedidos (`project-nox-requests`)**](https://github.com/ProjectNox-org/project-nox-requests) — pedidos de fontes e relatos específicos de extensões.

### Créditos

- **Yomotsu** ([@kiritsuguxs](https://github.com/kiritsuguxs)) — base unificada de mangá, anime e light novels sobre a qual este projeto é construído.
- **Mihon / Tachiyomi** e **Aniyomi** — arquitetura base de leitura, reprodução e extensões.
- **Keiyoushi**, **LNReader**, **Tadami**, **Yōkai** e **Komikku** — padrões de ecossistema, sistemas de interface e componentes incorporados conforme suas licenças abertas.
- **Project Nox Contributors** — engenharia adicional, tradução automática, integrações e manutenção deste repositório.

### Licenciamento e informações legais

- **Licença principal:** o código-fonte próprio do Project Nox App e o trabalho combinado distribuído neste repositório adotam a **GNU Affero General Public License v3.0** (`AGPL-3.0-only`, [`LICENSE`](LICENSE)), mantendo compatibilidade integral com os componentes herdados sob **Apache License 2.0** ([`LICENSE-APACHE`](LICENSE-APACHE)), **GPL-3.0-only / GPL-3.0-or-later / LGPL-3.0-only**, **MIT**, **BSD-3-Clause**, **BSL-1.0** e **SIL OFL 1.1** ([`LICENSES/`](LICENSES/) e [`NOTICE`](NOTICE)).
- **Vigência:** a padronização para `AGPL-3.0-only` vale prospectivamente para o código-fonte do repositório a partir de `2026-12-03`; as builds históricas publicadas até a versão `v0.3.0 — BETA` permanecem integralmente sob os termos da Apache-2.0 com que foram distribuídas.
- **Dependências externas de compilação:** SDKs proprietários externos declarados via Gradle (`Google ML Kit` e `Google Play Services / Cast`) não integram o código-fonte deste repositório; consulte a **Permissão Adicional da Seção 7** e as regras de separação de flavors para futuras compilações em [`NOTICE`](NOTICE).
- **Interação em rede (AGPLv3, Seção 13):** quem operar uma versão modificada acessível pela rede com interação remota de usuários deve disponibilizar o Código-Fonte Correspondente (*Corresponding Source*).
- **Conteúdo de terceiros:** o aplicativo não hospeda, distribui nem armazena obras protegidas por direitos autorais; toda conexão a fontes externas depende exclusivamente de extensões ou endereços configurados pelo usuário.
- **Marca (AGPLv3, Seção 7(e) / Apache-2.0, Seção 6):** as licenças de software não autorizam o uso dos nomes ou marcas "Project Nox", "Nox", "Awerkori", "Yomotsu", "Mihon", "Aniyomi" ou de terceiros para sugerir endosso oficial.
- **Gratuidade:** a distribuição oficial do aplicativo e dos catálogos do Project Nox é 100% gratuita.

```text
Copyright (C) 2026 Project Nox Contributors & Awerkori
Copyright (C) 2026 Yomotsu Contributors
Copyright (C) 2024 The Mihon Open Source Project
Copyright (C) 2024 The Aniyomi Open Source Project

Licensed under the GNU Affero General Public License v3.0 (AGPL-3.0-only) for Project Nox
contributions and combined work, preserving Apache-2.0, GPL-3.0-only, LGPL-3.0-only, MIT,
BSD-3-Clause, BSL-1.0, and OFL-1.1 notices for upstream and third-party components.
```

---

## 🇺🇸 English

Project Nox is under active development.

### What is Project Nox?

**Project Nox** is a free, open-source Android application that brings three reading and playback ecosystems together in a single app, each with its own library, organization, and viewer:

- **Manga, manhwa, manhua, and comics:** Mihon/Tachiyomi-compatible extensions, local archives and documents (`.cbz`, `.zip`, `.rar`, `.pdf`, `.epub`), paged and webtoon readers, downloads, and integrated translation.
- **Anime:** Aniyomi/Yūzōnō-compatible extensions, native video player, quality/audio/subtitle track selection, offline downloads, and Google Cast support.
- **Light novels and web novels:** LNReader-compatible plugins, customizable reader, EPUB import/export, text-to-speech (TTS), and automatic translation.

The app is built as a fork of [**Yomotsu**](https://github.com/kiritsuguxs/yomotsu), unifying the foundations of [**Mihon**](https://github.com/mihonapp/mihon), [**Aniyomi**](https://github.com/aniyomiorg/aniyomi), and light novel support.

### How to download and install

1. Open the official [**Project Nox App Releases**](https://github.com/ProjectNox-org/project-nox-app/releases) page and choose the latest available release *(testing builds may be labeled `Pre-release`)*.
2. Download the APK matching your device:
   - **Universal (recommended if unsure):** if you do not know your device's CPU architecture, choose the **Universal** APK, which bundles all supported ABIs in a larger installer.
   - **ARM64 (`arm64-v8a`):** smaller download for most modern Android smartphones and tablets.
   - **Other architectures (`armeabi-v7a`, `x86_64`, `x86`):** available for 32-bit ARM devices, x86 hardware, or emulators depending on compatibility.
3. On Android, allow installing apps from unknown sources for your browser or file manager and open the `.apk` file.

- **Minimum requirements:** **Android 8.0 (API 26)** or newer.
- **Integrity verification:** every official release ships with SHA-256 checksums in `SHA256SUMS.txt`.
- **Upgrades:** release signing keys must match across updates. If you previously installed a locally signed debug build with a different key, back up your library before switching to an official release.
- **Backup recommendation:** create a local backup before updating, especially when trying development or BETA releases.

### Main features

#### Manga

- Paged and continuous webtoon reader modes, plus local file support including CBZ, PDF, and EPUB.
- Library management with categories, dynamic grouping, filters by status/language/source, and multi-source series merging.
- Persistent background download queue.
- Compatibility with Mihon/Tachiyomi extensions (supporting Protobuf `index.pb` and JSON catalogs).
- Integrated OCR and automatic translation inside both the reader and post-download workflow.

#### Anime

- Native video player built on `libmpv` with playback speed controls, audio track selection, and subtitle styling.
- Separate anime library, history, and dedicated episode download queue.
- Compatibility with Aniyomi/Yūzōnō extensions.
- Google Cast playback and expanded cast controller support.

#### Novels

- Dedicated novel reader with configurable fonts, margins, spacing, reading themes, and continuous or paged navigation.
- Compatibility with LNReader plugins (supporting `index.pb` and `plugins.min.json` catalogs).
- Automatic per-chapter language detection and integrated translation with instant toggling between translated and original text.
- Local and offline reading (depending on downloaded/cached content and offline models), text-to-speech (TTS), and EPUB import/export.

#### Nox AutoTranslate

- **Automatic text recognition (OCR):** manga text detection and recognition powered by local offline engines (`AUTO_SMART`, ML Kit, PaddleOCR/DBNet where supported by the device architecture) alongside optional user-configured online OCR providers.
- **Manga and novel translation:** supports offline on-device translation (Google ML Kit after downloading language models), free web backends (Google Translate and MyMemory), and external APIs requiring user-supplied keys/accounts (Google Gemini, Groq Cloud, DeepL, Azure AI Translator, DeepSeek, LibreTranslate, and custom OpenAI/Ollama/OpenRouter-compatible endpoints).
- **Offline mode:** works locally inside the reader with an offline model manager and strict guard against external network calls when enforced.
- **Text removal and automatic typesetting:** text cleanup inside speech bubbles and narration boxes (OpenCV and inpainting when available) with automatic font sizing, centering, and line wrapping.
- **Background processing:** persistent translation queue with checkpoint recovery and adaptive concurrency bounded by thermal and memory safeguards.

#### Customization

- **Independent interface layouts:** switch between **Nox**, **Mihon**, **Komikku**, **Yōkai**, and **Tadami** styles independently from color themes.
- **Themes and color palettes:** light, dark, and AMOLED themes, Material You dynamic colors (Monet), and curated preset palettes.
- **Custom backgrounds:** animated cosmic/shader backgrounds, static artwork, and custom user-selected **PNG** and **GIF** backgrounds.
- **Library organization:** flexible grid modes (including dense grid), optional single-list view, per-media categories, configurable badges, and dynamic grouping.

#### Discord Rich Presence

- Displays reading, playback, and navigation activity for manga, anime (freezing elapsed time when paused), novels, and app navigation screens.
- Granular privacy controls to suppress +18 (NSFW) works, respect Incognito mode, and toggle title, progress, and 1:1 framed covers.
- Connects using OAuth2 PKCE or an optional user-configured RPC bridge endpoint.

#### Telegram

- **Telegram Cloud:** back up and restore chapters and series directly to your own chat or forum topics using TDLib with Bot API helper support.
- **Telegram Drive:** upload, browse, download, and manage backups and files stored inside your configured Telegram chat.
- **Telegram Extension:** use compatible Telegram channels and topics directly as an internal reading source.

#### Gamification and profile

- **XP, levels, and streaks:** local tracking for chapters read, episodes watched, active-day streaks, and level progression.
- **Achievements and stats:** unlockable achievements grouped by category and rarity alongside detailed reading/watching statistics.
- **Nox Showcase:** customizable local profile card with display name, bio, avatar, banner, featured achievements, and **PNG** image export.
- **Discovery Feed:** paginated feed across enabled sources with optional pinned custom sections (Latest, Popular, and Saved Searches).

### Extensions and plugins

- **No hosted content:** Project Nox is strictly client software and does not host, distribute, or store third-party media.
- **No pre-configured repositories:** no extension catalog is installed automatically and no external repository is pre-enabled by default.
- **User control:** you manually add any compatible repository URLs, `.apk` extensions, or novel plugins under **Browse → Extensions** (supporting Mihon/Tachiyomi, Aniyomi/Yūzōnō, and LNReader ecosystems in Protobuf `.pb` or JSON formats).
- Official catalogs maintained by the organization are listed under **Related projects** below.

### Privacy and open source

- **Local-first storage:** your library, history, progress, preferences, and backups remain stored locally on your device.
- **Transparent online consent:** online OCR/translation features require explicit activation and transparent user consent; any API keys or tokens you provide are stored locally and sent only to your chosen provider.
- **No telemetry:** standard/official builds set `TELEMETRY_INCLUDED = false` and do not ship Firebase Analytics or Crashlytics.
- **Free and open source:** source code and official releases are provided free of charge. See the [**Privacy Policy (`PRIVACY.md`)**](PRIVACY.md).

### Support

Use the appropriate channel depending on your request:

- **App bugs (crashes, reader, player, UI, translation):** open an issue using [**Report a bug (`project-nox-app`)**](https://github.com/ProjectNox-org/project-nox-app/issues/new?template=01_bug_report.yml).
- **App feature suggestions:** submit via [**Suggest an improvement (`project-nox-app`)**](https://github.com/ProjectNox-org/project-nox-app/issues/new?template=02_improvement.yml).
- **Security vulnerabilities:** report privately through [**Repository Security Advisories**](https://github.com/ProjectNox-org/project-nox-app/security/advisories/new).
- **Extension requests or broken websites:** these belong outside the main app repo — use [**`ProjectNox-org/project-nox-requests`**](https://github.com/ProjectNox-org/project-nox-requests) and track progress on the [**Project Nox Tracker**](https://projectnox-org.github.io/project-nox-tracker/).
- **Official portal:** [**projectnox-org.github.io**](https://projectnox-org.github.io/).

### Technical details

<details>
<summary>Requirements and building from source</summary>

- **Requirements:** **JDK 21** (see `.github/.java-version`), **Android SDK 37** (`minSdk 26`, `targetSdk 36`), **Android NDK `28.2.13676358`**, and **CMake `3.22.1`**.

```sh
git clone https://github.com/ProjectNox-org/project-nox-app.git
cd project-nox-app
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
./gradlew :app:assembleDebug
```

- Run unit tests and SQLDelight migration checks locally:

```sh
./gradlew :core:common:testDebugUnitTest :domain:testDebugUnitTest :app:testDebugUnitTest verifySqlDelightMigration
```

- To build signed release APKs with the internal updater enabled using your own keystore, configure `storeFile`, `storePassword`, `keyAlias`, and `keyPassword` in `local.properties` (or environment variables) and run:

```sh
./gradlew assembleRelease -Penable-updater
```

</details>

### Related projects

- [**Project Nox · Manga Extensions**](https://github.com/ProjectNox-org/manga-extensoes) — official manga extensions catalog for Mihon and compatible apps.
- [**Project Nox · Manga Extensions Source**](https://github.com/ProjectNox-org/manga-fonte-extensoes) — Kotlin source code and build automation for manga extensions.
- [**Project Nox · Anime Extensions**](https://github.com/ProjectNox-org/anime-extensoes) — official anime extensions catalog for Aniyomi, Anikku, and compatible apps.
- [**Project Nox · Anime Extensions Source**](https://github.com/ProjectNox-org/anime-fonte-extensoes) — Kotlin source code and extractors for anime extensions.
- [**Project Nox · Novel Extensions**](https://github.com/ProjectNox-org/novel-extensoes) — official light novel plugins catalog in LNReader and `index.pb` formats.
- [**Project Nox · Novel Extensions Source**](https://github.com/ProjectNox-org/novel-fonte-extensoes) — TypeScript source code and build automation for novel plugins.
- [**Project Nox · Requests (`project-nox-requests`)**](https://github.com/ProjectNox-org/project-nox-requests) — source requests and extension issue tracker.

### Credits

- **Yomotsu** ([@kiritsuguxs](https://github.com/kiritsuguxs)) — unified manga, anime, and light novel foundation upon which this project is built.
- **Mihon / Tachiyomi** and **Aniyomi** — core reader, player, and extension ecosystems.
- **Keiyoushi**, **LNReader**, **Tadami**, **Yōkai**, and **Komikku** — ecosystem specifications, UI paradigms, and open-source components incorporated under their respective licenses.
- **Project Nox Contributors** — engineering, translation suite, integrations, and ongoing maintenance.

### Licensing and legal notice

- **Primary license:** Project Nox App's original contributions and the combined work distributed in this repository are licensed under the **GNU Affero General Public License v3.0** (`AGPL-3.0-only`, [`LICENSE`](LICENSE)), preserving compatibility and full upstream notices for **Apache License 2.0** ([`LICENSE-APACHE`](LICENSE-APACHE)), **GPL-3.0-only / GPL-3.0-or-later / LGPL-3.0-only**, **MIT**, **BSD-3-Clause**, **BSL-1.0**, and **SIL OFL 1.1** components ([`LICENSES/`](LICENSES/) and [`NOTICE`](NOTICE)).
- **Effective scope:** the standardization to `AGPL-3.0-only` applies prospectively to this source repository starting `2026-12-03`; previously published releases up to `v0.3.0 — BETA` remain governed by the original Apache-2.0 terms under which they were distributed.
- **External build-time dependencies:** proprietary external SDKs declared in Gradle (`Google ML Kit` and `Google Play Services / Cast`) are not stored in this Git repository; see the **AGPLv3 Section 7 Additional Permission** and future binary flavor guidelines in [`NOTICE`](NOTICE).
- **Network interaction (AGPLv3 Section 13):** operators running a modified version accessible over a network with remote user interaction must provide the Corresponding Source.
- **Third-party content:** this application does not host, distribute, or store copyrighted media; connections to external sites depend strictly on extensions or URLs added by the user.
- **Trademarks (AGPLv3 Section 7(e) / Apache-2.0 Section 6):** software licenses do not grant permission to use the names or trademarks "Project Nox", "Nox", "Awerkori", "Yomotsu", "Mihon", "Aniyomi", or third-party marks to imply official endorsement.
- **Free distribution:** official builds and Project Nox catalogs are distributed 100% free of charge.

```text
Copyright (C) 2026 Project Nox Contributors & Awerkori
Copyright (C) 2026 Yomotsu Contributors
Copyright (C) 2024 The Mihon Open Source Project
Copyright (C) 2024 The Aniyomi Open Source Project

Licensed under the GNU Affero General Public License v3.0 (AGPL-3.0-only) for Project Nox
contributions and combined work, preserving Apache-2.0, GPL-3.0-only, LGPL-3.0-only, MIT,
BSD-3-Clause, BSL-1.0, and OFL-1.1 notices for upstream and third-party components.
```
