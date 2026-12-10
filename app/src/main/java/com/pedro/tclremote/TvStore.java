package com.pedro.tclremote;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Keeps the list of TVs the user has already paired with (name, IP, MAC),
 * so switching between TVs at home never requires pairing more than once
 * per TV - only picking it from the list.
 *
 * Pairing trust itself lives in the client certificate (see CertStore),
 * which is shared by the whole app; this store only remembers which TVs
 * that certificate has already been accepted by, so the UI can skip
 * straight to connecting.
 */
public class TvStore {

    public static class SavedTv {
        public String name;
        public String ip;
        public String mac;

        public SavedTv(String name, String ip, String mac) {
            this.name = name;
            this.ip = ip;
            this.mac = mac == null ? "" : mac;
        }
    }

    private static final String PREFS = "tclremote_prefs";
    private static final String KEY_TVS = "saved_tvs";
    private static final String KEY_LAST_IP = "last_tv_ip";

    private final SharedPreferences prefs;

    public TvStore(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public List<SavedTv> list() {
        List<SavedTv> result = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs.getString(KEY_TVS, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                result.add(new SavedTv(o.optString("name"), o.optString("ip"), o.optString("mac", "")));
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    /** Adds a new paired TV, or updates the existing entry with the same IP. Marks it as last used. */
    public void save(String name, String ip, String mac) {
        List<SavedTv> tvs = list();
        boolean updated = false;
        for (SavedTv tv : tvs) {
            if (tv.ip.equals(ip)) {
                tv.name = name;
                if (mac != null && !mac.isEmpty()) tv.mac = mac;
                updated = true;
                break;
            }
        }
        if (!updated) {
            tvs.add(new SavedTv(name, ip, mac));
        }
        persist(tvs);
        setLastUsedIp(ip);
    }

    public void remove(String ip) {
        List<SavedTv> tvs = list();
        for (int i = tvs.size() - 1; i >= 0; i--) {
            if (tvs.get(i).ip.equals(ip)) tvs.remove(i);
        }
        persist(tvs);
    }

    private void persist(List<SavedTv> tvs) {
        JSONArray arr = new JSONArray();
        for (SavedTv tv : tvs) {
            JSONObject o = new JSONObject();
            try {
                o.put("name", tv.name);
                o.put("ip", tv.ip);
                o.put("mac", tv.mac);
                arr.put(o);
            } catch (Exception ignored) {
            }
        }
        prefs.edit().putString(KEY_TVS, arr.toString()).apply();
    }

    public void setLastUsedIp(String ip) {
        prefs.edit().putString(KEY_LAST_IP, ip).apply();
    }

    public String getLastUsedIp() {
        return prefs.getString(KEY_LAST_IP, "");
    }

    public SavedTv findByIp(String ip) {
        for (SavedTv tv : list()) {
            if (tv.ip.equals(ip)) return tv;
        }
        return null;
    }
}
