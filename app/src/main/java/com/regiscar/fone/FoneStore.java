package com.regiscar.fone;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.os.Build;
import android.os.Environment;
import android.provider.CallLog;
import android.provider.ContactsContract;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Manages Contacts, Favorites, and Call History (Answered, Received, Missed, Outgoing)
 * combining:
 * 1. Android ContactsProvider / Bluetooth PBAP synced contacts + Android CallLog
 * 2. Local persistent storage in /sdcard/RegisCar/fone/ (contatos.json & chamadas.json)
 * 3. Optional VCF import from /sdcard/RegisCar/fone/contatos.vcf
 */
public class FoneStore {
    public static final int CALL_ALL = 0;
    public static final int CALL_ANSWERED = 1;  // Atendidas (recebidas e atendidas, dur > 0)
    public static final int CALL_RECEIVED = 2;  // Recebidas (todas que chegaram ao aparelho)
    public static final int CALL_MISSED = 3;    // Não atendidas / Perdidas
    public static final int CALL_OUTGOING = 4;  // Efetuadas

    public static class ContactItem {
        public String id;
        public String name;
        public String phone;
        public boolean favorite;
        public String source; // "local", "bt_sync", "vcf"

        public ContactItem(String id, String name, String phone, boolean favorite, String source) {
            this.id = id;
            this.name = name == null ? "" : name.trim();
            this.phone = phone == null ? "" : phone.trim();
            this.favorite = favorite;
            this.source = source == null ? "local" : source;
        }
    }

    public static class CallItem {
        public long id;
        public String name;
        public String phone;
        public int type;         // CALL_ANSWERED, CALL_MISSED, CALL_OUTGOING
        public long timestampMs;
        public int durationSec;

        public CallItem(long id, String name, String phone, int type, long timestampMs, int durationSec) {
            this.id = id;
            this.name = name == null ? "" : name.trim();
            this.phone = phone == null ? "" : phone.trim();
            this.type = type;
            this.timestampMs = timestampMs;
            this.durationSec = Math.max(0, durationSec);
        }
    }

    private final Context ctx;

    public FoneStore(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    public File getDir() {
        try {
            File ext = new File(Environment.getExternalStorageDirectory(), "RegisCar/fone");
            if (ext.exists() || ext.mkdirs()) {
                if (ext.canWrite()) return ext;
            }
        } catch (Exception ignored) {}
        File internal = new File(ctx.getFilesDir(), "fone");
        if (!internal.exists()) internal.mkdirs();
        return internal;
    }

    private File getContactsFile() { return new File(getDir(), "contatos.json"); }
    private File getCallsFile() { return new File(getDir(), "chamadas.json"); }
    private File getFavNumbersFile() { return new File(getDir(), "favoritos.json"); }

    public String getInsuranceLabel() {
        return ctx.getSharedPreferences("regiscar_fone_prefs", Context.MODE_PRIVATE)
                .getString("insurance_label", "Seguro / Guincho");
    }

    public String getInsurancePhone() {
        return ctx.getSharedPreferences("regiscar_fone_prefs", Context.MODE_PRIVATE)
                .getString("insurance_phone", "");
    }

    public void saveInsuranceContact(String label, String phone) {
        ctx.getSharedPreferences("regiscar_fone_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString("insurance_label", TextUtils.isEmpty(label) ? "Seguro / Guincho" : label.trim())
                .putString("insurance_phone", phone == null ? "" : phone.trim())
                .apply();
    }

    // =========================================================================
    // CONTACTS & FAVORITES
    // =========================================================================
    public List<ContactItem> loadAllContacts() {
        Set<String> favDigits = loadFavoriteDigits();
        Map<String, ContactItem> merged = new HashMap<String, ContactItem>();

        // 1. Local saved contacts
        for (ContactItem c : loadLocalContacts()) {
            String key = normalizeDigits(c.phone);
            if (key.isEmpty()) continue;
            if (favDigits.contains(key)) c.favorite = true;
            merged.put(key, c);
        }

        // 2. Android / Bluetooth PBAP synced contacts (when permission granted)
        if (hasPerm(Manifest.permission.READ_CONTACTS)) {
            Cursor cur = null;
            try {
                cur = ctx.getContentResolver().query(
                        ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                        new String[]{
                                ContactsContract.CommonDataKinds.Phone._ID,
                                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                                ContactsContract.CommonDataKinds.Phone.NUMBER,
                                ContactsContract.CommonDataKinds.Phone.STARRED
                        },
                        null, null,
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC");
                if (cur != null) {
                    while (cur.moveToNext()) {
                        String cid = "sys:" + cur.getString(0);
                        String nm = cur.getString(1);
                        String num = cur.getString(2);
                        boolean starred = cur.getInt(3) == 1;
                        String key = normalizeDigits(num);
                        if (key.length() < 3) continue;
                        if (!merged.containsKey(key)) {
                            merged.put(key, new ContactItem(cid,
                                    TextUtils.isEmpty(nm) ? formatPhoneBr(num) : nm,
                                    formatPhoneBr(num),
                                    starred || favDigits.contains(key),
                                    "bt_sync"));
                        } else if (starred) {
                            merged.get(key).favorite = true;
                        }
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (cur != null) cur.close();
            }
        }

        List<ContactItem> out = new ArrayList<ContactItem>(merged.values());
        Collections.sort(out, new Comparator<ContactItem>() {
            @Override public int compare(ContactItem a, ContactItem b) {
                if (a.favorite != b.favorite) return a.favorite ? -1 : 1;
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        return out;
    }

    public List<ContactItem> loadFavorites() {
        List<ContactItem> favs = new ArrayList<ContactItem>();
        for (ContactItem c : loadAllContacts()) {
            if (c.favorite) favs.add(c);
        }
        return favs;
    }

    public ContactItem findContactByPhone(String rawPhone) {
        String key = normalizeDigits(rawPhone);
        if (key.length() < 4) return null;
        String tail = key.length() > 8 ? key.substring(key.length() - 8) : key;
        for (ContactItem c : loadAllContacts()) {
            String ck = normalizeDigits(c.phone);
            if (ck.equals(key) || (ck.length() >= 8 && ck.endsWith(tail))) {
                return c;
            }
        }
        return null;
    }

    public void saveOrUpdateContact(String name, String phone, boolean favorite) {
        String key = normalizeDigits(phone);
        if (key.isEmpty()) return;
        List<ContactItem> local = loadLocalContacts();
        boolean updated = false;
        for (ContactItem c : local) {
            if (normalizeDigits(c.phone).equals(key)) {
                c.name = name.trim();
                c.phone = formatPhoneBr(phone);
                c.favorite = favorite;
                updated = true;
                break;
            }
        }
        if (!updated) {
            local.add(new ContactItem("loc:" + System.currentTimeMillis(), name.trim(), formatPhoneBr(phone), favorite, "local"));
        }
        writeLocalContacts(local);
        setFavoriteDigit(key, favorite);
    }

    public void saveOrUpdateBtContact(String name, String phone) {
        String key = normalizeDigits(phone);
        if (key.length() < 3) return;
        Set<String> favs = loadFavoriteDigits();
        List<ContactItem> local = loadLocalContacts();
        boolean updated = false;
        for (ContactItem c : local) {
            if (normalizeDigits(c.phone).equals(key)) {
                if (!TextUtils.isEmpty(name)) c.name = name.trim();
                c.phone = formatPhoneBr(phone);
                updated = true;
                break;
            }
        }
        if (!updated) {
            local.add(new ContactItem("bt:" + key, name.trim(), formatPhoneBr(phone), favs.contains(key), "bt_sync"));
        }
        writeLocalContacts(local);
    }

    public void recordSyncedCallIfNew(String name, String phone, int type, long timestampMs, int durationSec) {
        String key = normalizeDigits(phone);
        if (key.length() < 3) return;
        List<CallItem> list = loadLocalCalls();
        long bucket = timestampMs / 60000L;
        for (CallItem ex : list) {
            if (normalizeDigits(ex.phone).equals(key) && Math.abs((ex.timestampMs / 60000L) - bucket) <= 1) {
                if (TextUtils.isEmpty(ex.name) && !TextUtils.isEmpty(name)) {
                    ex.name = name.trim();
                    writeLocalCalls(list);
                }
                return;
            }
        }
        if (TextUtils.isEmpty(name)) {
            ContactItem c = findContactByPhone(phone);
            if (c != null) name = c.name;
        }
        list.add(0, new CallItem(timestampMs > 0 ? timestampMs : System.currentTimeMillis(),
                name == null ? "" : name.trim(), formatPhoneBr(phone), type,
                timestampMs > 0 ? timestampMs : System.currentTimeMillis(), durationSec));
        while (list.size() > 250) list.remove(list.size() - 1);
        writeLocalCalls(list);
    }

    public boolean toggleFavorite(ContactItem contact) {
        if (contact == null) return false;
        boolean next = !contact.favorite;
        String key = normalizeDigits(contact.phone);
        setFavoriteDigit(key, next);
        List<ContactItem> local = loadLocalContacts();
        boolean found = false;
        for (ContactItem c : local) {
            if (normalizeDigits(c.phone).equals(key)) {
                c.favorite = next;
                found = true;
                break;
            }
        }
        if (found) writeLocalContacts(local);
        return next;
    }

    public void deleteLocalContact(String phone) {
        String key = normalizeDigits(phone);
        List<ContactItem> local = loadLocalContacts();
        for (int i = local.size() - 1; i >= 0; i--) {
            if (normalizeDigits(local.get(i).phone).equals(key)) {
                local.remove(i);
            }
        }
        writeLocalContacts(local);
        setFavoriteDigit(key, false);
    }

    public int importVcfIfPresent() {
        List<File> vcfFiles = new ArrayList<File>();
        File ext = Environment.getExternalStorageDirectory();
        File[] dirs = new File[]{
                getDir(),
                new File(ext, "RegisCar"),
                new File(ext, "Download"),
                new File(ext, "Downloads")
        };
        for (File d : dirs) {
            if (d == null || !d.exists() || !d.isDirectory()) continue;
            File[] files = d.listFiles();
            if (files == null) continue;
            for (File f : files) {
                if (f != null && f.isFile() && f.length() > 20
                        && f.getName().toLowerCase(Locale.US).endsWith(".vcf")) {
                    vcfFiles.add(f);
                }
            }
        }
        int totalImported = 0;
        for (File vcf : vcfFiles) {
            try {
                FileInputStream fis = new FileInputStream(vcf);
                byte[] buf = new byte[(int) Math.min(vcf.length(), 6 * 1024 * 1024)];
                int n = fis.read(buf);
                fis.close();
                if (n > 0) {
                    String raw = new String(buf, 0, n, StandardCharsets.UTF_8);
                    totalImported += PbapSyncClient.importVcardContacts(raw, this);
                }
            } catch (Exception ignored) {}
        }
        return totalImported;
    }

    /**
     * Probes OEM K4811 / NWD / GOC / SYU Bluetooth ContentProviders on Chinese Android 10 head units
     * (many head units store synced iPhone PBAP contacts in their own provider instead of ContactsContract!).
     */
    public int importFromOemBluetoothProviders() {
        int imported = 0;
        String[] uris = new String[]{
                "content://com.nwd.bt.provider/phonebook",
                "content://com.nwd.bt.provider/contacts",
                "content://com.nwd.bluetooth.provider/phonebook",
                "content://com.nwd.bluetooth.provider/contacts",
                "content://com.goodocom.gocsdk.provider/phonebook",
                "content://com.syu.bt.provider/phonebook",
                "content://com.tw.bt.provider/phonebook"
        };
        for (String u : uris) {
            Cursor cur = null;
            try {
                cur = ctx.getContentResolver().query(android.net.Uri.parse(u), null, null, null, null);
                if (cur != null) {
                    String[] cols = cur.getColumnNames();
                    int nameIdx = -1, phoneIdx = -1;
                    for (int i = 0; i < cols.length; i++) {
                        String c = cols[i].toLowerCase(Locale.US);
                        if (nameIdx < 0 && (c.contains("name") || c.contains("display"))) nameIdx = i;
                        if (phoneIdx < 0 && (c.contains("num") || c.contains("phone") || c.contains("tel"))) phoneIdx = i;
                    }
                    if (phoneIdx >= 0) {
                        while (cur.moveToNext()) {
                            String num = cur.getString(phoneIdx);
                            String nm = nameIdx >= 0 ? cur.getString(nameIdx) : "";
                            if (normalizeDigits(num).length() >= 3) {
                                saveOrUpdateBtContact(TextUtils.isEmpty(nm) ? formatPhoneBr(num) : nm, num);
                                imported++;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (cur != null) try { cur.close(); } catch (Throwable ignored) {}
            }
        }
        return imported;
    }

    // =========================================================================
    // CALL HISTORY (ATENDIDAS, RECEBIDAS, NÃO ATENDIDAS, EFETUADAS)
    // =========================================================================
    public List<CallItem> loadCallHistory(int filterType) {
        List<CallItem> all = new ArrayList<CallItem>();
        Set<String> dedupe = new HashSet<String>();

        // 1. Local logged calls
        for (CallItem c : loadLocalCalls()) {
            String dk = normalizeDigits(c.phone) + ":" + (c.timestampMs / 10000L);
            if (dedupe.add(dk)) all.add(c);
        }

        // 2. Android System CallLog (includes synced Bluetooth call history when supported)
        if (hasPerm(Manifest.permission.READ_CALL_LOG)) {
            Cursor cur = null;
            try {
                cur = ctx.getContentResolver().query(
                        CallLog.Calls.CONTENT_URI,
                        new String[]{
                                CallLog.Calls._ID,
                                CallLog.Calls.CACHED_NAME,
                                CallLog.Calls.NUMBER,
                                CallLog.Calls.TYPE,
                                CallLog.Calls.DATE,
                                CallLog.Calls.DURATION
                        },
                        null, null,
                        CallLog.Calls.DATE + " DESC");
                int limit = 120;
                if (cur != null) {
                    while (cur.moveToNext() && limit-- > 0) {
                        long id = cur.getLong(0);
                        String nm = cur.getString(1);
                        String num = cur.getString(2);
                        int sysType = cur.getInt(3);
                        long ts = cur.getLong(4);
                        int dur = cur.getInt(5);
                        int mapped;
                        if (sysType == CallLog.Calls.MISSED_TYPE || sysType == CallLog.Calls.REJECTED_TYPE) {
                            mapped = CALL_MISSED;
                        } else if (sysType == CallLog.Calls.OUTGOING_TYPE) {
                            mapped = CALL_OUTGOING;
                        } else {
                            mapped = (dur > 0) ? CALL_ANSWERED : CALL_MISSED;
                        }
                        String dk = normalizeDigits(num) + ":" + (ts / 10000L);
                        if (dedupe.add(dk)) {
                            all.add(new CallItem(id, nm == null ? "" : nm, formatPhoneBr(num), mapped, ts, dur));
                        }
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (cur != null) cur.close();
            }
        }

        // Resolve contact names for numbers without cached name
        List<ContactItem> contacts = loadAllContacts();
        for (CallItem ci : all) {
            if (TextUtils.isEmpty(ci.name)) {
                String k = normalizeDigits(ci.phone);
                String tail = k.length() > 8 ? k.substring(k.length() - 8) : k;
                for (ContactItem co : contacts) {
                    String ck = normalizeDigits(co.phone);
                    if (!ck.isEmpty() && (ck.equals(k) || (tail.length() >= 8 && ck.endsWith(tail)))) {
                        ci.name = co.name;
                        break;
                    }
                }
            }
        }

        Collections.sort(all, new Comparator<CallItem>() {
            @Override public int compare(CallItem a, CallItem b) {
                return Long.compare(b.timestampMs, a.timestampMs);
            }
        });

        if (filterType == CALL_ALL) return all;

        List<CallItem> filtered = new ArrayList<CallItem>();
        for (CallItem c : all) {
            if (filterType == CALL_ANSWERED && c.type == CALL_ANSWERED) filtered.add(c);
            else if (filterType == CALL_RECEIVED && (c.type == CALL_ANSWERED || c.type == CALL_MISSED)) filtered.add(c);
            else if (filterType == CALL_MISSED && c.type == CALL_MISSED) filtered.add(c);
            else if (filterType == CALL_OUTGOING && c.type == CALL_OUTGOING) filtered.add(c);
        }
        return filtered;
    }

    public int countMissedCalls() {
        int n = 0;
        for (CallItem c : loadCallHistory(CALL_MISSED)) n++;
        return n;
    }

    public void recordCall(String name, String phone, int type, int durationSec) {
        List<CallItem> list = loadLocalCalls();
        if (TextUtils.isEmpty(name)) {
            ContactItem c = findContactByPhone(phone);
            if (c != null) name = c.name;
        }
        list.add(0, new CallItem(System.currentTimeMillis(), name, formatPhoneBr(phone), type, System.currentTimeMillis(), durationSec));
        while (list.size() > 200) list.remove(list.size() - 1);
        writeLocalCalls(list);
    }

    public void clearLocalCallHistory() {
        writeLocalCalls(new ArrayList<CallItem>());
    }

    // ---- JSON PERSISTENCE ----
    private List<ContactItem> loadLocalContacts() {
        List<ContactItem> list = new ArrayList<ContactItem>();
        String raw = readText(getContactsFile());
        if (TextUtils.isEmpty(raw)) return list;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                list.add(new ContactItem(
                        o.optString("id", "loc:" + i),
                        o.optString("name", ""),
                        o.optString("phone", ""),
                        o.optBoolean("favorite", false),
                        o.optString("source", "local")));
            }
        } catch (Exception ignored) {}
        return list;
    }

    private void writeLocalContacts(List<ContactItem> list) {
        try {
            JSONArray arr = new JSONArray();
            for (ContactItem c : list) {
                JSONObject o = new JSONObject();
                o.put("id", c.id);
                o.put("name", c.name);
                o.put("phone", c.phone);
                o.put("favorite", c.favorite);
                o.put("source", c.source);
                arr.put(o);
            }
            writeText(getContactsFile(), arr.toString(2));
        } catch (Exception ignored) {}
    }

    private List<CallItem> loadLocalCalls() {
        List<CallItem> list = new ArrayList<CallItem>();
        String raw = readText(getCallsFile());
        if (TextUtils.isEmpty(raw)) return list;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                list.add(new CallItem(
                        o.optLong("id", i),
                        o.optString("name", ""),
                        o.optString("phone", ""),
                        o.optInt("type", CALL_OUTGOING),
                        o.optLong("timestampMs", 0L),
                        o.optInt("durationSec", 0)));
            }
        } catch (Exception ignored) {}
        return list;
    }

    private void writeLocalCalls(List<CallItem> list) {
        try {
            JSONArray arr = new JSONArray();
            for (CallItem c : list) {
                JSONObject o = new JSONObject();
                o.put("id", c.id);
                o.put("name", c.name);
                o.put("phone", c.phone);
                o.put("type", c.type);
                o.put("timestampMs", c.timestampMs);
                o.put("durationSec", c.durationSec);
                arr.put(o);
            }
            writeText(getCallsFile(), arr.toString(2));
        } catch (Exception ignored) {}
    }

    private Set<String> loadFavoriteDigits() {
        Set<String> set = new HashSet<String>();
        String raw = readText(getFavNumbersFile());
        if (TextUtils.isEmpty(raw)) return set;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                String d = arr.optString(i, "");
                if (!d.isEmpty()) set.add(d);
            }
        } catch (Exception ignored) {}
        return set;
    }

    private void setFavoriteDigit(String digits, boolean fav) {
        if (TextUtils.isEmpty(digits)) return;
        Set<String> set = loadFavoriteDigits();
        if (fav) set.add(digits);
        else set.remove(digits);
        JSONArray arr = new JSONArray();
        for (String s : set) arr.put(s);
        writeText(getFavNumbersFile(), arr.toString());
    }

    private boolean hasPerm(String perm) {
        if (Build.VERSION.SDK_INT < 23) return true;
        return ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    public static String normalizeDigits(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("[^0-9]", "");
    }

    public static String formatPhoneBr(String raw) {
        if (raw == null) return "";
        String d = normalizeDigits(raw);
        if (d.length() == 11) {
            return "(" + d.substring(0, 2) + ") " + d.substring(2, 7) + "-" + d.substring(7);
        } else if (d.length() == 10) {
            return "(" + d.substring(0, 2) + ") " + d.substring(2, 6) + "-" + d.substring(6);
        } else if (d.length() == 13 && d.startsWith("55")) {
            return "+55 (" + d.substring(2, 4) + ") " + d.substring(4, 9) + "-" + d.substring(9);
        } else if (d.length() == 9) {
            return d.substring(0, 5) + "-" + d.substring(5);
        } else if (d.length() == 8) {
            return d.substring(0, 4) + "-" + d.substring(4);
        }
        return raw.trim();
    }

    public static String formatDuration(int sec) {
        if (sec <= 0) return "00:00";
        int m = sec / 60;
        int s = sec % 60;
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    public static String formatCallDate(long tsMs) {
        if (tsMs <= 0) return "";
        return new SimpleDateFormat("dd/MM HH:mm", new Locale("pt", "BR")).format(new Date(tsMs));
    }

    private static String readText(File f) {
        if (f == null || !f.exists()) return "";
        try {
            FileInputStream fis = new FileInputStream(f);
            byte[] b = new byte[(int) Math.min(f.length(), 2 * 1024 * 1024)];
            int n = fis.read(b);
            fis.close();
            return n > 0 ? new String(b, 0, n, StandardCharsets.UTF_8) : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static void writeText(File f, String content) {
        try {
            FileOutputStream fos = new FileOutputStream(f);
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            fos.flush();
            fos.close();
        } catch (Exception ignored) {}
    }
}
