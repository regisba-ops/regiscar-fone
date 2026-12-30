package com.regiscar.fone;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.text.TextUtils;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Pure-Java Bluetooth OBEX PBAP (Phone Book Access Profile) Client for RegisCar Fone v2.2.0.
 * Connects directly over Bluetooth RFCOMM to a connected iPhone (iOS) or Android phone's PBAP server
 * (UUID 0000112f-0000-1000-8000-00805f9b34fb) to pull:
 * - telecom/pb.vcf   (All Contacts)
 * - telecom/ich.vcf  (Incoming / Answered Calls)
 * - telecom/och.vcf  (Outgoing Calls)
 * - telecom/mch.vcf  (Missed Calls)
 *
 * Solves K4811 / NWD / Lelong Android 10 head units where the OEM Bluetooth service does NOT
 * populate Android's standard ContactsContract or CallLog!
 */
public class PbapSyncClient {

    private static final UUID PBAP_PSE_UUID = UUID.fromString("0000112f-0000-1000-8000-00805f9b34fb");
    // Standard OBEX Target UUID for PBAP: 796135f0-f0c5-11d8-0966-0800200c9a66
    private static final byte[] PBAP_TARGET_UUID = new byte[]{
            (byte) 0x79, (byte) 0x61, (byte) 0x35, (byte) 0xf0,
            (byte) 0xf0, (byte) 0xc5, (byte) 0x11, (byte) 0xd8,
            (byte) 0x09, (byte) 0x66, (byte) 0x08, (byte) 0x00,
            (byte) 0x20, (byte) 0x0c, (byte) 0x9a, (byte) 0x66
    };

    public static class SyncResult {
        public boolean ok;
        public boolean permissionDeniedOnPhone;
        public int contactsSynced;
        public int callsSynced;
        public String message;
    }

    public static SyncResult syncFromPhone(String macAddress, FoneStore store) {
        SyncResult res = new SyncResult();
        if (TextUtils.isEmpty(macAddress) || store == null) {
            res.message = "Nenhum celular Bluetooth conectado.";
            return res;
        }
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            res.message = "Bluetooth desligado na central.";
            return res;
        }

        BluetoothSocket sock = null;
        try {
            BluetoothDevice dev = adapter.getRemoteDevice(macAddress);
            try { adapter.cancelDiscovery(); } catch (Throwable ignored) {}

            // Try secure RFCOMM first (required by iPhone PBAP), then insecure fallback
            IOException lastErr = null;
            try {
                sock = dev.createRfcommSocketToServiceRecord(PBAP_PSE_UUID);
                sock.connect();
            } catch (IOException e1) {
                lastErr = e1;
                closeQuiet(sock);
                sock = null;
                try {
                    sock = dev.createInsecureRfcommSocketToServiceRecord(PBAP_PSE_UUID);
                    sock.connect();
                } catch (IOException e2) {
                    lastErr = e2;
                    closeQuiet(sock);
                    sock = null;
                }
            }

            if (sock == null) {
                res.message = "Não foi possível abrir canal PBAP no celular ("
                        + (lastErr != null ? lastErr.getMessage() : "ocupado")
                        + "). No iPhone: Ajustes → Bluetooth → (i) → ative 'Sincronizar Contatos'.";
                return res;
            }

            DataInputStream dis = new DataInputStream(sock.getInputStream());
            OutputStream os = sock.getOutputStream();

            // 1. OBEX CONNECT to PBAP Target
            byte[] connId = obexConnect(dis, os);
            if (connId == null) {
                res.permissionDeniedOnPhone = true;
                res.message = "O celular recusou a conexão da agenda (PBAP). No iPhone: Ajustes → Bluetooth → (i) na central → ative 'Sincronizar Contatos'.";
                return res;
            }

            // 2. Pull Phonebook (telecom/pb.vcf)
            PullOutcome pb = obexPullPhonebook(dis, os, connId, "telecom/pb.vcf", 500);
            if (pb.forbidden) {
                res.permissionDeniedOnPhone = true;
                res.message = "Acesso à agenda bloqueado no iPhone! Vá em Ajustes → Bluetooth → (i) na central → ative 'Sincronizar Contatos' e tente novamente.";
                obexDisconnect(dis, os, connId);
                return res;
            }
            if (!TextUtils.isEmpty(pb.vcardText)) {
                res.contactsSynced = importVcardContacts(pb.vcardText, store);
            }

            // 3. Pull Call Histories (Missed, Incoming/Answered, Outgoing)
            int calls = 0;
            PullOutcome mch = obexPullPhonebook(dis, os, connId, "telecom/mch.vcf", 60);
            if (!TextUtils.isEmpty(mch.vcardText)) {
                calls += importVcardCalls(mch.vcardText, FoneStore.CALL_MISSED, store);
            }
            PullOutcome ich = obexPullPhonebook(dis, os, connId, "telecom/ich.vcf", 60);
            if (!TextUtils.isEmpty(ich.vcardText)) {
                calls += importVcardCalls(ich.vcardText, FoneStore.CALL_ANSWERED, store);
            }
            PullOutcome och = obexPullPhonebook(dis, os, connId, "telecom/och.vcf", 60);
            if (!TextUtils.isEmpty(och.vcardText)) {
                calls += importVcardCalls(och.vcardText, FoneStore.CALL_OUTGOING, store);
            }
            res.callsSynced = calls;

            obexDisconnect(dis, os, connId);

            res.ok = (res.contactsSynced > 0 || res.callsSynced > 0);
            if (res.ok) {
                res.message = "Sincronizado via Bluetooth PBAP: " + res.contactsSynced
                        + " contato(s) e " + res.callsSynced + " chamada(s)!";
            } else {
                res.permissionDeniedOnPhone = true;
                res.message = "O celular retornou 0 contatos via PBAP. No iPhone, confira Ajustes → Bluetooth → (i) → 'Sincronizar Contatos' (marque Todos os Contatos e Recentes).";
            }
            return res;
        } catch (Throwable t) {
            res.message = "Erro PBAP: " + t.getMessage();
            return res;
        } finally {
            closeQuiet(sock);
        }
    }

    private static byte[] obexConnect(DataInputStream dis, OutputStream os) throws IOException {
        ByteArrayOutputStream pkt = new ByteArrayOutputStream();
        int totalLen = 7 + 3 + PBAP_TARGET_UUID.length; // 26 bytes
        pkt.write(0x80); // CONNECT
        pkt.write((totalLen >> 8) & 0xFF);
        pkt.write(totalLen & 0xFF);
        pkt.write(0x10); // OBEX v1.0
        pkt.write(0x00); // flags
        pkt.write(0x40); // max packet 16384
        pkt.write(0x00);
        // Target header (0x46)
        int tLen = 3 + PBAP_TARGET_UUID.length;
        pkt.write(0x46);
        pkt.write((tLen >> 8) & 0xFF);
        pkt.write(tLen & 0xFF);
        pkt.write(PBAP_TARGET_UUID);

        os.write(pkt.toByteArray());
        os.flush();

        byte[] resp = readObexPacket(dis);
        if (resp == null || resp.length < 7) return null;
        int code = resp[0] & 0xFF;
        if (code != 0xA0) return null;

        // Parse headers from offset 7 to extract Connection-ID (0xCB)
        int pos = 7;
        while (pos < resp.length) {
            int hi = resp[pos] & 0xFF;
            int enc = hi & 0xC0;
            if (hi == 0xCB && pos + 5 <= resp.length) {
                return new byte[]{resp[pos + 1], resp[pos + 2], resp[pos + 3], resp[pos + 4]};
            }
            if (enc == 0x00 || enc == 0x40) {
                if (pos + 3 > resp.length) break;
                int hlen = ((resp[pos + 1] & 0xFF) << 8) | (resp[pos + 2] & 0xFF);
                if (hlen < 3) break;
                pos += hlen;
            } else if (enc == 0x80) {
                pos += 2;
            } else {
                pos += 5;
            }
        }
        return new byte[]{0, 0, 0, 1};
    }

    private static class PullOutcome {
        String vcardText = "";
        boolean forbidden = false;
    }

    private static PullOutcome obexPullPhonebook(DataInputStream dis, OutputStream os, byte[] connId,
                                                 String phonebookName, int maxCount) throws IOException {
        PullOutcome out = new PullOutcome();
        // Build initial OBEX GET (0x83 = GET + Final)
        ByteArrayOutputStream headers = new ByteArrayOutputStream();

        // 1. Connection-ID (0xCB)
        headers.write(0xCB);
        headers.write(connId);

        // 2. Name (0x01) — UTF-16BE null-terminated
        byte[] nameBytes = (phonebookName + "\0").getBytes(StandardCharsets.UTF_16BE);
        int nameLen = 3 + nameBytes.length;
        headers.write(0x01);
        headers.write((nameLen >> 8) & 0xFF);
        headers.write(nameLen & 0xFF);
        headers.write(nameBytes);

        // 3. Type (0x42) — ASCII null-terminated "x-bt/phonebook\0"
        byte[] typeBytes = "x-bt/phonebook\0".getBytes(StandardCharsets.US_ASCII);
        int typeLen = 3 + typeBytes.length;
        headers.write(0x42);
        headers.write((typeLen >> 8) & 0xFF);
        headers.write(typeLen & 0xFF);
        headers.write(typeBytes);

        // 4. App Parameters (0x4C): Format=vCard 3.0 (0x07,1,1), MaxListCount (0x04,2,max), ListStartOffset (0x05,2,0)
        byte[] appParams = new byte[]{
                0x07, 0x01, 0x01,
                0x04, 0x02, (byte) ((maxCount >> 8) & 0xFF), (byte) (maxCount & 0xFF),
                0x05, 0x02, 0x00, 0x00
        };
        int apLen = 3 + appParams.length;
        headers.write(0x4C);
        headers.write((apLen >> 8) & 0xFF);
        headers.write(apLen & 0xFF);
        headers.write(appParams);

        byte[] hdrArr = headers.toByteArray();
        int pktLen = 3 + hdrArr.length;
        ByteArrayOutputStream req = new ByteArrayOutputStream(pktLen);
        req.write(0x83);
        req.write((pktLen >> 8) & 0xFF);
        req.write(pktLen & 0xFF);
        req.write(hdrArr);
        os.write(req.toByteArray());
        os.flush();

        ByteArrayOutputStream bodyBuf = new ByteArrayOutputStream();
        int guard = 0;
        while (guard++ < 400) {
            byte[] resp = readObexPacket(dis);
            if (resp == null || resp.length < 3) break;
            int code = resp[0] & 0xFF;
            if (code == 0xC1 || code == 0xC3 || code == 0x41 || code == 0x43) {
                out.forbidden = true;
                return out;
            }
            if (code != 0x90 && code != 0xA0) {
                // 0xC4 Not Found (e.g. empty call log) or other error
                break;
            }

            int pos = 3;
            while (pos < resp.length) {
                int hi = resp[pos] & 0xFF;
                int enc = hi & 0xC0;
                if (enc == 0x00 || enc == 0x40) {
                    if (pos + 3 > resp.length) break;
                    int hlen = ((resp[pos + 1] & 0xFF) << 8) | (resp[pos + 2] & 0xFF);
                    if (hlen < 3 || pos + hlen > resp.length) break;
                    if (hi == 0x48 || hi == 0x49) {
                        bodyBuf.write(resp, pos + 3, hlen - 3);
                    }
                    pos += hlen;
                } else if (enc == 0x80) {
                    pos += 2;
                } else {
                    pos += 5;
                }
            }

            if (code == 0xA0) break;

            // Send GET Continue (0x83) with Connection-ID
            byte[] cont = new byte[]{
                    (byte) 0x83, 0x00, 0x08,
                    (byte) 0xCB, connId[0], connId[1], connId[2], connId[3]
            };
            os.write(cont);
            os.flush();
        }

        if (bodyBuf.size() > 0) {
            out.vcardText = new String(bodyBuf.toByteArray(), StandardCharsets.UTF_8);
        }
        return out;
    }

    private static void obexDisconnect(DataInputStream dis, OutputStream os, byte[] connId) {
        try {
            byte[] pkt = new byte[]{
                    (byte) 0x81, 0x00, 0x08,
                    (byte) 0xCB, connId[0], connId[1], connId[2], connId[3]
            };
            os.write(pkt);
            os.flush();
            readObexPacket(dis);
        } catch (Throwable ignored) {}
    }

    private static byte[] readObexPacket(DataInputStream dis) throws IOException {
        int b0 = dis.read();
        if (b0 < 0) return null;
        int hi = dis.read();
        int lo = dis.read();
        if (hi < 0 || lo < 0) return null;
        int len = (hi << 8) | lo;
        if (len < 3 || len > 131072) return null;
        byte[] pkt = new byte[len];
        pkt[0] = (byte) b0;
        pkt[1] = (byte) hi;
        pkt[2] = (byte) lo;
        if (len > 3) {
            dis.readFully(pkt, 3, len - 3);
        }
        return pkt;
    }

    public static int importVcardContacts(String vcardText, FoneStore store) {
        List<String> lines = unfoldVcardLines(vcardText);
        int imported = 0;
        String curName = "";
        String curN = "";
        List<String> curTels = new ArrayList<String>();

        for (String line : lines) {
            String up = line.toUpperCase(Locale.US);
            if (up.startsWith("BEGIN:VCARD")) {
                curName = "";
                curN = "";
                curTels.clear();
            } else if (up.startsWith("FN:") || up.startsWith("FN;")) {
                curName = decodeVcardValue(line);
            } else if (up.startsWith("N:") || up.startsWith("N;")) {
                String rawN = decodeVcardValue(line);
                if (!rawN.isEmpty()) {
                    String[] parts = rawN.split(";");
                    String first = parts.length > 1 ? parts[1].trim() : "";
                    String last = parts.length > 0 ? parts[0].trim() : "";
                    curN = (first + " " + last).trim();
                }
            } else if (up.startsWith("TEL:") || up.startsWith("TEL;")) {
                String tel = decodeVcardValue(line);
                if (!TextUtils.isEmpty(tel)) curTels.add(tel);
            } else if (up.startsWith("END:VCARD")) {
                String finalName = !TextUtils.isEmpty(curName) ? curName : curN;
                for (String t : curTels) {
                    if (FoneStore.normalizeDigits(t).length() >= 3) {
                        store.saveOrUpdateBtContact(
                                TextUtils.isEmpty(finalName) ? FoneStore.formatPhoneBr(t) : finalName,
                                t);
                        imported++;
                        break; // primary number per contact card
                    }
                }
            }
        }
        return imported;
    }

    private static int importVcardCalls(String vcardText, int defaultCallType, FoneStore store) {
        List<String> lines = unfoldVcardLines(vcardText);
        int imported = 0;
        String curName = "";
        String curN = "";
        String curTel = "";
        long curTs = 0L;
        int curType = defaultCallType;

        for (String line : lines) {
            String up = line.toUpperCase(Locale.US);
            if (up.startsWith("BEGIN:VCARD")) {
                curName = "";
                curN = "";
                curTel = "";
                curTs = 0L;
                curType = defaultCallType;
            } else if (up.startsWith("FN:") || up.startsWith("FN;")) {
                curName = decodeVcardValue(line);
            } else if (up.startsWith("N:") || up.startsWith("N;")) {
                String rawN = decodeVcardValue(line);
                String[] parts = rawN.split(";");
                String first = parts.length > 1 ? parts[1].trim() : "";
                String last = parts.length > 0 ? parts[0].trim() : "";
                curN = (first + " " + last).trim();
            } else if (up.startsWith("TEL:") || up.startsWith("TEL;")) {
                if (curTel.isEmpty()) curTel = decodeVcardValue(line);
            } else if (up.startsWith("X-IRMC-CALL-DATETIME")) {
                if (up.contains("MISSED")) curType = FoneStore.CALL_MISSED;
                else if (up.contains("DIALED")) curType = FoneStore.CALL_OUTGOING;
                else if (up.contains("RECEIVED")) curType = FoneStore.CALL_ANSWERED;
                String dt = decodeVcardValue(line).replaceAll("[^0-9T]", "");
                curTs = parseIrmcTimestamp(dt);
            } else if (up.startsWith("END:VCARD")) {
                if (FoneStore.normalizeDigits(curTel).length() >= 3) {
                    String finalName = !TextUtils.isEmpty(curName) ? curName : curN;
                    long ts = curTs > 0L ? curTs : (System.currentTimeMillis() - imported * 60000L);
                    store.recordSyncedCallIfNew(finalName, curTel, curType, ts, curType == FoneStore.CALL_MISSED ? 0 : 15);
                    imported++;
                }
            }
        }
        return imported;
    }

    private static List<String> unfoldVcardLines(String raw) {
        List<String> out = new ArrayList<String>();
        if (TextUtils.isEmpty(raw)) return out;
        String[] split = raw.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        for (String s : split) {
            if ((s.startsWith(" ") || s.startsWith("\t")) && !out.isEmpty()) {
                int last = out.size() - 1;
                out.set(last, out.get(last) + s.substring(1));
            } else if (!out.isEmpty() && out.get(out.size() - 1).endsWith("=")
                    && out.get(out.size() - 1).toUpperCase(Locale.US).contains("QUOTED-PRINTABLE")) {
                int last = out.size() - 1;
                String prev = out.get(last);
                out.set(last, prev.substring(0, prev.length() - 1) + s);
            } else if (!s.trim().isEmpty()) {
                out.add(s);
            }
        }
        return out;
    }

    public static String decodeVcardValue(String line) {
        int idx = line.indexOf(':');
        if (idx < 0) return "";
        String meta = line.substring(0, idx).toUpperCase(Locale.US);
        String val = line.substring(idx + 1).trim();
        if (meta.contains("QUOTED-PRINTABLE")) {
            val = decodeQuotedPrintable(val);
        }
        return val.replace("\\,", ",").replace("\\;", ";").trim();
    }

    private static String decodeQuotedPrintable(String s) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '=' && i + 2 < s.length()) {
                int hi = Character.digit(s.charAt(i + 1), 16);
                int lo = Character.digit(s.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    baos.write((hi << 4) | lo);
                    i += 2;
                    continue;
                }
            }
            baos.write((byte) c);
        }
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static long parseIrmcTimestamp(String dt) {
        if (TextUtils.isEmpty(dt)) return 0L;
        try {
            if (dt.length() >= 15) {
                SimpleDateFormat sdf = new SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US);
                Date d = sdf.parse(dt.substring(0, 15));
                if (d != null) return d.getTime();
            }
        } catch (Exception ignored) {}
        return 0L;
    }

    private static void closeQuiet(BluetoothSocket s) {
        if (s != null) {
            try { s.close(); } catch (Throwable ignored) {}
        }
    }
}
