# Mandarin Reader

Android 8+ app that turns Mandarin text into study EPUBs. Import a UTF-8 TXT, an EPUB, or a text-based PDF, or paste text directly. Use the text editor to keep only the material you want to learn. EPUB imports can be narrowed to a single section.

Each passage contains tone-marked pinyin, pinyin with short English glosses in brackets, and a full English translation. Original Chinese is optional. EPUB export keeps chapter order when converting the original selection. Scanned PDFs require OCR before import.

## Translation modes

- **On-device translation** is the default. Download the Chinese translation model once in the app, then translate offline without an account or API key. The one-time download needs access to Google’s model servers. English sentences use Google ML Kit. Pinyin and individual glosses use the bundled CC-CEDICT dictionary and local rules. Ambiguous words, proper names, and segmentation can be imperfect.
- **Contextual translation with OpenAI** is optional. It needs internet access and an OpenAI API key with API billing enabled. It sends the selected passages to OpenAI for context-sensitive readings, glosses, and translations. The key is held only for the current app session. A ChatGPT subscription is independent of API access.
- **Try a sample** previews the three-line layout and exports an EPUB without any setup.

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
