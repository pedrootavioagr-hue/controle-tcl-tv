package com.pedro.tclremote;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class MainActivity extends AppCompatActivity {

    private static final String PREFS = "tclremote_prefs";
    private static final String KEY_IP = "tv_ip";
    private static final String KEY_MAC = "tv_mac";

    private EditText edtIp;
    private EditText edtMac;
    private TextView txtStatus;

    private RemoteClient remoteClient;
    private final ScheduledExecutorService bg = Executors.newSingleThreadScheduledExecutor();

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        edtIp = findViewById(R.id.edtIp);
        edtMac = findViewById(R.id.edtMac);
        txtStatus = findViewById(R.id.txtStatus);

        SharedPreferences prefs = getPrefs();
        edtIp.setText(prefs.getString(KEY_IP, ""));
        edtMac.setText(prefs.getString(KEY_MAC, ""));

        findViewById(R.id.btnPair).setOnClickListener(v -> startPairing());

        findViewById(R.id.btnPower).setOnClickListener(v -> onPowerPressed());
        findViewById(R.id.btnHome).setOnClickListener(v -> sendKey(RemoteClient.KEYCODE_HOME));
        findViewById(R.id.btnBack).setOnClickListener(v -> sendKey(RemoteClient.KEYCODE_BACK));
        findViewById(R.id.btnMenu).setOnClickListener(v -> sendKey(RemoteClient.KEYCODE_MENU));
        findViewById(R.id.btnUp).setOnClickListener(v -> sendKey(RemoteClient.KEYCODE_DPAD_UP));
        findViewById(R.id.btnDown).setOnClickListener(v -> sendKey(RemoteClient.KEYCODE_DPAD_DOWN));
        findViewById(R.id.btnLeft).setOnClickListener(v -> sendKey(RemoteClient.KEYCODE_DPAD_LEFT));
        findViewById(R.id.btnRight).setOnClickListener(v -> sendKey(RemoteClient.KEYCODE_DPAD_RIGHT));
        findViewById(R.id.btnOk).setOnClickListener(v -> sendKey(RemoteClient.KEYCODE_DPAD_CENTER));
        findViewById(R.id.btnVolUp).setOnClickListener(v -> sendKey(RemoteClient.KEYCODE_VOLUME_UP));
        findViewById(R.id.btnVolDown).setOnClickListener(v -> sendKey(RemoteClient.KEYCODE_VOLUME_DOWN));
        findViewById(R.id.btnMute).setOnClickListener(v -> sendKey(RemoteClient.KEYCODE_VOLUME_MUTE));
        findViewById(R.id.btnChUp).setOnClickListener(v -> sendKey(RemoteClient.KEYCODE_CHANNEL_UP));
        findViewById(R.id.btnChDown).setOnClickListener(v -> sendKey(RemoteClient.KEYCODE_CHANNEL_DOWN));

        setStatus("Não conectado");
    }

    private SharedPreferences getPrefs() {
        return getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private String getIp() {
        return edtIp.getText().toString().trim();
    }

    private String getMac() {
        return edtMac.getText().toString().trim();
    }

    private void saveFields() {
        getPrefs().edit().putString(KEY_IP, getIp()).putString(KEY_MAC, getMac()).apply();
    }

    private void setStatus(String text) {
        runOnUiThread(() -> txtStatus.setText(text));
    }

    // ---------- Pairing ----------

    private void startPairing() {
        String ip = getIp();
        if (ip.isEmpty()) {
            Toast.makeText(this, "Informe o IP da TV", Toast.LENGTH_SHORT).show();
            return;
        }
        saveFields();
        setStatus("Pareando... confira o código na TV");

        new Thread(() -> {
            try {
                boolean ok = PairingClient.pair(getApplicationContext(), ip, this::askUserForCode);
                if (ok) {
                    setStatus("Pareado! Conectando...");
                    ensureConnected();
                } else {
                    setStatus("Pareamento cancelado ou código incorreto");
                }
            } catch (Exception e) {
                setStatus("Erro no pareamento: " + e.getMessage());
            }
        }, "pairing-thread").start();
    }

    /** Blocks the pairing thread while an AlertDialog asks the user for the code shown on the TV. */
    private String askUserForCode() {
        LinkedBlockingQueue<String> result = new LinkedBlockingQueue<>(1);
        runOnUiThread(() -> {
            EditText input = new EditText(this);
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
            input.setHint("Código mostrado na TV");

            new AlertDialog.Builder(this)
                    .setTitle("Digite o código da TV")
                    .setView(input)
                    .setCancelable(false)
                    .setPositiveButton("Confirmar", (dialog, which) ->
                            result.offer(input.getText().toString()))
                    .setNegativeButton("Cancelar", (dialog, which) ->
                            result.offer(""))
                    .show();
        });
        try {
            return result.take();
        } catch (InterruptedException e) {
            return "";
        }
    }

    // ---------- Remote control ----------

    private void ensureConnected() {
        String ip = getIp();
        if (ip.isEmpty()) return;
        if (remoteClient != null && remoteClient.isConnected()) return;

        remoteClient = new RemoteClient(getApplicationContext(), ip, new RemoteClient.Listener() {
            @Override
            public void onConnected() {
                setStatus("Conectado a " + ip);
            }

            @Override
            public void onDisconnected(String reason) {
                setStatus("Desconectado");
            }
        });
        remoteClient.connect();
    }

    private void sendKey(int keyCode) {
        if (remoteClient == null || !remoteClient.isConnected()) {
            ensureConnected();
            bg.schedule(() -> {
                if (remoteClient != null && remoteClient.isConnected()) {
                    remoteClient.sendKey(keyCode);
                }
            }, 1500, TimeUnit.MILLISECONDS);
            return;
        }
        remoteClient.sendKey(keyCode);
    }

    private void onPowerPressed() {
        String ip = getIp();
        String mac = getMac();
        if (ip.isEmpty()) {
            Toast.makeText(this, "Informe o IP da TV", Toast.LENGTH_SHORT).show();
            return;
        }

        if (remoteClient != null && remoteClient.isConnected()) {
            // TV already reachable: just send the power key.
            remoteClient.sendKey(RemoteClient.KEYCODE_POWER);
            return;
        }

        // Try a quick connection first; if the TV is unreachable (deep standby),
        // fall back to Wake-on-LAN.
        setStatus("Tentando ligar...");
        new Thread(() -> {
            boolean reached = tryQuickConnectAndPower(ip);
            if (!reached) {
                if (mac.isEmpty()) {
                    setStatus("TV não respondeu. Informe o MAC para ligar em espera.");
                    return;
                }
                try {
                    WakeOnLan.wake(mac, WakeOnLan.guessBroadcastFromIp(ip));
                    setStatus("Sinal de ligar enviado (Wake-on-LAN)");
                } catch (Exception e) {
                    setStatus("Erro ao enviar Wake-on-LAN: " + e.getMessage());
                }
            }
        }, "power-thread").start();
    }

    private boolean tryQuickConnectAndPower(String ip) {
        LinkedBlockingQueue<Boolean> connectedFlag = new LinkedBlockingQueue<>(1);
        remoteClient = new RemoteClient(getApplicationContext(), ip, new RemoteClient.Listener() {
            @Override
            public void onConnected() {
                setStatus("Conectado a " + ip);
                connectedFlag.offer(true);
                remoteClient.sendKey(RemoteClient.KEYCODE_POWER);
            }

            @Override
            public void onDisconnected(String reason) {
                connectedFlag.offer(false);
                setStatus("Desconectado");
            }
        });
        remoteClient.connect();
        try {
            Boolean result = connectedFlag.poll(6, TimeUnit.SECONDS);
            return result != null && result;
        } catch (InterruptedException e) {
            return false;
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (remoteClient != null) remoteClient.disconnect();
        bg.shutdownNow();
    }
}
