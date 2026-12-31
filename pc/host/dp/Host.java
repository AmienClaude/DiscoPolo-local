package dp;

import java.awt.*;
import java.io.IOException;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import javax.swing.*;

/** DiscoPolo Host: the window with which one person runs the whole thing. */
public final class Host {
    private static Server server;

    public static void main(String[] args) throws Exception {
        Path dir = Paths.get(System.getProperty("user.home"), "DiscoPoloHost");
        int port = 8420;
        String password = "";
        boolean gui = true;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--nogui")) gui = false;
            else if (args[i].equals("--port")) port = Integer.parseInt(args[++i]);
            else if (args[i].equals("--data")) dir = Paths.get(args[++i]);
            else if (args[i].equals("--password")) password = args[++i];
        }
        if (gui && !GraphicsEnvironment.isHeadless()) {
            Path data = dir;
            int p = port;
            SwingUtilities.invokeLater(() -> window(data, p));
            return;
        }
        server = new Server(dir, password);
        System.out.println("DiscoPolo Host dziala na porcie " + server.start(port));
        for (String a : addresses()) System.out.println("Adres dla znajomych: " + a + ":" + port);
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop));
    }

    static List<String> addresses() {
        List<String> result = new ArrayList<>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses())) {
                    if (a instanceof Inet4Address) result.add(a.getHostAddress());
                }
            }
        }
        catch (SocketException ignored) { }
        return result;
    }

    private static void window(Path dir, int defaultPort) {
        try { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); }
        catch (Exception ignored) { }
        JFrame frame = new JFrame("DiscoPolo Host");
        JTextField port = new JTextField(Integer.toString(defaultPort), 6);
        JPasswordField password = new JPasswordField(14);
        JButton button = new JButton("Uruchom serwer");
        JTextArea info = new JTextArea(14, 46);
        info.setEditable(false);
        info.setLineWrap(true);
        info.setWrapStyleWord(true);
        info.setText("Kliknij \u201eUruchom serwer\u201d.\n\nDane (konta, wiadomo\u015bci, pliki) s\u0105 w folderze:\n" + dir);

        JPanel top = new JPanel(new GridLayout(0, 2, 8, 8));
        top.add(new JLabel("Port:"));
        top.add(port);
        top.add(new JLabel("Has\u0142o dla nowych os\u00f3b (opcjonalne):"));
        top.add(password);

        javax.swing.Timer status = new javax.swing.Timer(2000, e -> {
            if (server != null) frame.setTitle("DiscoPolo Host \u2014 online: " + server.api.onlineCount());
        });
        button.addActionListener(e -> {
            if (server != null) {
                server.stop();
                server = null;
                status.stop();
                frame.setTitle("DiscoPolo Host");
                button.setText("Uruchom serwer");
                info.setText("Serwer zatrzymany.");
                port.setEnabled(true);
                password.setEnabled(true);
                return;
            }
            try {
                int p = Integer.parseInt(port.getText().trim());
                server = new Server(dir, new String(password.getPassword()));
                server.start(p);
                StringBuilder b = new StringBuilder("Serwer dzia\u0142a. Podaj znajomym jeden z adres\u00f3w.\n\n");
                b.append("Ta sama sie\u0107 Wi-Fi / VPN:\n");
                for (String a : addresses()) b.append("    ").append(a).append(':').append(p).append('\n');
                b.append("\nPrzez internet: przekieruj w routerze port TCP ").append(p)
                    .append(" na ten komputer i podaj swoje publiczne IP.\n\n")
                    .append("Po\u0142\u0105czenie nie jest szyfrowane: nie u\u017cywaj hase\u0142 z innych serwis\u00f3w. ")
                    .append("Bez VPN ustaw has\u0142o dla nowych os\u00f3b.\n\n")
                    .append("Je\u015bli Windows zapyta o zapor\u0119, kliknij \u201eZezw\u00f3l\u201d.\nDane: ").append(dir);
                info.setText(b.toString());
                button.setText("Zatrzymaj serwer");
                port.setEnabled(false);
                password.setEnabled(false);
                status.start();
            }
            catch (IOException | RuntimeException ex) {
                server = null;
                JOptionPane.showMessageDialog(frame, "Nie mo\u017cna uruchomi\u0107: " + ex.getMessage());
            }
        });

        JPanel root = new JPanel(new BorderLayout(10, 10));
        root.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        root.add(top, BorderLayout.NORTH);
        root.add(new JScrollPane(info));
        root.add(button, BorderLayout.SOUTH);
        frame.setContentPane(root);
        frame.pack();
        frame.setLocationRelativeTo(null);
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> { if (server != null) server.stop(); }));
        frame.setVisible(true);
    }
}
