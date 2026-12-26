package fi.gtrxac.discord;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.util.Base64;
import android.util.Log;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.MGF1ParameterSpec;

import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocket;

import cc.nnproject.json.JSON;
import cc.nnproject.json.JSONObject;
import fi.gtrxac.bluewap.http.HTTP;
import fi.gtrxac.bluewap.http.TLSSocketFactory;
import fi.gtrxac.discord.voice.VoiceSocket;

/** Log in by scanning a code with the official Discord app on another device. */
public class QrLoginActivity extends Activity {
    private static final String TAG = "QrLogin";
    private static final String HOST = "remote-auth-gateway.discord.gg";

    private ImageView code;
    private TextView status;
    private KeyPair keys;
    private volatile VoiceSocket socket;
    private volatile boolean stopped;

    public void onCreate(Bundle state) {
        Theme.load(this);
        super.onCreate(state);
        setTitle("Logowanie kodem QR");

        LinearLayout column = Ui.column(this);
        column.setGravity(Gravity.CENTER);
        code = new ImageView(this);
        column.addView(code, Ui.dp(this, 260), Ui.dp(this, 260));
        status = new TextView(this);
        status.setGravity(Gravity.CENTER);
        status.setTextColor(Ui.text());
        status.setPadding(32, 32, 32, 32);
        status.setText("\u0141\u0105czenie\u2026");
        column.addView(status);
        setContentView(column);

        if (App.pendingAccount == null) {
            finish();
            return;
        }
        new Thread() {
            public void run() {
                try {
                    login();
                }
                catch (Exception e) {
                    Log.w(TAG, "QR login failed", e);
                    show("Logowanie nie powiod\u0142o si\u0119: " + e.getMessage() +
                        "\nWr\u00f3\u0107 i spr\u00f3buj ponownie.");
                }
                finally {
                    stopped = true;
                    if (socket != null) socket.close();
                }
            }
        }.start();
    }

    @Override
    protected void onDestroy() {
        stopped = true;
        if (socket != null) socket.close();
        super.onDestroy();
    }

    private void show(final String text) {
        runOnUiThread(new Runnable() {
            public void run() {
                status.setText(text);
            }
        });
    }

    private void send(JSONObject message) throws Exception {
        socket.send(VoiceSocket.TEXT, message.build().getBytes("UTF-8"));
    }

    private byte[] decrypt(String encrypted) throws Exception {
        Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        // Android would use SHA-1 for MGF1 unless told otherwise
        cipher.init(Cipher.DECRYPT_MODE, keys.getPrivate(), new OAEPParameterSpec("SHA-256",
            "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT));
        return cipher.doFinal(Base64.decode(encrypted, Base64.DEFAULT));
    }

    private static Socket connect() throws Exception {
        Socket plain = new Socket();
        plain.connect(new InetSocketAddress(HOST, 443), 10000);
        SSLSocket tls = (SSLSocket) new TLSSocketFactory().createSocket(plain, HOST, 443, true);
        tls.setSoTimeout(90000);
        try {
            tls.getClass().getMethod("setHostname", String.class).invoke(tls, HOST);
        }
        catch (Exception e) {
            Log.d(TAG, "Could not set SNI host name: " + e);
        }
        tls.startHandshake();
        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(HOST, tls.getSession())) {
            throw new java.io.IOException("Certificate does not match");
        }
        return tls;
    }

    private void heartbeat(final long interval) {
        new Thread() {
            public void run() {
                try {
                    while (!stopped) {
                        Thread.sleep(interval);
                        JSONObject beat = new JSONObject();
                        beat.put("op", "heartbeat");
                        send(beat);
                    }
                }
                catch (Exception e) {
                    Log.d(TAG, "Heartbeat stopped: " + e);
                }
            }
        }.start();
    }

    private void login() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keys = generator.generateKeyPair();
        socket = new VoiceSocket(connect(), HOST, "/?v=2", "https://discord.com");

        while (!stopped) {
            JSONObject message =
                JSON.getObject(new String(socket.receive().data, "UTF-8"));
            String op = message.getString("op", "");

            if (op.equals("hello")) {
                heartbeat(message.getInt("heartbeat_interval"));
                JSONObject init = new JSONObject();
                init.put("op", "init");
                init.put("encoded_public_key",
                    Base64.encodeToString(keys.getPublic().getEncoded(), Base64.NO_WRAP));
                send(init);
            }
            else if (op.equals("nonce_proof")) {
                JSONObject proof = new JSONObject();
                proof.put("op", "nonce_proof");
                proof.put("nonce", Base64.encodeToString(
                    decrypt(message.getString("encrypted_nonce")),
                    Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP));
                send(proof);
            }
            else if (op.equals("pending_remote_init")) {
                showCode("https://discord.com/ra/" + message.getString("fingerprint"));
            }
            else if (op.equals("pending_ticket")) {
                String[] user = new String(
                    decrypt(message.getString("encrypted_user_payload")), "UTF-8").split(":");
                show("Potwierd\u017a logowanie na konto " + user[user.length - 1] +
                    " w aplikacji Discord");
            }
            else if (op.equals("pending_login")) {
                finishLogin(message.getString("ticket"));
                return;
            }
            else if (op.equals("cancel")) {
                throw new java.io.IOException("anulowano na telefonie");
            }
        }
    }

    private void showCode(String text) throws Exception {
        int size = 33 * 12;
        BitMatrix matrix = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size);
        final Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                bitmap.setPixel(x, y, matrix.get(x, y) ? Color.BLACK : Color.WHITE);
            }
        }
        runOnUiThread(new Runnable() {
            public void run() {
                code.setImageBitmap(bitmap);
                status.setText("Zeskanuj kod w oficjalnej aplikacji Discord na drugim " +
                    "urz\u0105dzeniu (Ustawienia \u2192 Zeskanuj kod QR).\nNie pokazuj go " +
                    "nikomu innemu.");
            }
        });
    }

    private void finishLogin(String ticket) throws Exception {
        String old = App.pendingAccount.token;
        App.pendingAccount.token = null;
        HTTP request = App.pendingAccount.createApiRequest("POST",
            "/users/@me/remote-auth/login");
        JSONObject body = new JSONObject();
        body.put("ticket", ticket);
        request.setHeader("Content-Type", "application/json");
        request.setData(body.build());
        int result = request.getResponseCode();
        String response = request.getResponseString();
        App.pendingAccount.token = old;
        App.pendingAccount.checkApiResponse(result, response);

        String token = new String(
            decrypt(JSON.getObject(response).getString("encrypted_token")), "UTF-8");
        LoginActivity.completeLogin(this, null, token);
    }
}
