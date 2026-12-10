package com.pedro.tclremote;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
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
import androidx.core.app.ActivityCompat;

import java.util.List;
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
    private TvStore tvStore;
    private String lastDiscoveredName = "";
    private final ScheduledExecutorService bg = Executors.newSingleThreadScheduledExecutor();

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        edtIp = findViewById(R.id.edtIp);
        edtMac = findViewById(R.id.edtMac);
        txtStatus = findViewById(R.id.txtStatus);
        tvStore = new TvStore(this);

        SharedPreferences prefs = getPrefs();
        edtIp.setText(prefs.getString(KEY_IP, ""));
        edtMac.setText(prefs.getString(KEY_MAC, ""));

        findViewById(R.id.btnPair).setOnClickListener(v -> startPairing());
        findViewById(R.id.btnDiscover).setOnClickListener(v -> requestPermissionsThenDiscover());
        findViewById(R.id.btnMyTvs).setOnClickListener(v -> showMyTvs());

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

        // Se já existe alguma TV pareada antes, usa a última usada direto
        // (sem pedir pareamento de novo - o certificado já é confiável para ela).
        TvStore.SavedTv lastTv = tvStore.findByIp(tvStore.getLastUsedIp());
        if (lastTv != null) {
            applySavedTv(lastTv, false);
        } else if (getIp().isEmpty()) {
            // Primeira vez usando o app: tenta localizar a TV sozinho.
            requestPermissionsThenDiscover();
        }
    }

    private static final int REQ_DISCOVERY_PERMS = 501;

    private void requestPermissionsThenDiscover() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.NEARBY_WIFI_DEVICES)
                    != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this,
                        new String[]{Manifest.permission.NEARBY_WIFI_DEVICES}, REQ_DISCOVERY_PERMS);
                return;
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this,
                        new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, REQ_DISCOVERY_PERMS);
                return;
            }
        }
        runDiscovery();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_DISCOVERY_PERMS) {
            runDiscovery();
        }
    }

    private void runDiscovery() {
        setStatus("Procurando TV na rede...");
        TvDiscovery discovery = new TvDiscovery(this);
        discovery.search(found -> {
            if (found.isEmpty()) {
                setStatus("Nenhuma TV encontrada automaticamente. Digite o IP manualmente.");
                return;
            }
            if (found.size() == 1) {
                applyFoundTv(found.get(0));
                return;
            }
            String[] labels = new String[found.size()];
            for (int i = 0; i < found.size(); i++) {
                labels[i] = found.get(i).name + " (" + found.get(i).host + ")";
            }
            new AlertDialog.Builder(this)
                    .setTitle("Escolha a TV")
                    .setItems(labels, (dialog, which) -> applyFoundTv(found.get(which)))
                    .show();
        });
    }

    private void applyFoundTv(TvDiscovery.FoundTv tv) {
        lastDiscoveredName = tv.name;
        edtIp.setText(tv.host);
        saveFields();

        TvStore.SavedTv saved = tvStore.findByIp(tv.host);
        if (saved != null) {
            // Já pareada antes: conecta direto, sem pedir código de novo.
            applySavedTv(saved, true);
        } else {
            setStatus("TV encontrada: " + tv.name + " (" + tv.host + "). Toque em \"Parear com a TV\" para parear.");
        }
    }

    // ---------- Minhas TVs ----------

    private void showMyTvs() {
        List<TvStore.SavedTv> tvs = tvStore.list();
        if (tvs.isEmpty()) {
            Toast.makeText(this, "Nenhuma TV pareada ainda. Procure e pareie uma primeiro.", Toast.LENGTH_LONG).show();
            return;
        }
        String[] labels = new String[tvs.size()];
        for (int i = 0; i < tvs.size(); i++) {
            labels[i] = tvs.get(i).name + " (" + tvs.get(i).ip + ")";
        }
        new AlertDialog.Builder(this)
                .setTitle("Minhas TVs")
                .setItems(labels, (dialog, which) -> applySavedTv(tvs.get(which), true))
                .setNeutralButton("Remover uma TV", (dialog, which) -> showRemoveTvDialog(tvs))
                .show();
    }

    private void showRemoveTvDialog(List<TvStore.SavedTv> tvs) {
        String[] labels = new String[tvs.size()];
        for (int i = 0; i < tvs.size(); i++) {
            labels[i] = tvs.get(i).name + " (" + tvs.get(i).ip + ")";
        }
        new AlertDialog.Builder(this)
                .setTitle("Remover qual TV?")
                .setItems(labels, (dialog, which) -> {
                    tvStore.remove(tvs.get(which).ip);
                    Toast.makeText(this, "Removida", Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    /** Switches the active TV to one already paired, connecting straight away (no pairing needed). */
    private void applySavedTv(TvStore.SavedTv tv, boolean switching) {
        if (remoteClient != null) {
            remoteClient.disconnect();
            remoteClient = null;
        }
        edtIp.setText(tv.ip);
        edtMac.setText(tv.mac);
        saveFields();
        tvStore.setLastUsedIp(tv.ip);
        setStatus(switching ? ("Mudando para " + tv.name + "...") : ("TV: " + tv.name));
        ensureConnected();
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
                    askNameAndSave(ip);
                    ensureConnected();
                } else {
                    setStatus("Pareamento cancelado ou código incorreto");
                }
            } catch (Exception e) {
                setStatus("Erro no pareamento: " + e.getMessage());
            }
        }, "pairing-thread").start();
    }

    /** Asks the user to name this TV (so it shows up nicely under "Minhas TVs"), then saves it. */
    private void askNameAndSave(String ip) {
        LinkedBlockingQueue<String> result = new LinkedBlockingQueue<>(1);
        String suggestedName = !lastDiscoveredName.isEmpty() ? lastDiscoveredName : ("TV " + ip);
        runOnUiThread(() -> {
            EditText input = new EditText(this);
            input.setText(suggestedName);
            input.setHint("Ex: TV da Sala");

            new AlertDialog.Builder(this)
                    .setTitle("Dar um nome para essa TV")
                    .setView(input)
                    .setCancelable(false)
                    .setPositiveButton("Salvar", (dialog, which) ->
                            result.offer(input.getText().toString().trim()))
                    .show();
        });
        try {
            String name = result.take();
            if (name.isEmpty()) name = suggestedName;
            tvStore.save(name, ip, getMac());
        } catch (InterruptedException ignored) {
        }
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
