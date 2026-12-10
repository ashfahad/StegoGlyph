import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.BreakIterator;
import java.util.Arrays;
import java.util.Locale;
import java.util.Scanner;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.text.JTextComponent;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * StegoGlyph - hides UTF-8 messages inside a visible carrier using invisible Unicode characters.
 *
 *   java StegoGlyph          web server (stegoglyph.html + /api/encode + /api/decode)
 *   java StegoGlyph --gui    Swing desktop app
 *   java StegoGlyph --cli    interactive console
 *   java StegoGlyph --test   self-test
 */
public class StegoGlyph {

    private static final int START = 0x2062; // INVISIBLE TIMES     (payload start)
    private static final int END = 0x2063;   // INVISIBLE SEPARATOR (payload end)
    private static final int VS = 0xFE00;    // VARIATION SELECTOR-1..16 = one nibble each

    // ---------------------------------------------------------------- codec

    static String encode(String secret, String carrier) {
        if (secret == null || secret.isEmpty()) throw new IllegalArgumentException("Secret message cannot be empty.");
        if (carrier == null || carrier.trim().isEmpty()) throw new IllegalArgumentException("Carrier emoji cannot be empty.");
        byte[] data = secret.getBytes(UTF_8);
        StringBuilder sb = new StringBuilder(carrier).appendCodePoint(START);
        for (byte b : data) appendByte(sb, b & 0xFF);
        appendByte(sb, checksum(data));
        return sb.appendCodePoint(END).toString();
    }

    static String decode(String text) {
        if (text == null || text.isEmpty()) throw new IllegalArgumentException("Input text is empty.");
        int[] cps = text.codePoints().toArray();
        int start = -1, end = -1;
        for (int i = 0; i < cps.length; i++) {
            if (cps[i] == START && start < 0) start = i;
            else if (cps[i] == END && start >= 0) { end = i; break; }
        }
        if (end <= start + 1) throw new IllegalArgumentException("No valid StegoGlyph payload markers found."); // also covers missing markers
        for (int i = start + 1; i < end; i++) {
            if (cps[i] < VS || cps[i] > VS + 15) throw new IllegalArgumentException("Unexpected non-selector code point inside payload.");
        }
        int nibbles = end - start - 1;
        if (nibbles < 4 || nibbles % 2 != 0) throw new IllegalArgumentException("Corrupted StegoGlyph nibble stream.");
        byte[] all = new byte[nibbles / 2];
        for (int i = 0; i < all.length; i++) {
            all[i] = (byte) (((cps[start + 1 + 2 * i] - VS) << 4) | (cps[start + 2 + 2 * i] - VS));
        }
        byte[] msg = Arrays.copyOf(all, all.length - 1);
        if (checksum(msg) != (all[all.length - 1] & 0xFF)) {
            throw new IllegalArgumentException("Checksum mismatch: message may be corrupted or tampered.");
        }
        return new String(msg, UTF_8);
    }

    private static void appendByte(StringBuilder sb, int value) {
        sb.appendCodePoint(VS + (value >>> 4)).appendCodePoint(VS + (value & 0x0F));
    }

    /** 8-bit rotated XOR checksum, seed 0x5A, rotate left 1 bit per byte. */
    private static int checksum(byte[] data) {
        int x = 0x5A;
        for (byte b : data) {
            x ^= b & 0xFF;
            x = ((x << 1) | (x >>> 7)) & 0xFF;
        }
        return x;
    }

    /** Number of user-perceived characters (a ZWJ emoji sequence counts once). */
    static int graphemeCount(String text) {
        BreakIterator it = BreakIterator.getCharacterInstance(Locale.ROOT);
        it.setText(text);
        int n = 0;
        while (it.next() != BreakIterator.DONE) n++;
        return n;
    }

    // ----------------------------------------------------------------- entry

    public static void main(String[] args) throws IOException {
        switch (args.length > 0 ? args[0].toLowerCase(Locale.ROOT) : "") {
            case "--cli" -> runCli();
            case "--gui" -> Gui.launch();
            case "--test" -> selfTest();
            default -> runServer();
        }
    }

    // ------------------------------------------------------------------- web

    private static void runServer() throws IOException {
        int port = 8080;
        String env = System.getenv("PORT");
        if (env != null) {
            try { port = Integer.parseInt(env.trim()); } catch (NumberFormatException ignored) { }
        }
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/", StegoGlyph::serveHtml);
        server.createContext("/api/encode", ex -> api(ex, true));
        server.createContext("/api/decode", ex -> api(ex, false));
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        System.out.println("StegoGlyph server listening on port " + port);
    }

    private static void serveHtml(HttpExchange ex) throws IOException {
        boolean head = "HEAD".equalsIgnoreCase(ex.getRequestMethod());
        if (!head && !"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            send(ex, 405, "text/plain", "Method Not Allowed", false);
            return;
        }
        Path page = Path.of("stegoglyph.html");
        if (Files.isRegularFile(page)) send(ex, 200, "text/html", Files.readString(page, UTF_8), head);
        else send(ex, 404, "text/plain", "stegoglyph.html not found", head);
    }

    private static void api(HttpExchange ex, boolean isEncode) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            send(ex, 405, "application/json", "{\"ok\":false,\"error\":\"Use POST /api/" + (isEncode ? "encode" : "decode") + "\"}", false);
            return;
        }
        String body = new String(ex.getRequestBody().readAllBytes(), UTF_8);
        int status = 200;
        String json;
        try {
            String result;
            if (isEncode) {
                result = encode(field(body, "secret"), field(body, "carrier"));
            } else {
                String text = field(body, "encoded");
                result = decode(text.isEmpty() ? field(body, "text") : text);
            }
            json = "{\"ok\":true,\"" + (isEncode ? "encoded" : "decoded") + "\":\"" + escape(result) + "\"}";
        } catch (Exception e) {
            status = 400;
            json = "{\"ok\":false,\"error\":\"" + escape(e.getMessage()) + "\"}";
        }
        send(ex, status, "application/json", json, false);
    }

    private static void send(HttpExchange ex, int status, String type, String body, boolean headOnly) throws IOException {
        byte[] bytes = body.getBytes(UTF_8);
        ex.getResponseHeaders().set("Content-Type", type + "; charset=UTF-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, headOnly ? -1 : bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            if (!headOnly) os.write(bytes);
        }
    }

    /** Minimal JSON reader: returns the string value of the first "key": "..." (or "" if absent). */
    private static String field(String json, String key) {
        int k = json.indexOf("\"" + key + "\"");
        int colon = k < 0 ? -1 : json.indexOf(':', k);
        int quote = colon < 0 ? -1 : json.indexOf('"', colon + 1);
        if (quote < 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = quote + 1; i < json.length() && json.charAt(i) != '"'; i++) {
            char c = json.charAt(i);
            if (c != '\\' || i + 1 >= json.length()) { sb.append(c); continue; }
            c = json.charAt(++i);
            switch (c) {
                case 'b' -> sb.append('\b');
                case 'f' -> sb.append('\f');
                case 'n' -> sb.append('\n');
                case 'r' -> sb.append('\r');
                case 't' -> sb.append('\t');
                case 'u' -> {
                    if (i + 4 < json.length()) {
                        sb.append((char) Integer.parseInt(json.substring(i + 1, i + 5), 16));
                        i += 4;
                    }
                }
                default -> sb.append(c); // \" \\ \/
            }
        }
        return sb.toString();
    }

    private static String escape(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : (s == null ? "" : s).toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c < 0x20 ? String.format("\\u%04x", (int) c) : String.valueOf(c));
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------- cli

    private static void runCli() {
        Scanner in = new Scanner(System.in, UTF_8);
        System.out.println("=== StegoGlyph Console CLI ===");
        System.out.println("Commands: encode | decode | exit");
        while (in.hasNextLine()) {
            String cmd = in.nextLine().trim().toLowerCase(Locale.ROOT);
            if (cmd.equals("exit")) break;
            try {
                switch (cmd) {
                    case "encode" -> {
                        String carrier = ask(in, "Carrier emoji: ");
                        String secret = ask(in, "Secret message: ");
                        System.out.println("Encoded: " + encode(secret, carrier));
                    }
                    case "decode" -> System.out.println("Decoded: " + decode(ask(in, "Encoded text: ")));
                    default -> System.out.println("Unknown command. Use: encode | decode | exit");
                }
            } catch (IllegalArgumentException ex) {
                System.out.println("Error: " + ex.getMessage());
            }
        }
    }

    private static String ask(Scanner in, String prompt) {
        System.out.print(prompt);
        return in.hasNextLine() ? in.nextLine() : "";
    }

    // ------------------------------------------------------------------ test

    private static void selfTest() {
        roundTrip("Hi Khalid, we will go tomorrow. 🚀", "✈️");
        roundTrip("Secret payload 123!", "👩‍💻");
        roundTrip("Unicode text: café • Tokyo • 🔐", "🛰️");

        check(graphemeCount("") == 0, "Empty string should produce 0 clusters");
        check(graphemeCount("🚀🔥") >= 2, "Expected at least 2 clusters");

        rejects(() -> encode("", "🚀"), "Empty secret should fail");
        rejects(() -> encode("hi", ""), "Empty carrier should fail");
        rejects(() -> decode(""), "Empty decode input should fail");
        rejects(() -> decode("🚀"), "Plain carrier without markers should fail");

        // flip the last checksum nibble (the char right before the END marker)
        char[] tampered = encode("Integrity check", "🛡️").toCharArray();
        int last = tampered.length - 2;
        tampered[last] = tampered[last] == '\uFE00' ? '\uFE01' : '\uFE00';
        rejects(() -> decode(new String(tampered)), "Expected checksum or payload error on tampered input");

        System.out.println("ALL STEGO-GLYPH TESTS PASSED");
    }

    private static void roundTrip(String secret, String carrier) {
        String encoded = encode(secret, carrier);
        check(encoded.startsWith(carrier), "Encoded output should start with carrier emoji");
        String decoded = decode(encoded);
        check(secret.equals(decoded), "Expected [" + secret + "] but got [" + decoded + "]");
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void rejects(Runnable action, String message) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError(message);
    }

    // ------------------------------------------------------------------- gui

    /** Swing desktop app. Kept in its own class so the server/CLI never load any AWT classes. */
    static final class Gui extends JFrame {
        private static final Font TEXT = new Font(Font.SANS_SERIF, Font.PLAIN, 14);
        private final Font emoji = emojiFont(22);

        static void launch() {
            SwingUtilities.invokeLater(() -> new Gui().setVisible(true));
        }

        private Gui() {
            super("Emoji Secret Messenger - Unicode Steganography");
            setDefaultCloseOperation(EXIT_ON_CLOSE);
            setSize(660, 500);
            setMinimumSize(new Dimension(540, 420));
            setLocationRelativeTo(null);
            JTabbedPane tabs = new JTabbedPane();
            tabs.addTab("Encode (Hide Message)", encodePanel());
            tabs.addTab("Decode (Reveal Message)", decodePanel());
            add(tabs, BorderLayout.CENTER);
        }

        private JPanel encodePanel() {
            JPanel p = panel();
            JTextArea secret = area(4, TEXT, true);
            secret.setText("Hi Khalid, we will go tomorrow.");
            JTextField carrier = new JTextField("✈️😛");
            carrier.setFont(emoji);
            JTextArea output = area(2, emoji, false);
            JLabel metrics = new JLabel();
            JLabel status = new JLabel("Ready. Encode a message, then click Copy Output.");
            JButton encodeBtn = new JButton("Encode Message");
            JButton copyBtn = new JButton("Copy Output");
            JButton loadBtn = new JButton("Load Message (.txt)");
            JButton clearBtn = new JButton("Clear");

            place(p, new JLabel("Input-1: Secret Message"), 0, 0);
            place(p, new JScrollPane(secret), 1, 0.35);
            place(p, metrics, 2, 0);
            place(p, new JLabel("Input-2: Carrier Emoji (e.g., ✈️😛 or 👩‍💻)"), 3, 0);
            place(p, carrier, 4, 0);
            place(p, buttons(encodeBtn, copyBtn, loadBtn, clearBtn), 5, 0);
            place(p, new JLabel("Output (Looks like your emoji—paste into WhatsApp, Messenger, SMS, etc.):"), 6, 0);
            place(p, new JScrollPane(output), 7, 0.25);
            place(p, status, 8, 0);

            Runnable updateMetrics = () -> {
                String msg = secret.getText();
                int bytes = msg.getBytes(UTF_8).length;
                int hidden = msg.isEmpty() ? 0 : bytes * 2 + 4;
                int carriers = graphemeCount(carrier.getText());
                metrics.setText(String.format(
                        "UTF-8 Size: %d bytes  |  Hidden Code Points: %d  |  Total Output Code Points (~%d carriers): %d",
                        bytes, hidden, carriers, carriers + hidden));
            };
            onChange(secret, updateMetrics);
            onChange(carrier, updateMetrics);
            updateMetrics.run();

            encodeBtn.addActionListener(e -> {
                try {
                    String result = encode(secret.getText(), carrier.getText());
                    output.setText(result);
                    status.setText("Encoded successfully (" + result.codePointCount(0, result.length()) + " total Unicode code points).");
                } catch (IllegalArgumentException ex) {
                    status.setText("Error: " + ex.getMessage());
                }
            });
            copyBtn.addActionListener(e -> {
                if (output.getText().isEmpty()) {
                    status.setText("Nothing to copy yet—encode a message first.");
                    return;
                }
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(output.getText()), null);
                status.setText("Copied to clipboard! Paste it anywhere and send.");
            });
            loadBtn.addActionListener(e -> {
                JFileChooser chooser = txtChooser();
                if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
                File file = chooser.getSelectedFile();
                try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(file), UTF_8))) {
                    secret.setText(r.lines().collect(Collectors.joining("\n")));
                    status.setText("Loaded message from " + file.getName() + ".");
                } catch (IOException | UncheckedIOException ex) {
                    status.setText("Failed to load file: " + ex.getMessage());
                }
            });
            clearBtn.addActionListener(e -> {
                secret.setText("");
                output.setText("");
                status.setText("Cleared message and output.");
            });
            return p;
        }

        private JPanel decodePanel() {
            JPanel p = panel();
            JTextArea input = area(2, emoji, true);
            JTextArea output = area(5, TEXT, false);
            JLabel status = new JLabel("Paste an encoded emoji to reveal the hidden message.");
            JButton pasteBtn = new JButton("Paste & Decode");
            JButton decodeBtn = new JButton("Decode Above");
            JButton saveBtn = new JButton("Save Decoded (.txt)");
            JButton clearBtn = new JButton("Clear");

            place(p, new JLabel("Paste Received Emoji Here:"), 0, 0);
            place(p, new JScrollPane(input), 1, 0.25);
            place(p, buttons(pasteBtn, decodeBtn, saveBtn, clearBtn), 2, 0);
            place(p, new JLabel("Hidden Message:"), 3, 0);
            place(p, new JScrollPane(output), 4, 0.5);
            place(p, status, 5, 0);

            Consumer<String> decodeInto = text -> {
                try {
                    String secret = decode(text);
                    output.setText(secret);
                    status.setText("Decoded message (" + secret.length() + " chars, " + secret.getBytes(UTF_8).length + " UTF-8 bytes).");
                } catch (IllegalArgumentException ex) {
                    output.setText("");
                    status.setText("Could not decode: " + ex.getMessage());
                }
            };
            decodeBtn.addActionListener(e -> decodeInto.accept(input.getText()));
            pasteBtn.addActionListener(e -> {
                try {
                    String pasted = (String) Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor);
                    input.setText(pasted);
                    decodeInto.accept(pasted);
                } catch (Exception ex) {
                    status.setText("Clipboard error: " + ex.getMessage());
                }
            });
            saveBtn.addActionListener(e -> {
                if (output.getText().isEmpty()) {
                    status.setText("Nothing to save yet—decode a message first.");
                    return;
                }
                JFileChooser chooser = txtChooser();
                chooser.setSelectedFile(new File("decoded_message.txt"));
                if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
                File file = chooser.getSelectedFile();
                if (!file.getName().toLowerCase(Locale.ROOT).endsWith(".txt")) {
                    file = new File(file.getParentFile(), file.getName() + ".txt");
                }
                try {
                    Files.writeString(file.toPath(), output.getText(), UTF_8);
                    status.setText("Saved decoded message to " + file.getName() + ".");
                } catch (IOException ex) {
                    status.setText("Failed to save file: " + ex.getMessage());
                }
            });
            clearBtn.addActionListener(e -> {
                input.setText("");
                output.setText("");
                status.setText("Cleared pasted input and decoded message.");
            });
            return p;
        }

        // ---- small layout / widget helpers

        private static JPanel panel() {
            JPanel p = new JPanel(new GridBagLayout());
            p.setBorder(BorderFactory.createEmptyBorder(14, 14, 14, 14));
            return p;
        }

        /** One full-width row; rows with weightY > 0 stretch vertically. */
        private static void place(JPanel p, Component c, int row, double weightY) {
            GridBagConstraints g = new GridBagConstraints();
            g.gridx = 0;
            g.gridy = row;
            g.weightx = 1.0;
            g.weighty = weightY;
            g.insets = new Insets(6, 6, 6, 6);
            g.fill = weightY > 0 ? GridBagConstraints.BOTH : GridBagConstraints.HORIZONTAL;
            p.add(c, g);
        }

        private static JPanel buttons(JButton... list) {
            JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
            for (JButton b : list) row.add(b);
            return row;
        }

        private static JTextArea area(int rows, Font font, boolean editable) {
            JTextArea a = new JTextArea(rows, 30);
            a.setFont(font);
            a.setEditable(editable);
            a.setLineWrap(true);
            a.setWrapStyleWord(true);
            return a;
        }

        private static JFileChooser txtChooser() {
            JFileChooser c = new JFileChooser();
            c.setFileFilter(new FileNameExtensionFilter("Text Files (*.txt)", "txt"));
            return c;
        }

        private static void onChange(JTextComponent c, Runnable r) {
            c.getDocument().addDocumentListener(new DocumentListener() {
                public void insertUpdate(DocumentEvent e) { r.run(); }
                public void removeUpdate(DocumentEvent e) { r.run(); }
                public void changedUpdate(DocumentEvent e) { r.run(); }
            });
        }

        private static Font emojiFont(int size) {
            for (String name : new String[] {"Segoe UI Emoji", "Apple Color Emoji", "Noto Color Emoji"}) {
                Font f = new Font(name, Font.PLAIN, size);
                if (!Font.DIALOG.equals(f.getFamily())) return f;
            }
            return new Font(Font.SANS_SERIF, Font.PLAIN, size);
        }
    }
}
