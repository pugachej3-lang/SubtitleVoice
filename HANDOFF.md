# Subtitle Voice (бывш. «Озвучка субтитров») — передача проекта в новый чат

Дата: 16.12.2026. Windows v1.15.1, Android «latest» (сборка от 09.12.2026, versionName 1.0).

## 0. Как начать новый чат (скопируйте это первым сообщением)

> Продолжаем проект «Subtitle Voice». Два репозитория на GitHub (аккаунт pugachej3-lang): Windows — `pugachej3-lang/subtitlevoice-windows`, Android — `pugachej3-lang/SubtitleVoice`. Подключи оба репозитория (add_repo с правом push), склонируй, прочитай `HANDOFF.md` в корне каждого — там всё устройство, процесс релиза и мои правила. Правила ответов: всегда по-русски, подробные нумерованные шаги, в конце каждого ответа — прямые ссылки на ГОТОВЫЕ файлы (Windows Setup.exe, portable.zip, Android APK), без заглушек, и строка «Написано: ДД.ММ.ГГГГ, ЧЧ:ММ (Мадрид)». Изменения вноси сам: правка → коммит в main → push → дождись зелёной сборки (gh run) → проверь релиз → дай мне ссылки. Я только жму «Обновить программу».

## 1. Правила пользователя (обязательны)
- Язык: русский. Ответы подробные, по шагам, без воды. Не просить скриншоты, если можно обойтись.
- В КОНЦЕ каждого ответа — прямые ссылки на готовые файлы для Windows и Android (раздел 2), никаких «ссылка будет позже».
- Последняя строка: `Написано: ДД.ММ.ГГГГ, ЧЧ:ММ (Мадрид)` (время узнавать инструментом времени, часовой пояс Europe/Madrid).
- Пользователь не программист: обновляется кнопкой «⬇ Обновить программу одной кнопкой» (вкладка «Обновления»). Любая правка = новая версия через GitHub Actions.
- Не обещать непроверенного: честно писать, что проверено CI, а что нет (я не могу запускать Windows GUI и собирать Android локально).

## 2. Готовые файлы (прямые ссылки, всегда актуальные)
- Windows установщик: https://github.com/pugachej3-lang/subtitlevoice-windows/releases/latest/download/SubtitleVoice_Setup.exe (~280 МБ)
- Windows портативная: https://github.com/pugachej3-lang/subtitlevoice-windows/releases/latest/download/SubtitleVoice_portable.zip (~413 МБ)
- Android APK: https://github.com/pugachej3-lang/SubtitleVoice/releases/download/latest/SubtitleVoice.apk (~51 МБ)
- Репозитории: https://github.com/pugachej3-lang/subtitlevoice-windows , https://github.com/pugachej3-lang/SubtitleVoice

## 3. Как работаю с GitHub
- Доступ: встроенная интеграция GitHub в claude.ai + Claude GitHub App на аккаунте pugachej3-lang (оба репозитория). В сессии: инструмент `add_repo(owner, repo, access="push")`, затем `git clone --depth 1 <url> /home/claude/<имя>`; коммиты от имени «Claude».
- Чтение статуса: `gh run list --repo pugachej3-lang/<repo> --limit 1`, `gh run view <id> --log`, `gh api repos/pugachej3-lang/<repo>/releases/latest -q .tag_name`.
- Среда: pip/npm недоступны (сети для установки нет), tkinter нет, Windows GUI и Gradle локально не запустить. Единственный проверяющий — CI на GitHub. Проверять синтаксис: `python3 -m py_compile *.py`.
- Типовой цикл: правка → поднять версию (config.py `VERSION` и `SubtitleVoice.iss` `AppVersion`) → `git add -A && git commit` → `git push origin main` → ждать сборку (Windows ≈ 12–18 мин, Android ≈ 5 мин; опрос через `gh run view` с `sleep`, команды не дольше ~9 минут) → читать строки `SELFTEST/UITEST/FAIL` из лога.
- В коммитах Windows: ВСЕГДА поднимать версию, иначе релиз v<версия> уже существует и обновление не придёт.
- Концовка коммит-сообщения: `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>` и строка `Claude-Session: https://claude.ai/code/session_015dsGdhFGhm8Cvnd7uWmTmC` (или текущая сессия).
- Коммит только с документацией: добавлять `[skip ci]` в сообщение, чтобы не запускать сборку.

## 4. Windows-приложение (Python + tkinter), репозиторий subtitlevoice-windows
Файлы:
- `app.py` — главное окно (класс App), шапка с логотипом, кнопки, вкладки, поток чтения, `selftest()` (CI `--selftest`), режим `--uitest` (CI: окно должно запуститься), `main()` (одна копия через mutex, событие «SubtitleVoice_show_window» для показа окна второй копией), перезапуск, трей.
- `capture.py` — Reader: захват области (mss), подготовка кадра (адаптивная бинаризация), OCR (Windows OCR через winrt; встроенный Tesseract через `tessocr.py`; запасной движок того же алфавита), автоопределение языка (langdetect + пробы других движков), режимы озвучки (`sub_mode`: orig/keep/replace/word/phrase/sent/all), плашка перевода (overlay) в трёх видах: поверх оригинала / рядом / с тем же текстом ради подсветки, `_say_units`.
- `tessocr.py` — запуск tesseract.exe (TSV), 20 языков, папка `tesseract/` кладётся при сборке (workflow скачивает через choco + tessdata_fast).
- `translate.py` — Argos Translate (офлайн, вшит в exe), `same_language`, `NO_PACK={"hr","sr"}`, защита от зацикливания (`_fix_caps`, `_dedupe`, `_safe_translate`), деление на предложения `_chunks`.
- `tts_engines.py` — Speaker: Piper / Edge / SAPI, очереди text_q/audio_q, `backlog()`, колбэки on_start/on_end/on_play.
- `overlay.py` — плашка с переводом, пословная подсветка жёлтым, размер шрифта `overlay_font_pct`.
- `indicator.py` — значок на экране (Озвучка включена / Перевод включён / меню «Режимы озвучки ▾» / блок «Озвучка не успевает»).
- `areas_ui.py` — вкладка «Субтитры»: сохранённые области, режимы, размер шрифта, выбор действия при отставании озвучки.
- `docreader.py` — «Читать документ» (pdf/docx/xlsx/pptx/txt), `MODES`, `split_phrases`.
- `extras_ui.py` — вкладки Голос/Распознавание/Язык и перевод/Программа/Обновления; установка языковых пакетов и Windows OCR.
- `theme.py` — цветные кнопки/вкладки (ttk clam, градиентные стили, свои галочки).
- `tray.py` — значок возле часов (pystray), окно прячется в трей, на панели задач кнопки нет.
- `updater.py` — обновление с GitHub: `check`, `download` (проверка размера и заголовка MZ), `run_installer` (bat: тихая установка Inno, при сбое запуск старой версии и файл `update_failed.txt`), `restart_app`/`restart_script` (bat ждёт выхода старой копии).
- `config.py` — VERSION, DEFAULTS (ключи: areas, area_idx, sub_mode, lag_action, overlay, overlay_highlight, overlay_font_pct, translate_off и др.), Config.load/save, DATA_DIR=%APPDATA%\SubtitleVoice, log.txt.
- `install_helper.py` — ярлыки, автозапуск (реестр Run, `--minimized`). `SubtitleVoice.iss` — Inno Setup. `build_exe.bat` — PyInstaller (onedir, collect-all argostranslate/ctranslate2/sentencepiece/piper/onnxruntime/pygame, hidden-import pystray._win32, tray, theme, docreader; add-data tesseract). `check_packs.py` — отчёт о языковых пакетах Argos (только ASCII в print!).
- `i18n*.py` — интерфейс на многих языках (по умолчанию ru).
- `.github/workflows/build.yml` — windows-latest; шаги: Python, зависимости, Tesseract+tessdata, PyInstaller, `--selftest`, `--uitest`, Inno Setup, релиз `v<VERSION>` с `SubtitleVoice_Setup.exe` и `SubtitleVoice_portable.zip`.
Обновление в приложении: `updater.DEFAULT_REPO="pugachej3-lang/subtitlevoice-windows"`, сравнение версий тега с `config.VERSION`.

## 5. Android-приложение (Kotlin), репозиторий SubtitleVoice
- `MainActivity.kt` — вкладки 🏠🌐🔊🖼🔄, цветные кнопки, красный баннер с золотым заголовком, настройки (в т.ч. подсветка слов `ov_hl_cb`, размер шрифта `ov_font_lbl`).
- `SubtitleService.kt` — MediaProjection + Tesseract4Android 4.8.0, перевод ML Kit (translate + language-id 17.0.6), плашка поверх оригинала по bbox, подсветка слова через onRangeStart; SharedPreferences «cfg».
- `OverlayOcrService.kt`, `ReaderActivity.kt` (WebView-читалка, мост NativeTr: target/voiceName/detect/translate), `Langs.kt`, `StatusDot.kt`, `Updater.kt` (обновление через GitHub, сравнение updated_at с lastUpdateTime).
- `app/src/main/assets/www/index.html` — читалка документов (режимы: оригинал / перевод / замена / по слову / по фразам / по предложениям / весь текст).
- `.github/workflows/android-release.yml` — сборка при push в main, релиз с тегом `latest`, файл `SubtitleVoice.apk`. `settings.gradle` содержит pluginManagement (без него «Plugin not found»).
- Строки интерфейса: en/ru (для новых ключей других языков пока нет).

## 6. Что уже сделано (кратко по версиям Windows)
1.7.x цвета/логотип/иконка, обновление из GitHub; 1.8–1.10 плашка перевода + подсветка слов, режимы чтения документов, Argos вшит в exe, hr/sr и «язык совпал — просто озвучить», резервное OCR + проверка запуска в CI; 1.10.1–1.10.2 безопасное обновление; 1.11 вкладка «Субтитры» (области, режимы), убрана «Весь экран»; 1.12 меню режимов на значке в игре, исправлен перезапуск по двойному F11; 1.12.2 «Отключить перевод» снято по умолчанию; 1.13 встроенный Tesseract (испанский и др.), подсветка во всех режимах; 1.13.1 защита перевода от зацикливания; 1.14 контроль отставания озвучки (ускорить / пауза видео); 1.15 трей, автозагрузка, F11 всегда готов; 1.15.1 новая иконка. Android: цвета, логотип, плашка перевода, подсветка, режимы читалки, иконка (новая 09.12.2026).

### Дополнение (версии 1.16–1.19.1, актуально на 19.12.2026)
1.16–1.17.1: онлайн-перевод (Google / DeepL / Google Cloud, ключ в настройках, при сбое 30 с офлайн), плашка для режимов 4–7, авто-подбор OCR по области (`area["ocr"]`), профили по программам (`profiles_ui.py`, `winfocus.py`), автотесты OCR на синтетических картинках (`ocrtests.py`, в CI mean 1.00), кнопка «Отправить отчёт» (zip на рабочий стол), языки Tesseract скачиваются по требованию (установщик ~257 МБ); 1.17.2 переименование в «Subtitle Voice»; 1.18.0 баннер `banner.png` + торговая марка `logo.png` в шапке; 1.19.0 выбор цветовых стилей (`theme.py`: banner, ocean, forest, violet, sunset), тёмный режим, сброс; **1.19.1 исправлен перевод**: torch>=2.6 ломал Argos (`weights_only` UnpicklingError, на экране чёрная плашка с «…»); `translate.patch_torch()` принудительно ставит `weights_only=False`. В CI шаг «Argos translation check» (`tools/argos_check.py`, реальный перевод es->ru, continue-on-error) и ручной workflow `argos-diag.yml`.
Android (коммит ad94356): закладка «Субтитры», меню режимов на экране, контроль отставания, строки на 14 языках, баннер, стили/тёмный режим. Android в этом чате не запускался, проверена только сборка CI.
Урок: argostranslate/torch не закреплены в requirements.txt — новые версии могут сломать перевод; смотреть шаг «Argos translation check» в логе CI после каждой сборки.
Диагностика CI: `gh workflow run` в этой среде не работает (GraphQL 403) — использовать `gh api -X POST repos/pugachej3-lang/subtitlevoice-windows/actions/workflows/<файл>/dispatches -f ref=main`.

## 7. Известные ограничения и идеи (бэклог)
- Перенести на Android: закладку «Субтитры» (области + режимы), меню режимов, контроль отставания озвучки, встроенный OCR испанского не нужен (Tesseract уже есть) — проверить качество.
- Качество перевода — офлайн-модели Argos; испанский идёт через английский (онлайн-перевод уже есть как опция).
- Режимы 4–7 на экране без плашки и без подсветки по словам.
- Автоматического теста на реальном экране нет; Android не запускался (только CI-сборка).
- Android: версия фиксирована 1.0, обновление по updated_at; строки только en/ru.
- Пауза видео — клавиша «Play/Pause» (может ставить на паузу и плеер музыки).
- Журнал и логи у пользователя: `%APPDATA%\SubtitleVoice\log.txt`, `%TEMP%\subvoice_update.log`, `%TEMP%\subvoice_setup.log`, `%TEMP%\subvoice_restart.log`, `%TEMP%\subvoice_ocr.log`.

## 8. Типичные ловушки (уже обжигались)
- Не поднял VERSION → релиз не обновится / «постоянно предлагает обновить» (теги только версионные vX.Y.Z).
- Внутри cmd нельзя передавать команду с вложенными кавычками — только через .bat-файл.
- print в check_packs.py — только ASCII (cp1252 на раннере).
- Tkinter: диалог выбора языка блокирует тесты — в `--uitest` язык «ru» без диалога.
- `import theme` — на уровне модуля. Новые модули добавлять в `--hidden-import` в build_exe.bat.
- Pyinstaller onedir: данные в `sys._MEIPASS`.
- Tesseract TSV: параметр `-c tessedit_create_tsv=1`, а не конфиг «tsv».
- Не запускать долгие команды в Bash дольше 9 минут — опрашивать сборку несколькими вызовами.
