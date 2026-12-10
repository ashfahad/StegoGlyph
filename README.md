# StegoGlyph

A zero-dependency Java 17 steganography tool that hides secret UTF-8 messages inside a visible carrier (an emoji such as ✈️😛, or plain text such as "Hi") using invisible Unicode characters: variation selectors `U+FE00`–`U+FE0F` wrapped in framing markers `U+2062` / `U+2063`, with a 1-byte rotated-XOR checksum.

Three interfaces share one codec:

- **Web terminal**: built-in Java `HttpServer` serving `stegoglyph.html` plus `/api/encode` and `/api/decode` (listens on `PORT` or `8080`). The page also runs standalone in a browser using its LOCAL ENGINE.
- **Desktop GUI**: Swing app with live UTF-8 byte/code-point counts, clipboard copy/paste and `.txt` load/save.
- **Console CLI**: interactive encode/decode prompts.

## Files

| File | Purpose |
| --- | --- |
| `StegoGlyph.java` | Codec, web server, CLI, Swing GUI and self-test |
| `stegoglyph.html` | Web terminal UI (local JS engine or server `/api` mode) |
| `Dockerfile` | Multi-stage build (JDK 17 → JRE 17), runs the self-test at build time |
| `.github/workflows/java-ci.yml` | Compiles and runs the self-test on every push and PR |

## Build and run

```bash
javac -encoding UTF-8 StegoGlyph.java

java -Dfile.encoding=UTF-8 StegoGlyph          # web server → http://localhost:8080
java -Dfile.encoding=UTF-8 StegoGlyph --gui    # desktop app
java -Dfile.encoding=UTF-8 StegoGlyph --cli    # console
java -Dfile.encoding=UTF-8 StegoGlyph --test   # self-test
```

## Deploy (Render)

Create a Docker Web Service from this repository. Render injects `PORT` automatically and builds from the included `Dockerfile`.
