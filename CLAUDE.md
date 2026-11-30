# ai reader — notes for development sessions

These notes are for any coding agent (Claude Code reads `CLAUDE.md`, Codex reads `AGENTS.md`, which links here). Keep one copy.

Android app (Kotlin, Jetpack Compose) for reading English articles, Economist issues and 考研 past papers, with DeepSeek-powered lookup and Q&A. Package `com.jknl.englishreader`. Development branch: `claude/epic-sagan-8zeiya`.

## Build and test

```bash
export JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64
./gradlew :app:assembleDebug            # app/build/outputs/apk/debug/app-debug.apk (what the user installs)
./gradlew :app:testDebugUnitTest        # JVM + Robolectric tests
./gradlew :app:assemblePreview          # R8-shrunk build signed with the debug key (~5.6 MB)
```

- On a fresh machine run `tools/setup-android-build.sh` (JDK 25 + Android SDK + `local.properties`). Otherwise, if the session's machine lacks them: `apt-get install -y openjdk-25-jdk-headless`, and the SDK via cmdline-tools (`platforms;android-37.0`, `build-tools;37.0.0`, `ndk;28.2.13676358`, `cmake;3.22.1`) from dl.google.com (allowed in the ai-reader environment).
- The cloud environment's setup script installs JDK 25 and the Android SDK at `/opt/android-sdk`; `local.properties` holds `sdk.dir`.
- Maven Central sometimes answers 429 (rate limit). Wait ~30 s and rerun; it is not a build error.
- The user installs the **debug** APK. It must be signed with the user's shared debug key or it will not install over the app on their phone.
  The key is **not in git** (the repo is public). At the start of a session, ask the user to upload `debug.keystore` and copy it to `app/debug.keystore`;
  `app/build.gradle.kts` uses it when present. Check with `/opt/android-sdk/build-tools/36.0.0/apksigner verify --print-certs <apk>`:
  the certificate SHA-256 must start with `80bbf58e510e541c`. Without the file Gradle signs with a per-machine key that the phone rejects.

### Tests that need local files (skipped when the variable is unset)

- `ECONOMIST_EPUB` — an issue EPUB (blleng layout). Get one with `GIT_LFS_SKIP_SMUDGE=1 git clone --depth 1 --filter=blob:none --no-checkout https://github.com/blleng/the-economist`, then `git checkout HEAD -- <TE-date>/<TE-date>.epub`. Do not commit it.
- `ECONOMIST_CALIBRE_EPUB` / `WORLD_AHEAD_EPUB` — the same in Monkfishare's calibre layout: `curl -L -o x.epub https://raw.githubusercontent.com/Monkfishare/The_Economist/main/TE/2026/<date>/TE_<date>.epub` (or `World_Ahead/TE_the-world-ahead-2027.epub`). With both set to the same week, the test checks the two sources give the same titles.
- `EXAM_DIR` — a folder with `2024-eng1.md` / `2024-eng2.md` past papers. The user supplies these; do not commit them.
- `SHOT_DIR` — `screens/ScreenshotTest` writes PNGs of key screens there for visual review. Check UI changes this way before shipping.

## Map

- `data/Articles.kt` — pasted text, web pages, Markdown → one-chapter `Book` (`isArticle`); `EconomistIssue` splits an issue EPUB into articles with lead images.
- `data/EconomistDownloads.kt` — issue list from the two GitHub repos (git trees API, jsDelivr fallback), smallest copy wins, download with progress; `IssueImports` records the parser version per issue (`EconomistIssue.PARSER_VERSION`; raise it when parsing changes so old issues show 「补全」). `ui/EconomistUpdateUi.kt` + `EconomistUpdates` in `ui/BackgroundWork.kt`.
- `data/ArticleTranslation.kt` — 中文对照: per-paragraph Chinese stored in `files/translations/<id>.json` (not as `Alignment`s, so tapping a sentence still looks it up). `TranslationJobs` (BackgroundWork.kt) runs requests outside the reader. Off unless `ReaderSettings.bilingual`.
- `data/Exam.kt` — `ExamPaper` parses converted past papers into parts with `ExamQuestion`s; answer keys, `AnswerLookup` (DeepSeek web search, AI fallback), `TitleTranslator`.
- `data/ReadingAssistant.kt` — request bodies for AI questions. Passage questions in articles send nearby paragraphs unless `useArticle`.
- `data/Chats.kt` — saved conversations per selection (`ChatStore`); repeated questions are answered from here.
- `ui/ContinuousReader.kt` — the reader. `ui/ReadingLayout.kt` — article header/footer and type scale.
- `ui/ReadingQuestionUi.kt` + `ui/ChatSessions.kt` + `ui/DraggableSheet.kt` — the AI chat: app-wide sessions that survive closing the sheet.
- `ui/ExamUi.kt` — docked answer panel, inline cloze blanks. `ui/ArticleHome.kt`, `ui/GlobalSearch.kt`.

## Pitfalls already hit

- **R8 removes classes looked up by name.** kotlinx.coroutines' `AndroidDispatcherFactory` was stripped and the chat crashed only in the shrunk build. Keep rules live in `app/proguard-rules.pro`; `ChatSessions` builds its dispatcher from the main Looper. Any new reflection/ServiceLoader use needs a keep rule.
- **Bottom sheets:** Material's `ModalBottomSheet` bounced when content size changed. `DraggableSheet` has two resting states; its entrance animation must not be keyed on size (a later size change once left it parked off screen). `ReaderChatTest` covers opening it from the reader.
- **DeepSeek:** JSON mode requires the lowercase word `json` in the prompt. JSON mode cannot be combined with the `deepseek_web_search` tool, so web-search replies are parsed from text (`ANSWER_KEY:` line). Docs: api-docs.deepseek.com (allowed in the environment).
- **Robolectric screenshots:** `captureToImage` hangs; draw `activity.window.decorView` into a bitmap, with `mainClock.autoAdvance = false`. Popup menus are separate windows and do not appear in captures.
- `LibraryStore.saveNew` matches articles of a collection by `EconomistIssue.titleKey(title)` too: a re-import or the other source only adds missing articles and never duplicates (ids are content hashes and change with the parser).
- Monkfishare's calibre layout has no semantic classes (`calibreN` numbers change per issue); it is parsed by structure: h1, next div = rubric, date `p`. Internal links end in `·`. Its files are ~3× larger and occasionally contain an empty article.
- Economist EPUB articles span `partNNNN_split_000/001`; the cartoon has run-together links that are split into paragraphs.

## What the user wants from the UI

- Replies and UI text in Chinese. Explain decisions in chat, never as explanatory sentences inside the UI; the UI stays clean and minimal.
- Immersive reading: system bars hidden, thin progress line at the very top, toolbar hides on scroll down and returns on scroll up or tap; back leaves an article in one press.
- AI chat as a draggable bottom sheet with a lively feel; prompt chips only before the first question; copy icon under each answer; rarely used actions behind ⋮ with icons.
- No hidden prompt rules: if the AI should do something, it is in the visible prompt text.
- Do not claim device behaviour was verified when only tests ran; there is no emulator here.
