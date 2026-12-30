package com.regiscar.fone;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.net.Uri;
import android.provider.Settings;
import android.text.TextUtils;

import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Automotive Bluetooth HFP / RFCOMM / K4811 NWD Hands-Free Phone Bridge (v2.3.0).
 *
 * Multi-layer real call engine for Android 10 head units paired with iPhone & Android:
 *  Layer 1: Android BluetoothHeadsetClient (HFP Client profile 16) via reflection -> real dial(),
 *           terminateCall(), acceptCall(), sendDTMF(), connectAudio() / disconnectAudio().
 *  Layer 2: Direct HFP Audio Gateway RFCOMM socket (UUID 0000111F) sending AT+BRSF / ATD<num>;\r
 *           + AudioManager Bluetooth SCO routing when HFP Client proxy isn't exposed by the ROM.
 *  Layer 3: OEM head-unit MCU broadcasts (K4811/NWD, GocSDK, FYT/SYU, Topway, XYAuto).
 *  Layer 4: Direct handoff to the OEM BT Phone app or Android ACTION_CALL / ACTION_DIAL.
 */
public class BluetoothPhoneHelper {
    private static final int PROFILE_HEADSET_CLIENT = 16; // BluetoothProfile.HEADSET_CLIENT (hidden SDK API)
    private static final UUID UUID_HFP_AG = UUID.fromString("0000111F-0000-1000-8000-00805F9B34FB");
    private static final UUID UUID_HSP_AG = UUID.fromString("00001112-0000-1000-8000-00805F9B34FB");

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

    public static class DialResult {
        public final boolean realChannelConfirmed;
        public final String channelLabel;
        public final String detail;

        public DialResult(boolean realChannelConfirmed, String channelLabel, String detail) {
            this.realChannelConfirmed = realChannelConfirmed;
            this.channelLabel = channelLabel;
            this.detail = detail;
        }
    }

    public interface DialCallback {
        void onDialResult(DialResult result);
    }

    private final Context ctx;
    private final AudioManager audioManager;
    private BluetoothAdapter adapter;
    private ToneGenerator toneGen;
    private final ExecutorService btExec = Executors.newSingleThreadExecutor();

    // Layer 1: Android HFP Client profile proxy (BluetoothHeadsetClient)
    private volatile BluetoothProfile hfpClientProxy;
    private final BluetoothProfile.ServiceListener hfpProfileListener = new BluetoothProfile.ServiceListener() {
        @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
            if (profile == PROFILE_HEADSET_CLIENT) {
                hfpClientProxy = proxy;
            }
        }
        @Override public void onServiceDisconnected(int profile) {
            if (profile == PROFILE_HEADSET_CLIENT) {
                hfpClientProxy = null;
            }
        }
    };

    // Layer 2: Active RFCOMM HFP AT command socket (kept open during call for AT+CHUP / AT+VTS)
    private volatile BluetoothSocket activeHfpSocket;
    private volatile OutputStream activeHfpOut;

    public BluetoothPhoneHelper(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.audioManager = (AudioManager) this.ctx.getSystemService(Context.AUDIO_SERVICE);
        try {
            this.adapter = BluetoothAdapter.getDefaultAdapter();
            if (this.adapter != null) {
                this.adapter.getProfileProxy(this.ctx, hfpProfileListener, PROFILE_HEADSET_CLIENT);
            }
        } catch (Throwable ignored) {}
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
            List<BluetoothDevice> hfpDevs = getHfpConnectedDevices();
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null) {
                for (BluetoothDevice d : bonded) {
                    boolean conn = isDeviceConnectedReflect(d) || containsDevice(hfpDevs, d);
                    list.add(new BtDeviceInfo(d.getName(), d.getAddress(), conn));
                }
            }
        } catch (Exception ignored) {}
        return list;
    }

    private static boolean containsDevice(List<BluetoothDevice> list, BluetoothDevice target) {
        if (list == null || target == null) return false;
        String addr = target.getAddress();
        for (BluetoothDevice d : list) {
            if (d != null && addr != null && addr.equalsIgnoreCase(d.getAddress())) return true;
        }
        return false;
    }

    private List<BluetoothDevice> getHfpConnectedDevices() {
        List<BluetoothDevice> out = new ArrayList<BluetoothDevice>();
        BluetoothProfile proxy = hfpClientProxy;
        if (proxy == null) return out;
        try {
            List<BluetoothDevice> devs = proxy.getConnectedDevices();
            if (devs != null) out.addAll(devs);
        } catch (Throwable ignored) {}
        return out;
    }

    private BluetoothDevice findActiveRemoteDevice() {
        List<BluetoothDevice> hfpDevs = getHfpConnectedDevices();
        if (!hfpDevs.isEmpty()) return hfpDevs.get(0);
        if (adapter == null || !isBluetoothEnabled()) return null;
        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null) {
                for (BluetoothDevice d : bonded) {
                    if (isDeviceConnectedReflect(d)) return d;
                }
            }
        } catch (Throwable ignored) {}
        return null;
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
        if (conn != null) {
            String suffix = (hfpClientProxy != null && !getHfpConnectedDevices().isEmpty()) ? " (HFP)" : "";
            return "Conectado: " + conn.name + suffix;
        }
        List<BtDeviceInfo> paired = getPairedPhones();
        if (!paired.isEmpty()) return paired.size() + " pareado(s) • Toque p/ conectar";
        return "Bluetooth Ligado • Nenhum celular conectado";
    }

    public void triggerConnectDevice(String macAddress) {
        if (TextUtils.isEmpty(macAddress)) return;
        try {
            Intent nwd = new Intent("com.nwd.action.ACTION_BT_CONNECT");
            nwd.putExtra("address", macAddress);
            nwd.putExtra("mac", macAddress);
            ctx.sendBroadcast(nwd);
        } catch (Exception ignored) {}
        // Try HFP Client connect via reflection
        try {
            if (adapter != null && hfpClientProxy != null) {
                BluetoothDevice dev = adapter.getRemoteDevice(macAddress);
                Method m = hfpClientProxy.getClass().getMethod("connect", BluetoothDevice.class);
                m.invoke(hfpClientProxy, dev);
            }
        } catch (Throwable ignored) {}
        try {
            openBluetoothSettings();
        } catch (Exception ignored) {}
    }

    public void triggerPhonebookSync() {
        try {
            ctx.sendBroadcast(new Intent("com.nwd.action.ACTION_BT_SYNC_PHONEBOOK"));
            ctx.sendBroadcast(new Intent("com.nwd.action.ACTION_BT_DOWNLOAD_PHONEBOOK"));
            ctx.sendBroadcast(new Intent("com.goodocom.gocsdk.SYNC_PHONEBOOK"));
            ctx.sendBroadcast(new Intent("com.syu.bt.SYNC_PHONEBOOK"));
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
     * Initiates an outgoing call through the connected Bluetooth phone using a real 3-layer engine:
     * 1. Android BluetoothHeadsetClient.dial(device, number) + connectAudio(device)
     * 2. Direct RFCOMM HFP Audio Gateway (UUID 0000111F) sending ATD<number>;\r + Bluetooth SCO
     * 3. OEM K4811/NWD/GocSDK/SYU/Topway broadcasts
     */
    public void dialNumber(final String rawNumber, final DialCallback cb) {
        final String clean = rawNumber == null ? "" : rawNumber.replaceAll("[^0-9+*#]", "");
        if (clean.isEmpty()) {
            if (cb != null) cb.onDialResult(new DialResult(false, "Número vazio", ""));
            return;
        }

        // Always wake Bluetooth audio channel on OEM MCU (non-blocking)
        sendOemDialBroadcasts(clean);

        btExec.execute(new Runnable() {
            @Override public void run() {
                BluetoothDevice target = findActiveRemoteDevice();
                String targetName = (target != null && !TextUtils.isEmpty(target.getName()))
                        ? target.getName() : "Celular Bluetooth";

                // LAYER 1: Real Android BluetoothHeadsetClient (HFP Client Profile 16)
                if (target != null && tryHfpClientDial(target, clean)) {
                    tryHfpClientConnectAudio(target, true);
                    enableBluetoothScoAudio(true);
                    if (cb != null) {
                        cb.onDialResult(new DialResult(true,
                                "✓ Canal: Bluetooth HFP (" + targetName + ")",
                                "Chamada enviada via Hands-Free HFP para " + targetName));
                    }
                    return;
                }

                // LAYER 2: Direct RFCOMM HFP Audio Gateway (ATD<number>;) — works on iPhone & Android even when ROM omits HFP Client API!
                if (target != null && tryRfcommHfpDial(target, clean)) {
                    enableBluetoothScoAudio(true);
                    if (cb != null) {
                        cb.onDialResult(new DialResult(true,
                                "✓ Canal: HFP Direto ATD (" + targetName + ")",
                                "Comando ATD enviado ao " + targetName + " via Bluetooth Hands-Free"));
                    }
                    return;
                }

                // LAYER 3: Only OEM broadcasts could be fired (common when head unit's proprietary BT app holds UART chip)
                enableBluetoothScoAudio(true);
                if (cb != null) {
                    String hint = target == null
                            ? "⚠ Nenhum celular Bluetooth conectado — conecte seu celular ou use 'BT Central'"
                            : "⚠ Central usa BT proprietário — se não tocar áudio, toque em '📲 BT Central'";
                    cb.onDialResult(new DialResult(false, hint, "Broadcasts OEM enviados para " + clean));
                }
            }
        });
    }

    public void dialNumber(String rawNumber) {
        dialNumber(rawNumber, null);
    }

    private boolean tryHfpClientDial(BluetoothDevice device, String clean) {
        BluetoothProfile proxy = hfpClientProxy;
        if (proxy == null || device == null) return false;
        try {
            // Ensure device is in HFP connected list (or try dialing directly anyway)
            Method dialMethod = proxy.getClass().getMethod("dial", BluetoothDevice.class, String.class);
            Object callObj = dialMethod.invoke(proxy, device, clean);
            if (callObj != null) {
                if (callObj instanceof Boolean) return (Boolean) callObj;
                return true; // Android 9/10 returns BluetoothHeadsetClientCall object when accepted!
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private void tryHfpClientConnectAudio(BluetoothDevice device, boolean connect) {
        BluetoothProfile proxy = hfpClientProxy;
        if (proxy == null || device == null) return;
        try {
            Method m = proxy.getClass().getMethod(connect ? "connectAudio" : "disconnectAudio", BluetoothDevice.class);
            m.invoke(proxy, device);
        } catch (Throwable ignored) {}
    }

    private boolean tryRfcommHfpDial(BluetoothDevice device, String clean) {
        closeActiveHfpSocket();
        if (device == null) return false;
        try {
            if (adapter != null) {
                try { adapter.cancelDiscovery(); } catch (Throwable ignored) {}
            }
            BluetoothSocket sock = openHfpSocket(device);
            if (sock == null) return false;

            OutputStream os = sock.getOutputStream();
            InputStream is = sock.getInputStream();

            // Standard HFP SLC minimal handshake so iOS / Android accepts ATD immediately
            sendAtAndDrain(os, is, "AT+BRSF=24\r", 220);
            sendAtAndDrain(os, is, "AT+CIND=?\r", 180);
            sendAtAndDrain(os, is, "AT+CIND?\r", 180);
            sendAtAndDrain(os, is, "AT+CMER=3,0,0,1\r", 180);
            String resp = sendAtAndDrain(os, is, "ATD" + clean + ";\r", 650);

            if (resp != null && resp.toUpperCase().contains("ERROR")) {
                try { sock.close(); } catch (Throwable ignored) {}
                return false;
            }
            activeHfpSocket = sock;
            activeHfpOut = os;
            return true;
        } catch (Throwable e) {
            closeActiveHfpSocket();
            return false;
        }
    }

    private BluetoothSocket openHfpSocket(BluetoothDevice device) {
        UUID[] uuids = new UUID[]{UUID_HFP_AG, UUID_HSP_AG};
        for (UUID u : uuids) {
            try {
                BluetoothSocket s = device.createRfcommSocketToServiceRecord(u);
                s.connect();
                return s;
            } catch (Throwable ignored) {}
            try {
                BluetoothSocket s = device.createInsecureRfcommSocketToServiceRecord(u);
                s.connect();
                return s;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private String sendAtAndDrain(OutputStream os, InputStream is, String cmd, int waitMs) {
        try {
            os.write(cmd.getBytes(StandardCharsets.US_ASCII));
            os.flush();
            long end = System.currentTimeMillis() + waitMs;
            StringBuilder sb = new StringBuilder();
            byte[] buf = new byte[256];
            while (System.currentTimeMillis() < end) {
                if (is.available() > 0) {
                    int n = is.read(buf);
                    if (n > 0) {
                        sb.append(new String(buf, 0, n, StandardCharsets.US_ASCII));
                        String cur = sb.toString();
                        if (cur.contains("OK") || cur.contains("ERROR")) break;
                    }
                } else {
                    Thread.sleep(30);
                }
            }
            return sb.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    private void closeActiveHfpSocket() {
        try { if (activeHfpOut != null) activeHfpOut.close(); } catch (Throwable ignored) {}
        try { if (activeHfpSocket != null) activeHfpSocket.close(); } catch (Throwable ignored) {}
        activeHfpOut = null;
        activeHfpSocket = null;
    }

    private void sendOemDialBroadcasts(String clean) {
        try {
            Intent src = new Intent("com.nwd.action.ACTION_REQUEST_CHANGE_SOURCE");
            src.putExtra("extra_source_id", (byte) 5);
            ctx.sendBroadcast(src);

            String[] actions = new String[]{
                    "com.nwd.action.ACTION_BT_DIAL",
                    "com.nwd.action.ACTION_CALL_OUT",
                    "com.goodocom.gocsdk.DIAL",
                    "com.syu.bt.DIAL",
                    "com.ts.MainUI.BT_DIAL",
                    "com.xyauto.bt.DIAL",
                    "com.tw.bt.DIAL"
            };
            for (String act : actions) {
                Intent i = new Intent(act);
                i.putExtra("number", clean);
                i.putExtra("phone_number", clean);
                i.putExtra("phone", clean);
                ctx.sendBroadcast(i);
            }
        } catch (Exception ignored) {}
    }

    /**
     * Explicit handoff to the head unit's built-in OEM Bluetooth Phone app (K4811/NWD/FYT/GocSDK/Topway)
     * or Android system telephony dialer. Useful when the head unit's MCU reserves the BT chip exclusively.
     */
    public boolean launchOemBluetoothOrSystemDialer(String rawNumber) {
        String clean = rawNumber == null ? "" : rawNumber.replaceAll("[^0-9+*#]", "");
        // 1. Try known head-unit OEM BT phone packages with number extra
        String[] oemPkgs = new String[]{
                "com.nwd.bt",
                "com.nwd.bluetooth",
                "com.goodocom.gocsdk",
                "com.syu.bt",
                "com.xyauto.bt",
                "com.tw.bt",
                "com.car.bt",
                "com.microntek.bt",
                "com.ts.bt",
                "com.qf.bt"
        };
        PackageManager pm = ctx.getPackageManager();
        for (String pkg : oemPkgs) {
            try {
                Intent li = pm.getLaunchIntentForPackage(pkg);
                if (li != null) {
                    li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    if (!clean.isEmpty()) {
                        li.putExtra("number", clean);
                        li.putExtra("phone_number", clean);
                        li.putExtra("phone", clean);
                    }
                    ctx.startActivity(li);
                    if (!clean.isEmpty()) sendOemDialBroadcasts(clean);
                    return true;
                }
            } catch (Throwable ignored) {}
        }

        // 2. Fallback to Android ACTION_CALL / ACTION_DIAL (excluding ourselves so we don't loop!)
        if (!clean.isEmpty()) {
            try {
                Intent call = new Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(clean)));
                call.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(call);
                return true;
            } catch (Throwable ignored) {}
            try {
                Intent dial = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(clean)));
                dial.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                // Avoid looping back into RegisCar Fone if it's the only DIAL handler
                if (dial.resolveActivity(pm) != null
                        && !ctx.getPackageName().equals(dial.resolveActivity(pm).getPackageName())) {
                    ctx.startActivity(dial);
                    return true;
                }
            } catch (Throwable ignored) {}
        }
        return false;
    }

    /** Optional explicit fallback to Android system telephony dialer (e.g. 4G SIM head units). */
    public void openSystemDialer(String rawNumber) {
        launchOemBluetoothOrSystemDialer(rawNumber);
    }

    public void hangupCall() {
        btExec.execute(new Runnable() {
            @Override public void run() {
                // Layer 1: HFP Client terminateCall
                BluetoothProfile proxy = hfpClientProxy;
                BluetoothDevice target = findActiveRemoteDevice();
                if (proxy != null && target != null) {
                    try {
                        // Try terminateCall(device, null) or terminateCall(device, 0)
                        for (Method m : proxy.getClass().getMethods()) {
                            if ("terminateCall".equals(m.getName()) && m.getParameterTypes().length == 2) {
                                Class<?> p1 = m.getParameterTypes()[1];
                                if (p1 == int.class) m.invoke(proxy, target, 0);
                                else m.invoke(proxy, target, null);
                                break;
                            }
                        }
                    } catch (Throwable ignored) {}
                    tryHfpClientConnectAudio(target, false);
                }

                // Layer 2: RFCOMM HFP AT+CHUP
                if (activeHfpOut != null) {
                    try {
                        activeHfpOut.write("AT+CHUP\r".getBytes(StandardCharsets.US_ASCII));
                        activeHfpOut.flush();
                        Thread.sleep(120);
                    } catch (Throwable ignored) {}
                    closeActiveHfpSocket();
                }

                enableBluetoothScoAudio(false);
            }
        });

        // Layer 3: OEM broadcasts
        try {
            ctx.sendBroadcast(new Intent("com.nwd.action.ACTION_BT_HANGUP"));
            ctx.sendBroadcast(new Intent("com.nwd.action.ACTION_BT_END_CALL"));
            ctx.sendBroadcast(new Intent("com.goodocom.gocsdk.HANGUP"));
            ctx.sendBroadcast(new Intent("com.syu.bt.HANGUP"));
        } catch (Exception ignored) {}
        setMicMuted(false);
    }

    public void answerCall() {
        btExec.execute(new Runnable() {
            @Override public void run() {
                BluetoothProfile proxy = hfpClientProxy;
                BluetoothDevice target = findActiveRemoteDevice();
                if (proxy != null && target != null) {
                    try {
                        Method m = proxy.getClass().getMethod("acceptCall", BluetoothDevice.class, int.class);
                        m.invoke(proxy, target, 0); // CALL_ACCEPT_NONE = 0
                        tryHfpClientConnectAudio(target, true);
                    } catch (Throwable ignored) {}
                }
                if (activeHfpOut != null) {
                    try {
                        activeHfpOut.write("ATA\r".getBytes(StandardCharsets.US_ASCII));
                        activeHfpOut.flush();
                    } catch (Throwable ignored) {}
                }
                enableBluetoothScoAudio(true);
            }
        });
        try {
            ctx.sendBroadcast(new Intent("com.nwd.action.ACTION_BT_ANSWER"));
            ctx.sendBroadcast(new Intent("com.goodocom.gocsdk.ANSWER"));
            ctx.sendBroadcast(new Intent("com.syu.bt.ANSWER"));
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

    public void setCarAudioRoute(final boolean carSpeakers) {
        btExec.execute(new Runnable() {
            @Override public void run() {
                BluetoothDevice target = findActiveRemoteDevice();
                if (target != null) {
                    tryHfpClientConnectAudio(target, carSpeakers);
                }
                enableBluetoothScoAudio(carSpeakers);
            }
        });
        try {
            Intent sw = new Intent("com.nwd.action.ACTION_BT_SWITCH_AUDIO");
            sw.putExtra("car_audio", carSpeakers);
            ctx.sendBroadcast(sw);
        } catch (Exception ignored) {}
    }

    private void enableBluetoothScoAudio(boolean enable) {
        try {
            if (audioManager == null) return;
            if (enable) {
                audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
                audioManager.setSpeakerphoneOn(false); // Do NOT force speakerphone ON when routing via BT SCO!
                audioManager.startBluetoothSco();
                audioManager.setBluetoothScoOn(true);
            } else {
                audioManager.stopBluetoothSco();
                audioManager.setBluetoothScoOn(false);
                audioManager.setMode(AudioManager.MODE_NORMAL);
            }
        } catch (Throwable ignored) {}
    }

    public void sendDtmfDigit(final char digit) {
        btExec.execute(new Runnable() {
            @Override public void run() {
                BluetoothProfile proxy = hfpClientProxy;
                BluetoothDevice target = findActiveRemoteDevice();
                if (proxy != null && target != null) {
                    try {
                        Method m = proxy.getClass().getMethod("sendDTMF", BluetoothDevice.class, byte.class);
                        m.invoke(proxy, target, (byte) digit);
                    } catch (Throwable ignored) {}
                }
                if (activeHfpOut != null) {
                    try {
                        activeHfpOut.write(("AT+VTS=" + digit + "\r").getBytes(StandardCharsets.US_ASCII));
                        activeHfpOut.flush();
                    } catch (Throwable ignored) {}
                }
            }
        });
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
        closeActiveHfpSocket();
        try {
            if (adapter != null && hfpClientProxy != null) {
                adapter.closeProfileProxy(PROFILE_HEADSET_CLIENT, hfpClientProxy);
                hfpClientProxy = null;
            }
        } catch (Throwable ignored) {}
        try { if (toneGen != null) toneGen.release(); } catch (Exception ignored) {}
        toneGen = null;
        try { btExec.shutdownNow(); } catch (Throwable ignored) {}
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
