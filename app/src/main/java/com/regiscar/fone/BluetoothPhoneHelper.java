package com.regiscar.fone;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.net.Uri;
import android.provider.Settings;
import android.text.TextUtils;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Automotive Bluetooth HFP / K4811 NWD Hands-Free Phone Bridge.
 * Handles:
 * - Paired phone discovery & active Bluetooth connection status
 * - Hybrid dialing (K4811 NWD native BT MCU broadcasts + Android ACTION_CALL / ACTION_DIAL)
 * - Call audio routing (Car Speakers / Phone Handset), Mic Mute, Hangup & DTMF tones
 */
public class BluetoothPhoneHelper {
    public static class BtDeviceInfo {
        public final String name;
        public final String address;
        public final boolean connected;

        public BtDeviceInfo(String name, String address, boolean connected) {
            this.name = TextUtils.isEmpty(name) ? address : name;
            this.address = address == null ? "" : address;
            this.connected = connected;
        }
    }

    private final Context ctx;
    private final AudioManager audioManager;
    private BluetoothAdapter adapter;
    private ToneGenerator toneGen;

    public BluetoothPhoneHelper(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.audioManager = (AudioManager) this.ctx.getSystemService(Context.AUDIO_SERVICE);
        try {
            this.adapter = BluetoothAdapter.getDefaultAdapter();
        } catch (Exception ignored) {}
    }

    public boolean isBluetoothSupported() {
        return adapter != null;
    }

    public boolean isBluetoothEnabled() {
        try {
            return adapter != null && adapter.isEnabled();
        } catch (Exception e) {
            return false;
        }
    }

    public void setBluetoothEnabled(boolean enable) {
        try {
            if (adapter == null) return;
            if (enable && !adapter.isEnabled()) adapter.enable();
            else if (!enable && adapter.isEnabled()) adapter.disable();
        } catch (Exception ignored) {}
    }

    public List<BtDeviceInfo> getPairedPhones() {
        List<BtDeviceInfo> list = new ArrayList<BtDeviceInfo>();
        if (adapter == null || !isBluetoothEnabled()) return list;
        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null) {
                for (BluetoothDevice d : bonded) {
                    boolean conn = isDeviceConnectedReflect(d);
                    list.add(new BtDeviceInfo(d.getName(), d.getAddress(), conn));
                }
            }
        } catch (Exception ignored) {}
        return list;
    }

    public BtDeviceInfo getConnectedPhone() {
        List<BtDeviceInfo> paired = getPairedPhones();
        for (BtDeviceInfo d : paired) {
            if (d.connected) return d;
        }
        return null;
    }

    public String getConnectionBadgeText() {
        if (!isBluetoothSupported()) return "Bluetooth indisponível (Modo Simulação)";
        if (!isBluetoothEnabled()) return "Bluetooth Desligado";
        BtDeviceInfo conn = getConnectedPhone();
        if (conn != null) return "Conectado: " + conn.name;
        List<BtDeviceInfo> paired = getPairedPhones();
        if (!paired.isEmpty()) return paired.size() + " pareado(s) • Toque p/ conectar";
        return "Bluetooth Ligado • Nenhum celular conectado";
    }

    public void triggerConnectDevice(String macAddress) {
        if (TextUtils.isEmpty(macAddress)) return;
        try {
            // Native K4811 NWD BT connect broadcast
            Intent nwd = new Intent("com.nwd.action.ACTION_BT_CONNECT");
            nwd.putExtra("address", macAddress);
            nwd.putExtra("mac", macAddress);
            ctx.sendBroadcast(nwd);
        } catch (Exception ignored) {}
        try {
            openBluetoothSettings();
        } catch (Exception ignored) {}
    }

    public void triggerPhonebookSync() {
        try {
            ctx.sendBroadcast(new Intent("com.nwd.action.ACTION_BT_SYNC_PHONEBOOK"));
            ctx.sendBroadcast(new Intent("com.nwd.action.ACTION_BT_DOWNLOAD_PHONEBOOK"));
        } catch (Exception ignored) {}
    }

    public void openBluetoothSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_BLUETOOTH_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Exception ignored) {}
    }

    /**
     * Initiates an outgoing call through the connected Bluetooth phone using K4811 NWD
     * hands-free broadcasts + standard Android call fallback.
     */
    public void dialNumber(String rawNumber) {
        String clean = rawNumber == null ? "" : rawNumber.replaceAll("[^0-9+*#]", "");
        if (clean.isEmpty()) return;

        // 1. K4811 / NWD MCU native Bluetooth hands-free dial broadcasts (keeps RegisCar Fone HUD on screen)
        try {
            Intent src = new Intent("com.nwd.action.ACTION_REQUEST_CHANGE_SOURCE");
            src.putExtra("extra_source_id", (byte) 5); // BT Phone audio channel on K4811
            ctx.sendBroadcast(src);

            Intent dial1 = new Intent("com.nwd.action.ACTION_BT_DIAL");
            dial1.putExtra("number", clean);
            dial1.putExtra("phone_number", clean);
            ctx.sendBroadcast(dial1);

            Intent dial2 = new Intent("com.nwd.action.ACTION_CALL_OUT");
            dial2.putExtra("number", clean);
            ctx.sendBroadcast(dial2);
        } catch (Exception ignored) {}
    }

    /** Optional explicit fallback to Android system telephony dialer (e.g. 4G SIM head units). */
    public void openSystemDialer(String rawNumber) {
        String clean = rawNumber == null ? "" : rawNumber.replaceAll("[^0-9+*#]", "");
        if (clean.isEmpty()) return;
        try {
            Intent call = new Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(clean)));
            call.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(call);
        } catch (Exception e) {
            try {
                Intent dial = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(clean)));
                dial.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(dial);
            } catch (Exception ignored) {}
        }
    }

    public void hangupCall() {
        try {
            ctx.sendBroadcast(new Intent("com.nwd.action.ACTION_BT_HANGUP"));
            ctx.sendBroadcast(new Intent("com.nwd.action.ACTION_BT_END_CALL"));
        } catch (Exception ignored) {}
        setMicMuted(false);
    }

    public void answerCall() {
        try {
            ctx.sendBroadcast(new Intent("com.nwd.action.ACTION_BT_ANSWER"));
        } catch (Exception ignored) {}
    }

    public void setMicMuted(boolean muted) {
        try {
            if (audioManager != null) audioManager.setMicrophoneMute(muted);
            Intent m = new Intent("com.nwd.action.ACTION_BT_MIC_MUTE");
            m.putExtra("mute", muted);
            ctx.sendBroadcast(m);
        } catch (Exception ignored) {}
    }

    public void setCarAudioRoute(boolean carSpeakers) {
        try {
            if (audioManager != null) {
                if (carSpeakers) {
                    audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
                    audioManager.startBluetoothSco();
                    audioManager.setBluetoothScoOn(true);
                    audioManager.setSpeakerphoneOn(true);
                } else {
                    audioManager.stopBluetoothSco();
                    audioManager.setBluetoothScoOn(false);
                    audioManager.setSpeakerphoneOn(false);
                }
            }
            Intent sw = new Intent("com.nwd.action.ACTION_BT_SWITCH_AUDIO");
            sw.putExtra("car_audio", carSpeakers);
            ctx.sendBroadcast(sw);
        } catch (Exception ignored) {}
    }

    public void sendDtmfDigit(char digit) {
        try {
            Intent dtmf = new Intent("com.nwd.action.ACTION_BT_DTMF");
            dtmf.putExtra("digit", String.valueOf(digit));
            ctx.sendBroadcast(dtmf);
        } catch (Exception ignored) {}
        playKeyTone(digit);
    }

    public void playKeyTone(char ch) {
        try {
            if (toneGen == null) toneGen = new ToneGenerator(AudioManager.STREAM_MUSIC, 65);
            int tone;
            switch (ch) {
                case '0': tone = ToneGenerator.TONE_DTMF_0; break;
                case '1': tone = ToneGenerator.TONE_DTMF_1; break;
                case '2': tone = ToneGenerator.TONE_DTMF_2; break;
                case '3': tone = ToneGenerator.TONE_DTMF_3; break;
                case '4': tone = ToneGenerator.TONE_DTMF_4; break;
                case '5': tone = ToneGenerator.TONE_DTMF_5; break;
                case '6': tone = ToneGenerator.TONE_DTMF_6; break;
                case '7': tone = ToneGenerator.TONE_DTMF_7; break;
                case '8': tone = ToneGenerator.TONE_DTMF_8; break;
                case '9': tone = ToneGenerator.TONE_DTMF_9; break;
                case '*': tone = ToneGenerator.TONE_DTMF_S; break;
                case '#': tone = ToneGenerator.TONE_DTMF_P; break;
                default: tone = ToneGenerator.TONE_PROP_BEEP; break;
            }
            toneGen.startTone(tone, 90);
        } catch (Exception ignored) {}
    }

    public void release() {
        try { if (toneGen != null) toneGen.release(); } catch (Exception ignored) {}
        toneGen = null;
    }

    private static boolean isDeviceConnectedReflect(BluetoothDevice device) {
        try {
            Method m = device.getClass().getMethod("isConnected");
            Object res = m.invoke(device);
            return res instanceof Boolean && ((Boolean) res);
        } catch (Exception e) {
            return false;
        }
    }
}
