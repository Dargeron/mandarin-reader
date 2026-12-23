# Mandarin Reader

Android 8+ app that turns Mandarin text into study EPUBs. Import a UTF-8 TXT, an EPUB, or a text-based PDF, or paste text directly. Use the text editor to keep only the material you want to learn. EPUB imports can be narrowed to a single section.

Each passage contains tone-marked pinyin, pinyin with short English glosses in brackets, and a full English translation. Original Chinese is optional. EPUB export keeps chapter order when converting the original selection. Scanned PDFs require OCR before import.

## Translate subtitles

Import a Mandarin SRT, choose a translation mode, and tap **Translate subtitles**. Once conversion finishes, tap **Save 3 SRTs** and select a writable folder such as Documents. The three UTF-8 output files end in \`.pinyin.srt\`, \`.pinyin-gloss.srt\`, and \`.english.srt\`. Cue numbers, timestamps, order, and any cues already written in English are preserved. For converted cues, line breaks and styling can change to fit the translated text.

## Online conversion speed

Gemini and Luna can translate 1, 2 (default) or 4 batches at once for subtitles and books. Pause waits for active batches. If a rate limit interrupts conversion, reduce the request count before resuming. Completed batches are retained in memory until you change the input, provider or pinyin setting, or close the app.

Enable **Generate pinyin on this device** to use Android word segmentation and bundled CC-CEDICT readings without downloading the offline English model. The selected provider still receives the segmented text and returns aligned English glosses and sentence translations. This reduces output size but can misread names or ambiguous characters. Leave it off for model-generated pinyin.

## Translation modes

- **On-device translation** is the default. Download the Chinese translation model once in the app, then translate offline without an account or API key. The one-time download needs access to Google’s model servers. English sentences use Google ML Kit. Pinyin and individual glosses use the bundled CC-CEDICT dictionary and local rules. Ambiguous words, proper names, and segmentation can be imperfect.
- **Free online · Gemini** uses Gemini 3.8 Flash for context-sensitive pinyin, glosses, and English translations. Create a [Google AI Studio API key](https://aistudio.google.com/apikey) in a Free Tier project with billing disabled. The free quota is set per project, and conversions can be resumed after a quota limit. Google may use submitted text to improve its services under the [Gemini API terms](https://ai.google.dev/gemini-api/terms).
- **OpenAI · GPT‑6 Luna** uses GPT‑6 Luna for the same three study lines. If your ChatGPT subscription includes [API credits](https://developers.openai.com/api/docs/guides/chatgpt-api-credits), use an API key from the linked organization. The API meters usage against those credits, so you do not have to buy credits separately while they are available. Standard API billing applies if you use a paid API account. No ChatGPT login is required in Mandarin Reader.
- **Try a sample** previews the three-line layout and exports an EPUB without any setup.

Online modes send selected passages to the chosen provider and remember each provider’s API key separately. Tap **Save key** or start a conversion to save the entered key on this device. Saving does not validate the key. A replacement overwrites the previous key. Use **Forget key** to remove it locally. Anyone who can open the app can use saved credentials. Keys are encrypted with Android Keystore and stored outside backups. Clearing app data or uninstalling removes them.

## Build the APK

Use JDK 17, Gradle 8.9, Android SDK 35, and Android Build Tools 35.0.0:

\`\`\`sh
sh scripts/fetch-dictionary.sh
gradle :app:assembleDebug
\`\`\`

The APK is at \`app/build/outputs/apk/debug/app-debug.apk\`. The GitHub Actions build runs the checks and uploads the signed debug APK as an artifact.

The sentence batching, gloss formatting, and EPUB archive checks run with \`node --test tests/*.test.cjs\` and require Python 3 for ZIP/XML validation.

## Credits

The bundled CC-CEDICT data is published by [MDBG and the CC-CEDICT contributors](https://cc-cedict.org/editor/editor.php?handler=Download) under [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/). The upstream gzip is packaged without modification.
