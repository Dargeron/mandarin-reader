# Mandarin Reader

[Download the latest APK](https://github.com/Dargeron/mandarin-reader/releases/latest/download/Mandarin-Reader.apk). Uninstall any earlier version first, because releases have different signatures.

An Android 8+ app for learning Mandarin from subtitles and books. It sets each line as pinyin, Chinese, word glosses and English, and writes the results as subtitle files or a study EPUB.

## Subtitles

1. Add SRT, ASS, SSA or VTT files, many at once or a whole folder. The pinyin and glosses can be read right away.
2. Choose the engine, the files to write and the output folder. They apply to every file and are remembered.
3. Tap **Translate**. All files share one pool of requests, each is written as soon as it is done, and one bad file never stops the others.

Each source gives up to three UTF-8 files: `name.pinyin.srt`, `name.pinyin-gloss.srt` and `name.english.srt`. Cue numbers, times, order and cues without Chinese stay as they were. ASS and VTT sources come out as SRT. A file has its final name only once it is complete. A line that no attempt could translate stays in Chinese and is reported.

The queue runs in a foreground service. Every finished request is stored in SQLite, so rotation, screen off, switching apps or the end of the process cost at most the requests in flight; the run goes on when the app is next open. Android 15 allows this kind of background work for six hours a day.

## Books and texts

Import TXT, EPUB or a PDF with real text, or paste text. Choose sections, edit them if you like, translate, read in the app, and save a study EPUB, also of an unfinished text. Plain texts are divided at headings such as 第三章. Scanned PDFs need OCR first.

## How lines stay under the right cue

The model gets numbered lines and answers `number|first two characters|English`. The echo costs about three tokens and proves which line the English belongs to. A line counts only when it and the next two check out; after a skipped number or a wrong echo the lines around the fault are dropped and asked for again, in groups of 20, then 5, then 1. Replies are streamed, so a dropped connection costs only what had not arrived.

Words, pinyin and glosses are made on the device. The full reply of version 1 (JSON with every word) took about 119 output tokens a line; this one takes 11 to 15 (measured on the 186 test lines with the o200k and Gemini tokenizers).

Repeated lines are sent once, and results are kept: running a file again with the same engine costs nothing. Lines of fewer than six characters also have to have the same neighbours to count as repeated, because 行 or 没事 change with context. Personal names that recur are found on the device and given to the model, so that all episodes spell them alike; add your own under **Names and terms**.

## Engines

Choose one engine and what happens when it reaches its limit: go on with the other free engines that you set up (the default), go on with any and use the device last, or pause so that every line comes from one engine. A paid engine is never used unless you choose it. The app shows which engine made each file, honours `Retry-After`, tells a busy minute from a used-up day and remembers when a quota comes back.

| Engine | Cost | Key |
| --- | --- | --- |
| Gemini 3.5 Flash-Lite, Gemini 3.8 Flash | free tier | Google AI Studio |
| Mistral Small | free tier | Mistral |
| Qwen 3.8 27B on Groq | free | Groq |
| Gemma 4 26B on Cloudflare | free daily allowance | Cloudflare account ID and token |
| GLM-4.7-Flash from Zhipu | free | Zhipu, works in mainland China |
| GLM 5.3 on OpenRouter | free, 50 requests a day | OpenRouter |
| OpenAI GPT-6 Luna | paid, or subscription credits | OpenAI |
| Your own endpoint | any service with OpenAI's chat format, https only | its key |
| On this device | free, offline after one download from Google | none |

The Engines screen gives the limits and terms of each as of December 2026; they change often. Model names can be edited there when a provider retires one. **Test it** sends three short lines. Free tiers may use your text to improve their services. Keys are encrypted with the Android Keystore, stay out of backups and never reach the page.

## Pinyin

Words come from a frequency-weighted path through CC-CEDICT. Characters with several readings are settled by hand-written rules for the common ones (得, 地, 着, 了, 还, 都, 长, 行, 重, 觉 and others) and by context rules learned from labelled sentences.

| Test | Version 1.3.1 | Now |
| --- | --- | --- |
| 60 new lines of dialogue, written after the rules and scored once before any fix | 92.3% of syllables | 98.3% |
| CPP test set: 10,254 sentences, one ambiguous character each | 77.2% | 95.1% |

Tones are written as in a dictionary. Tone changes in speech (不 before a fourth tone, 一, two third tones) are left out by default, as in standard orthography and so that every word can be looked up. An option writes 不 and 一 as they are spoken; third-tone change is never written, as in textbooks.

In the subtitle files a gloss is one short sense. Tap a word in the app for more. **Let the engine correct glosses in context** adds a pass after all the English is done, in which the model returns only what the dictionary got wrong.

## Build

JDK 17 or later, Gradle 8.14, Android SDK 35, Python 3 and, for one test, Node 22:

```sh
sh scripts/fetch-dictionary.sh   # downloads CC-CEDICT and compiles app/src/main/assets/lexicon.bin
gradle testDebugUnitTest assembleRelease
node --test tests/*.test.cjs
```

Set `APPS_KEYSTORE` (a PKCS12 file), `APPS_KEYSTORE_PASSWORD` and `APPS_KEY_ALIAS` to sign with your own key, so that a new version installs over the old one. GitHub signs releases with the secret `APPS_SIGNING` if it is set, and with a throwaway key otherwise; see [AGENTS.md](AGENTS.md). Without them the build uses the machine's debug key.

Set `ROBOLECTRIC_REPO` if Robolectric has to fetch Android from a mirror.

| Where | What |
| --- | --- |
| `text/` | dictionary, words, readings, names |
| `subs/`, `files/` | subtitle formats, book import, EPUB, output folder |
| `engine/` | engine list, wire format, streaming client, limits |
| `job/` | store and queue |
| `Core`, `JobService`, `MainActivity`, `Bridge` | the app around them |
| `assets/` | the page: a view of the state, with no work of its own |
| `data/`, `scripts/` | sources of the lexicon and fonts; `glosses.tsv` is the place to correct a word |

## Credits

CC-CEDICT by [MDBG and its contributors](https://cc-cedict.org/), [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/); the compiled lexicon is under the same licence. Word frequencies from jieba (MIT), common readings from pinyin-data (MIT), context rules learned from the CPP data of g2pM (Apache 2.0). Gentium Book Plus and Source Sans 3, subset, under the SIL Open Font License. Full notices are in `app/src/main/assets/licences.txt`.
