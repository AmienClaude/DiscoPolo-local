package dp;

import static dp.Json.*;

import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.List;
import java.util.Timer;
import java.util.concurrent.*;
import java.util.prefs.Preferences;
import javax.imageio.ImageIO;
import javax.swing.*;

/** DiscoPolo for the computer. */
public final class Client {
    private static final Color RAIL = new Color(0x1e1f22), SIDE = new Color(0x2b2d31),
        CHAT = new Color(0x313338), INPUT = new Color(0x383a40), TEXT = new Color(0xdbdee1),
        MUTED = new Color(0x949ba4), BLUE = new Color(0x5865f2);

    /** A row in one of the lists on the left. */
    record Entry(String id, String name, int type) {
        public String toString() { return name; }
    }

    private final Preferences prefs = Preferences.userRoot().node("discopolo");
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final Map<String, ImageIcon> avatars = new ConcurrentHashMap<>();
    private HostApi api;
    private WebSocket gateway;
    private Timer heartbeat;
    private Voice voice;

    private final JFrame frame = new JFrame("DiscoPolo");
    private final DefaultListModel<Entry> servers = new DefaultListModel<>();
    private final DefaultListModel<Entry> channels = new DefaultListModel<>();
    private final DefaultListModel<Entry> people = new DefaultListModel<>();
    private final DefaultListModel<Map<String, Object>> messages = new DefaultListModel<>();
    private final JList<Entry> serverList = list(servers, RAIL);
    private final JList<Entry> channelList = list(channels, SIDE);
    private final JList<Entry> peopleList = list(people, SIDE);
    private final JList<Map<String, Object>> messageList = new JList<>(messages);
    private final JTextField input = new JTextField();
    private final JLabel title = label(" ", 16);
    private final JLabel typing = label(" ", 11);
    private final JPanel callBar = new JPanel(new FlowLayout(FlowLayout.LEFT));
    private final JLabel callPeople = label(" ", 12);
    private final JButton join = new JButton("Do\u0142\u0105cz do rozmowy");
    private final JButton mute = new JButton("Wycisz");
    private final JButton leave = new JButton("Roz\u0142\u0105cz");
    private String guild, channel;
    private int channelType;
    private long lastTyping;

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new Client().connect());
    }

    private static JLabel label(String text, int size) {
        JLabel l = new JLabel(text);
        l.setForeground(TEXT);
        l.setFont(l.getFont().deriveFont((float) size));
        // never interpret names from others as HTML
        l.putClientProperty("html.disable", Boolean.TRUE);
        return l;
    }

    private static <T> JList<T> list(ListModel<T> model, Color background) {
        JList<T> list = new JList<>(model);
        list.setBackground(background);
        list.setForeground(TEXT);
        list.setSelectionBackground(INPUT);
        list.setSelectionForeground(Color.WHITE);
        list.setFixedCellHeight(30);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new DefaultListCellRenderer() {
            public Component getListCellRendererComponent(JList<?> l, Object value, int index,
                boolean selected, boolean focus) {
                putClientProperty("html.disable", Boolean.TRUE);
                super.getListCellRendererComponent(l, value, index, selected, false);
                setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 10));
                return this;
            }
        });
        return list;
    }

    private void connect() {
        JTextField address = new JTextField(prefs.get("address", ""), 20);
        JTextField nick = new JTextField(prefs.get("nick", ""));
        JPasswordField password = new JPasswordField();
        JPasswordField hostPassword = new JPasswordField();
        JPanel panel = new JPanel(new GridLayout(0, 1, 2, 2));
        for (Object[] row : new Object[][]{{"IP hosta (np. 192.168.1.10:8420)", address},
            {"Tw\u00f3j nick", nick}, {"Twoje has\u0142o (min. 4 znaki)", password},
            {"Has\u0142o hosta (je\u015bli jest)", hostPassword}}) {
            panel.add(new JLabel((String) row[0]));
            panel.add((Component) row[1]);
        }
        if (JOptionPane.showConfirmDialog(null, panel, "DiscoPolo \u2014 po\u0142\u0105cz",
            JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) {
            System.exit(0);
        }
        try {
            api = new HostApi(address.getText());
            api.login(nick.getText().trim(), new String(password.getPassword()),
                new String(hostPassword.getPassword()));
        }
        catch (Exception e) {
            error(e);
            connect();
            return;
        }
        prefs.put("address", address.getText().trim());
        prefs.put("nick", nick.getText().trim());
        build();
        openGateway();
        reload();
    }

    private void error(Exception e) {
        String text = e instanceof java.net.ConnectException || e instanceof java.net.http.HttpTimeoutException
            ? "Nie mo\u017cna po\u0142\u0105czy\u0107 z hostem. Sprawd\u017a IP, port i czy host dzia\u0142a."
            : String.valueOf(e.getMessage());
        JOptionPane.showMessageDialog(frame.isVisible() ? frame : null, text);
    }

    interface Job { void run() throws Exception; }

    /** Network work away from the window thread. */
    private void background(Job job) {
        work.execute(() -> {
            try { job.run(); }
            catch (Exception e) { SwingUtilities.invokeLater(() -> error(e)); }
        });
    }

    private JButton button(String text, Runnable action) {
        JButton b = new JButton(text);
        b.addActionListener(e -> action.run());
        return b;
    }

    private void build() {
        JPanel serverSide = new JPanel(new BorderLayout());
        serverSide.add(new JScrollPane(serverList));
        JPanel serverButtons = new JPanel(new GridLayout(0, 1));
        serverButtons.add(button("Nowy serwer", this::newServer));
        serverButtons.add(button("Do\u0142\u0105cz", this::joinServer));
        serverSide.add(serverButtons, BorderLayout.SOUTH);
        serverSide.setPreferredSize(new Dimension(150, 0));

        JPanel channelSide = new JPanel(new BorderLayout());
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(channelList),
            new JScrollPane(peopleList));
        split.setResizeWeight(0.6);
        channelSide.add(split);
        JPanel own = new JPanel(new GridLayout(0, 1));
        own.add(button("Nowy kana\u0142", this::newChannel));
        own.add(button("Zmie\u0144 nick", this::changeName));
        own.add(button("Zmie\u0144 avatar", this::changeAvatar));
        channelSide.add(own, BorderLayout.SOUTH);
        channelSide.setPreferredSize(new Dimension(190, 0));

        messageList.setBackground(CHAT);
        messageList.setCellRenderer(this::renderMessage);
        messageList.addMouseListener(new MouseAdapter() {
            public void mousePressed(MouseEvent e) { messageClick(e); }
            public void mouseReleased(MouseEvent e) { if (e.isPopupTrigger()) messageMenu(e); }
        });

        JPanel header = new JPanel(new BorderLayout());
        header.setBackground(CHAT);
        header.setBorder(BorderFactory.createEmptyBorder(6, 10, 6, 10));
        header.add(title);
        header.add(join, BorderLayout.EAST);
        callBar.setBackground(SIDE);
        callBar.add(mute);
        callBar.add(leave);
        callBar.add(callPeople);
        callBar.setVisible(false);
        JPanel top = new JPanel(new BorderLayout());
        top.add(header, BorderLayout.NORTH);
        top.add(callBar);
        join.setVisible(false);
        join.addActionListener(e -> startCall());
        mute.addActionListener(e -> {
            if (voice != null) {
                voice.muted = !voice.muted;
                mute.setText(voice.muted ? "W\u0142\u0105cz mikrofon" : "Wycisz");
            }
        });
        leave.addActionListener(e -> endCall());

        input.setBackground(INPUT);
        input.setForeground(TEXT);
        input.setCaretColor(TEXT);
        input.addActionListener(e -> sendText());
        input.addKeyListener(new KeyAdapter() {
            public void keyTyped(KeyEvent e) {
                if (channel != null && System.currentTimeMillis() - lastTyping > 8000) {
                    lastTyping = System.currentTimeMillis();
                    String to = channel;
                    background(() -> api.call("POST", "/channels/" + to + "/typing", obj()));
                }
            }
        });
        typing.setForeground(MUTED);
        JPanel bottom = new JPanel(new BorderLayout(6, 0));
        bottom.setBackground(CHAT);
        bottom.setBorder(BorderFactory.createEmptyBorder(4, 8, 8, 8));
        bottom.add(typing, BorderLayout.NORTH);
        bottom.add(button("+ Plik", this::sendFile), BorderLayout.WEST);
        bottom.add(input);
        bottom.add(button("Wy\u015blij", this::sendText), BorderLayout.EAST);

        JPanel chat = new JPanel(new BorderLayout());
        chat.add(top, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(messageList);
        scroll.getVerticalScrollBar().setUnitIncrement(20);
        chat.add(scroll);
        chat.add(bottom, BorderLayout.SOUTH);

        JPanel left = new JPanel(new BorderLayout());
        left.add(serverSide, BorderLayout.WEST);
        left.add(channelSide);
        frame.add(left, BorderLayout.WEST);
        frame.add(chat);
        frame.setSize(1100, 720);
        frame.setLocationRelativeTo(null);
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setVisible(true);

        serverList.addListSelectionListener(e -> {
            Entry s = serverList.getSelectedValue();
            if (!e.getValueIsAdjusting() && s != null) openServer(s.id());
        });
        channelList.addListSelectionListener(e -> {
            Entry c = channelList.getSelectedValue();
            if (!e.getValueIsAdjusting() && c != null) {
                peopleList.clearSelection();
                openChannel(c.id(), c.name(), c.type());
            }
        });
        peopleList.addListSelectionListener(e -> {
            Entry p = peopleList.getSelectedValue();
            if (!e.getValueIsAdjusting() && p != null) {
                channelList.clearSelection();
                background(() -> {
                    var dm = map(api.call("POST", "/users/@me/channels", obj("recipient_id", p.id())));
                    SwingUtilities.invokeLater(() -> openChannel((String) dm.get("id"), p.name(), 1));
                });
            }
        });
    }

    // ------------------------------------------------------------ data

    private void reload() {
        background(() -> {
            var mine = Json.list(api.call("GET", "/users/@me/guilds", null));
            var others = Json.list(api.call("GET", "/users/@me/relationships", null));
            SwingUtilities.invokeLater(() -> {
                String selected = guild;
                people.clear();
                for (Object o : others) {
                    var user = map(map(o).get("user"));
                    people.addElement(new Entry((String) user.get("id"),
                        "@ " + user.get("global_name"), 1));
                }
                servers.clear();
                int index = 0;
                for (Object o : mine) {
                    var g = map(o);
                    if (g.get("id").equals(selected)) index = servers.size();
                    servers.addElement(new Entry((String) g.get("id"), (String) g.get("name"), 0));
                }
                serverList.setSelectedIndex(index);
                if (selected != null) openServer(selected);
            });
        });
    }

    private void openServer(String id) {
        guild = id;
        background(() -> {
            var all = Json.list(api.call("GET", "/guilds/" + id + "/channels", null));
            SwingUtilities.invokeLater(() -> {
                if (!id.equals(guild)) return;
                channels.clear();
                for (Object o : all) {
                    var c = map(o);
                    int type = ((Long) c.get("type")).intValue();
                    channels.addElement(new Entry((String) c.get("id"),
                        (type == 2 ? "\ud83d\udd0a " : "# ") + c.get("name"), type));
                }
                boolean found = false;
                for (int i = 0; i < channels.size(); i++) {
                    if (channels.get(i).id().equals(channel)) found = true;
                }
                if (!found && !channels.isEmpty() && (channel == null || channelType != 1)) {
                    channelList.setSelectedIndex(0);
                }
            });
        });
    }

    private void openChannel(String id, String name, int type) {
        channel = id;
        channelType = type;
        title.setText(name);
        join.setVisible(type != 0);
        typing.setText(" ");
        messages.clear();
        background(() -> {
            var all = Json.list(api.call("GET", "/channels/" + id + "/messages?limit=100", null));
            SwingUtilities.invokeLater(() -> {
                if (!id.equals(channel)) return;
                messages.clear();
                for (int i = all.size() - 1; i >= 0; i--) messages.addElement(map(all.get(i)));
                scrollDown();
            });
        });
    }

    private void scrollDown() {
        if (!messages.isEmpty()) messageList.ensureIndexIsVisible(messages.size() - 1);
    }

    private ImageIcon avatar(Map<String, Object> user) {
        String hash = str(user.get("avatar"), null);
        if (hash == null) return null;
        String key = user.get("id") + "/" + hash;
        ImageIcon icon = avatars.get(key);
        if (icon == null) {
            avatars.put(key, icon = new ImageIcon(new BufferedImage(36, 36, BufferedImage.TYPE_INT_ARGB)));
            ImageIcon target = icon;
            work.execute(() -> {
                try {
                    var image = ImageIO.read(new ByteArrayInputStream(
                        api.download(api.base + "/avatars/" + key + ".png")));
                    target.setImage(image.getScaledInstance(36, 36, Image.SCALE_SMOOTH));
                    new ImageIcon(target.getImage());
                    SwingUtilities.invokeLater(messageList::repaint);
                }
                catch (Exception ignored) { }
            });
        }
        return icon;
    }

    private Component renderMessage(JList<? extends Map<String, Object>> l, Map<String, Object> m,
        int index, boolean selected, boolean focus) {
        var author = map(m.get("author"));
        JPanel row = new JPanel(new BorderLayout(10, 0));
        row.setBackground(selected ? INPUT : CHAT);
        row.setBorder(BorderFactory.createEmptyBorder(5, 10, 5, 10));
        JLabel picture = label("", 16);
        ImageIcon icon = avatar(author);
        if (icon != null) picture.setIcon(icon);
        else {
            String name = str(author.get("global_name"), "?");
            picture.setText(name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase());
            picture.setHorizontalAlignment(SwingConstants.CENTER);
            picture.setOpaque(true);
            picture.setBackground(BLUE);
        }
        picture.setPreferredSize(new Dimension(36, 36));
        JPanel west = new JPanel(new BorderLayout());
        west.setOpaque(false);
        west.add(picture, BorderLayout.NORTH);
        row.add(west, BorderLayout.WEST);

        long time = (Long.parseLong((String) m.get("id")) >> 22) + 1420070400000L;
        JLabel head = label(author.get("global_name") + "   " +
            new SimpleDateFormat("d.MM HH:mm").format(new Date(time)) +
            (m.get("edited_timestamp") != null ? "  (edytowane)" : ""), 12);
        head.setForeground(MUTED);
        StringBuilder text = new StringBuilder();
        var reply = map(m.get("referenced_message"));
        if (!reply.isEmpty()) {
            text.append("\u21aa ").append(map(reply.get("author")).get("global_name")).append(": ")
                .append(reply.get("content")).append('\n');
        }
        text.append(m.get("content"));
        for (Object o : Json.list(m.get("attachments"))) {
            text.append("\n\ud83d\udcce ").append(map(o).get("filename")).append("  (kliknij 2x, aby zapisa\u0107)");
        }
        for (Object o : Json.list(m.get("reactions"))) {
            text.append("\n").append(map(map(o).get("emoji")).get("name")).append(' ').append(map(o).get("count"));
        }
        JTextArea body = new JTextArea(text.toString().strip());
        body.setLineWrap(true);
        body.setWrapStyleWord(true);
        body.setOpaque(false);
        body.setForeground(TEXT);
        body.setSize(Math.max(200, l.getWidth() - 80), Short.MAX_VALUE);
        JPanel center = new JPanel(new BorderLayout());
        center.setOpaque(false);
        center.add(head, BorderLayout.NORTH);
        center.add(body);
        row.add(center);
        return row;
    }

    // ------------------------------------------------------------ actions

    private void sendText() {
        String text = input.getText().trim();
        String to = channel;
        if (text.isEmpty() || to == null) return;
        input.setText("");
        background(() -> api.call("POST", "/channels/" + to + "/messages", obj("content", text)));
    }

    private void sendFile() {
        if (channel == null) return;
        JFileChooser chooser = new JFileChooser();
        if (chooser.showOpenDialog(frame) != JFileChooser.APPROVE_OPTION) return;
        File file = chooser.getSelectedFile();
        String to = channel, text = input.getText().trim();
        if (file.length() > 25 * 1024 * 1024) {
            JOptionPane.showMessageDialog(frame, "Plik mo\u017ce mie\u0107 najwy\u017cej 25 MB");
            return;
        }
        input.setText("");
        background(() -> api.sendFile(to, file.getName(), Files.readAllBytes(file.toPath()), text));
    }

    private void messageClick(MouseEvent e) {
        int index = messageList.locationToIndex(e.getPoint());
        if (index < 0) return;
        messageList.setSelectedIndex(index);
        if (e.isPopupTrigger()) messageMenu(e);
        var files = Json.list(messages.get(index).get("attachments"));
        if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e) && !files.isEmpty()) {
            var file = map(files.get(0));
            JFileChooser chooser = new JFileChooser();
            chooser.setSelectedFile(new File((String) file.get("filename")));
            if (chooser.showSaveDialog(frame) != JFileChooser.APPROVE_OPTION) return;
            File target = chooser.getSelectedFile();
            background(() -> Files.write(target.toPath(), api.download((String) file.get("url"))));
        }
    }

    private void messageMenu(MouseEvent e) {
        var m = messageList.getSelectedValue();
        if (m == null) return;
        String route = "/channels/" + m.get("channel_id") + "/messages/" + m.get("id");
        boolean mine = map(m.get("author")).get("id").equals(api.userId);
        JPopupMenu menu = new JPopupMenu();
        JMenuItem copy = menu.add("Kopiuj tekst");
        copy.addActionListener(a -> Toolkit.getDefaultToolkit().getSystemClipboard().setContents(
            new java.awt.datatransfer.StringSelection((String) m.get("content")), null));
        for (String emoji : new String[]{"\ud83d\udc4d", "\u2764\ufe0f", "\ud83d\ude02"}) {
            menu.add("Reakcja " + emoji).addActionListener(a -> background(() -> {
                api.call("PUT", route + "/reactions/" + HostApi.encode(emoji) + "/@me", null);
            }));
        }
        if (mine) {
            menu.add("Edytuj").addActionListener(a -> {
                String text = JOptionPane.showInputDialog(frame, "Nowa tre\u015b\u0107", m.get("content"));
                if (text != null) background(() -> api.call("PATCH", route, obj("content", text)));
            });
        }
        // the host refuses if this is someone else's message and you do not own the server
        menu.add("Usu\u0144").addActionListener(a -> background(() -> api.call("DELETE", route, null)));
        menu.show(messageList, e.getX(), e.getY());
    }

    private String ask(String question) {
        String text = JOptionPane.showInputDialog(frame, question);
        return text == null || text.isBlank() ? null : text.trim();
    }

    private void newServer() {
        String name = ask("Nazwa serwera");
        if (name == null) return;
        background(() -> {
            guild = (String) map(api.call("POST", "/guilds", obj("name", name))).get("id");
            reload();
        });
    }

    private void joinServer() {
        background(() -> {
            List<Entry> all = new ArrayList<>();
            for (Object o : Json.list(api.call("GET", "/discopolo/guilds", null))) {
                var g = map(o);
                if (!Boolean.TRUE.equals(g.get("joined"))) {
                    all.add(new Entry((String) g.get("id"), (String) g.get("name"), 0));
                }
            }
            SwingUtilities.invokeLater(() -> {
                if (all.isEmpty()) {
                    JOptionPane.showMessageDialog(frame, "Jeste\u015b ju\u017c na wszystkich serwerach.");
                    return;
                }
                Entry chosen = (Entry) JOptionPane.showInputDialog(frame, "Serwer", "Do\u0142\u0105cz",
                    JOptionPane.PLAIN_MESSAGE, null, all.toArray(), all.get(0));
                if (chosen == null) return;
                background(() -> {
                    api.call("POST", "/discopolo/guilds/" + chosen.id() + "/join", obj());
                    guild = chosen.id();
                    reload();
                });
            });
        });
    }

    private void newChannel() {
        String to = guild;
        if (to == null) return;
        JTextField name = new JTextField(20);
        JCheckBox voiceChannel = new JCheckBox("Kana\u0142 g\u0142osowy");
        if (JOptionPane.showConfirmDialog(frame, new Object[]{"Nazwa kana\u0142u", name, voiceChannel},
            "Nowy kana\u0142", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        background(() -> {
            api.call("POST", "/guilds/" + to + "/channels",
                obj("name", name.getText(), "type", voiceChannel.isSelected() ? 2 : 0));
            SwingUtilities.invokeLater(() -> openServer(to));
        });
    }

    private void changeName() {
        String name = ask("Nowy nick");
        if (name == null) return;
        background(() -> {
            api.call("PATCH", "/users/@me", obj("global_name", name));
            SwingUtilities.invokeLater(() -> {
                if (channel != null) openChannel(channel, title.getText(), channelType);
            });
        });
    }

    private void changeAvatar() {
        JFileChooser chooser = new JFileChooser();
        chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("Obrazy", "png", "jpg", "jpeg"));
        if (chooser.showOpenDialog(frame) != JFileChooser.APPROVE_OPTION) return;
        File file = chooser.getSelectedFile();
        background(() -> {
            BufferedImage full = ImageIO.read(file);
            if (full == null) throw new java.io.IOException("To nie jest obrazek PNG/JPG");
            int side = Math.min(full.getWidth(), full.getHeight());
            BufferedImage small = new BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = small.createGraphics();
            g.drawImage(full.getSubimage((full.getWidth() - side) / 2, (full.getHeight() - side) / 2,
                side, side).getScaledInstance(256, 256, Image.SCALE_SMOOTH), 0, 0, null);
            g.dispose();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            ImageIO.write(small, "png", bytes);
            api.call("PATCH", "/users/@me", obj("avatar",
                "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes.toByteArray())));
            SwingUtilities.invokeLater(() -> {
                if (channel != null) openChannel(channel, title.getText(), channelType);
            });
        });
    }

    // ------------------------------------------------------------ calls

    private void startCall() {
        endCall();
        String to = channel;
        background(() -> {
            Voice started = new Voice(api, to,
                names -> SwingUtilities.invokeLater(() ->
                    callPeople.setText("W rozmowie: " + String.join(", ", names))),
                () -> SwingUtilities.invokeLater(this::endCall));
            SwingUtilities.invokeLater(() -> {
                voice = started;
                mute.setText("Wycisz");
                callBar.setVisible(true);
                if (!started.hasMicrophone()) {
                    JOptionPane.showMessageDialog(frame, "Brak mikrofonu \u2014 tylko s\u0142uchasz.");
                }
            });
        });
    }

    private void endCall() {
        if (voice != null) voice.close();
        voice = null;
        callBar.setVisible(false);
        callPeople.setText(" ");
    }

    // ------------------------------------------------------------ realtime

    private void openGateway() {
        work.execute(() -> {
            try {
                gateway = api.socket("/", text -> SwingUtilities.invokeLater(() -> event(text)),
                    data -> { }, () -> SwingUtilities.invokeLater(this::reconnect));
            }
            catch (Exception e) {
                SwingUtilities.invokeLater(this::reconnect);
            }
        });
    }

    private boolean reconnecting;

    private void reconnect() {
        if (reconnecting) return;
        reconnecting = true;
        if (heartbeat != null) heartbeat.cancel();
        frame.setTitle("DiscoPolo \u2014 brak po\u0142\u0105czenia, pr\u00f3buj\u0119 ponownie\u2026");
        javax.swing.Timer later = new javax.swing.Timer(3000, e -> {
            reconnecting = false;
            openGateway();
        });
        later.setRepeats(false);
        later.start();
    }

    private void event(String text) {
        var message = map(parse(text));
        var d = map(message.get("d"));
        if (Long.valueOf(10).equals(message.get("op"))) {
            work.execute(() -> gateway.sendText(write(obj("op", 2, "d", obj("token", api.token))), true));
            if (heartbeat != null) heartbeat.cancel();
            heartbeat = new Timer(true);
            heartbeat.schedule(new TimerTask() {
                public void run() {
                    work.execute(() -> gateway.sendText("{\"op\":1,\"d\":null}", true));
                }
            }, 25000, 25000);
            return;
        }
        String type = str(message.get("t"), "");
        if (type.equals("READY")) {
            frame.setTitle("DiscoPolo \u2014 " + map(d.get("user")).get("global_name"));
            if (channel != null) openChannel(channel, title.getText(), channelType);
            return;
        }
        String where = str(d.get("channel_id"), "");
        if (!where.equals(channel)) {
            if (type.equals("MESSAGE_CREATE") && !api.userId.equals(map(d.get("author")).get("id"))) {
                Toolkit.getDefaultToolkit().beep();
                frame.setTitle("DiscoPolo \u2014 nowa wiadomo\u015b\u0107 od " + map(d.get("author")).get("global_name"));
            }
            return;
        }
        switch (type) {
            case "MESSAGE_CREATE" -> {
                messages.addElement(d);
                typing.setText(" ");
                scrollDown();
            }
            case "MESSAGE_UPDATE" -> {
                for (int i = 0; i < messages.size(); i++) {
                    if (messages.get(i).get("id").equals(d.get("id"))) messages.set(i, d);
                }
            }
            case "MESSAGE_DELETE" -> {
                for (int i = messages.size() - 1; i >= 0; i--) {
                    if (messages.get(i).get("id").equals(d.get("id"))) messages.remove(i);
                }
            }
            case "MESSAGE_REACTION_ADD", "MESSAGE_REACTION_REMOVE" -> openChannel(channel, title.getText(), channelType);
            case "TYPING_START" -> {
                if (api.userId.equals(d.get("user_id"))) return;
                typing.setText(map(map(d.get("member")).get("user")).get("global_name") + " pisze\u2026");
                javax.swing.Timer clear = new javax.swing.Timer(8000, e -> typing.setText(" "));
                clear.setRepeats(false);
                clear.start();
            }
            default -> { }
        }
    }
}
