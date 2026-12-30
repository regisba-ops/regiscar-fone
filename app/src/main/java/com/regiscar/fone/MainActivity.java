package com.regiscar.fone;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * RegisCar Fone — Aplicativo Automotivo de Telefone Bluetooth (1280x720 Landscape)
 * Recursos:
 * - Discador grande com T9 / identificação instantânea de contato + Contatos Favoritos 1-toque
 * - Agenda de Contatos (sincronização Bluetooth PBAP + local + importação contatos.vcf)
 * - Histórico de Chamadas filtrado (Todas, Atendidas, Recebidas, Não Atendidas, Efetuadas)
 * - Painel Bluetooth (pareados, status, sincronizar agenda, emergência Brasil)
 * - Tela Em Chamada automotiva (cronômetro, DTMF, Mudo, Áudio Carro/Celular, Desligar, SWC)
 * - Atualização OTA via GitHub (regisba-ops/regiscar-fone)
 */
public class MainActivity extends Activity {

    // Palette matching REGISCAR suite
    private static final int BG_MAIN = Color.parseColor("#0A0E14");
    private static final int BG_TOPBAR = Color.parseColor("#0F151E");
    private static final int BG_CARD = Color.parseColor("#131A24");
    private static final int BG_ELEV = Color.parseColor("#1B2635");
    private static final int BORDER = Color.parseColor("#243347");
    private static final int ACCENT = Color.parseColor("#00D4FF");
    private static final int GREEN = Color.parseColor("#2EE59D");
    private static final int GREEN_DARK = Color.parseColor("#062619");
    private static final int AMBER = Color.parseColor("#FF9F1C");
    private static final int RED = Color.parseColor("#FF5252");
    private static final int TEXT_PRI = Color.parseColor("#F2F7FF");
    private static final int TEXT_SEC = Color.parseColor("#8CA0B8");

    private static final int[] AVATAR_COLORS = new int[]{
            Color.parseColor("#0284C7"),
            Color.parseColor("#0D9488"),
            Color.parseColor("#7C3AED"),
            Color.parseColor("#D97706"),
            Color.parseColor("#E11D48"),
            Color.parseColor("#2563EB"),
            Color.parseColor("#059669")
    };

    private static final int TAB_DIALER = 0;
    private static final int TAB_CONTACTS = 1;
    private static final int TAB_CALLS = 2;
    private static final int TAB_BLUETOOTH = 3;

    private static final int REQ_PERMS = 501;
    private static final int REQ_VOICE_DIAL = 502;
    private static final int REQ_MIC_FOR_VOICE = 503;

    private android.speech.SpeechRecognizer activeSpeechRecognizer;
    private AlertDialog activeVoiceDialog;
    private android.speech.tts.TextToSpeech voiceTts;
    private volatile boolean voiceTtsReady = false;
    private boolean voiceAudioSuspended = false;
    private boolean voiceStreamMuted = false;
    private boolean autoPbapTriedThisSession = false;
    private volatile boolean isSyncingPbap = false;

    private FoneStore store;
    private BluetoothPhoneHelper btHelper;
    private UpdateManager updateManager;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    private int activeTab = TAB_DIALER;
    private int activeCallFilter = FoneStore.CALL_ALL;
    private boolean contactsOnlyFavs = false;
    private String contactsSearchQuery = "";
    private final StringBuilder dialedBuffer = new StringBuilder();

    // Top bar widgets (Drive-Safe 3.0: 3 primary tabs + BT pill + ☰ Mais + Home)
    private TextView[] tabButtons = new TextView[3];
    private TextView btStatusPill;
    private TextView btnMoreTop;

    // Main content container
    private FrameLayout contentHost;

    // Dialer tab dynamic views
    private TextView dialNumberView;
    private TextView dialMatchView;
    private LinearLayout favoritesGridContainer;

    // Contacts tab dynamic views
    private LinearLayout contactsListContainer;
    private TextView contactsCountLabel;

    // Calls tab dynamic views
    private LinearLayout callsListContainer;
    private TextView[] callFilterButtons = new TextView[5];

    // Bluetooth tab dynamic views
    private TextView btMainStatusText;
    private TextView btToggleBtn;
    private LinearLayout btPairedContainer;

    // In-Call Overlay state & views
    private FrameLayout inCallOverlay;
    private TextView inCallAvatar;
    private TextView inCallName;
    private TextView inCallNumber;
    private TextView inCallStatus;
    private TextView inCallChannelBadge;
    private TextView inCallDtmfEntered;
    private TextView btnInCallMute;
    private TextView btnInCallAudio;
    private TextView btnInCallDtmfToggle;
    private TextView btnInCallOemBt;
    private LinearLayout inCallActiveControls;
    private LinearLayout inCallIncomingControls;
    private LinearLayout inCallDtmfPanel;

    private boolean inCallActive = false;
    private boolean inCallIncoming = false;
    private boolean inCallMicMuted = false;
    private boolean inCallCarAudio = true;
    private boolean inCallDtmfVisible = false;
    private String currentCallName = "";
    private String currentCallPhone = "";
    private int currentCallType = FoneStore.CALL_OUTGOING;
    private long callStartEpochMs = 0L;
    private final StringBuilder dtmfDigits = new StringBuilder();

    private final Runnable callTimerTick = new Runnable() {
        @Override
        public void run() {
            if (!inCallActive) return;
            int elapsed = (int) Math.max(0, (System.currentTimeMillis() - callStartEpochMs) / 1000L);
            if (!inCallIncoming) {
                String prefix = elapsed < 3 ? "Chamando via Bluetooth • " : "Em chamada Bluetooth • ";
                if (inCallStatus != null) {
                    inCallStatus.setText(prefix + FoneStore.formatDuration(elapsed));
                }
            }
            uiHandler.postDelayed(this, 1000);
        }
    };

    private final BroadcastReceiver btReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String action = intent.getAction();
            if (action == null) return;

            if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)
                    || BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)
                    || BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) {
                updateBtStatusViews();
                if (activeTab == TAB_BLUETOOTH) refreshBluetoothTab();
            } else if ("com.nwd.action.ACTION_BT_INCOMING".equals(action)) {
                String num = intent.getStringExtra("number");
                if (TextUtils.isEmpty(num)) num = intent.getStringExtra("phone_number");
                if (!TextUtils.isEmpty(num)) {
                    showIncomingCallOverlay(num);
                }
            } else if ("com.nwd.action.ACTION_BT_HANGUP_IND".equals(action)) {
                if (inCallActive) finishCurrentCall(false);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScreenOrientationHelper.applyToActivity(this);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyImmersiveUi();

        store = new FoneStore(this);
        btHelper = new BluetoothPhoneHelper(this);
        updateManager = new UpdateManager(this);
        initVoiceTts();

        buildRootLayout();
        requestNeededPermissions();
        registerBtReceivers();
        handleDialIntent(getIntent());
        switchTab(TAB_DIALER);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleDialIntent(intent);
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        buildRootLayout();
        switchTab(activeTab);
    }

    @Override
    protected void onResume() {
        super.onResume();
        ScreenOrientationHelper.applyToActivity(this);
        applyImmersiveUi();
        updateBtStatusViews();
        updateMissedTabBadge();
        refreshActiveTab();
        maybeAutoSyncPbapOnStartup();
    }

    private void maybeAutoSyncPbapOnStartup() {
        if (autoPbapTriedThisSession || isSyncingPbap) return;
        BluetoothPhoneHelper.BtDeviceInfo conn = btHelper.getConnectedPhone();
        if (conn != null && store.loadAllContacts().isEmpty()) {
            autoPbapTriedThisSession = true;
            triggerPhonebookSyncAndRefresh(true);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        uiHandler.removeCallbacks(callTimerTick);
        destroyActiveSpeechRecognizer();
        try {
            if (voiceTts != null) {
                voiceTts.stop();
                voiceTts.shutdown();
                voiceTts = null;
            }
        } catch (Throwable ignored) {}
        try { unregisterReceiver(btReceiver); } catch (Exception ignored) {}
        if (btHelper != null) btHelper.release();
    }

    private void applyImmersiveUi() {
        try {
            View decor = getWindow().getDecorView();
            decor.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        } catch (Exception ignored) {}
    }

    private void registerBtReceivers() {
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
            f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
            f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
            f.addAction("com.nwd.action.ACTION_BT_INCOMING");
            f.addAction("com.nwd.action.ACTION_BT_HANGUP_IND");
            registerReceiver(btReceiver, f);
        } catch (Exception ignored) {}
    }

    private void requestNeededPermissions() {
        if (Build.VERSION.SDK_INT < 23) return;
        String[] wanted = new String[]{
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.READ_CALL_LOG,
                Manifest.permission.CALL_PHONE,
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
        };
        List<String> missing = new ArrayList<String>();
        for (String p : wanted) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                missing.add(p);
            }
        }
        if (!missing.isEmpty()) {
            requestPermissions(missing.toArray(new String[0]), REQ_PERMS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMS) {
            updateMissedTabBadge();
            refreshActiveTab();
        } else if (requestCode == REQ_MIC_FOR_VOICE) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startVoiceDial();
            } else {
                Toast.makeText(this, "Permita o acesso ao Microfone para usar a discagem por voz!", Toast.LENGTH_LONG).show();
            }
        }
    }

    private void handleDialIntent(Intent intent) {
        if (intent == null) return;
        // Handle voice auto-dial launched from REGISCAR Launcher Voice Command
        if (intent != null) {
            String autoQuery = intent.getStringExtra("extra_voice_auto_dial");
            if (!TextUtils.isEmpty(autoQuery)) {
                final String q = autoQuery.trim();
                uiHandler.postDelayed(new Runnable() {
                    @Override public void run() { executeVoiceAutoDialFromLauncher(q); }
                }, 350);
                return;
            }
        }
        Uri data = intent != null ? intent.getData() : null;
        if (data != null && "tel".equalsIgnoreCase(data.getScheme())) {
            String raw = data.getSchemeSpecificPart();
            if (!TextUtils.isEmpty(raw)) {
                dialedBuffer.setLength(0);
                dialedBuffer.append(raw.replaceAll("[^0-9+*#]", ""));
                switchTab(TAB_DIALER);
                updateDialerDisplay();
            }
        }
    }

    // =========================================================================
    // SWC STEERING WHEEL CONTROLS
    // =========================================================================
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_CALL || keyCode == KeyEvent.KEYCODE_HEADSETHOOK) {
            if (inCallActive && inCallIncoming) {
                acceptIncomingCall();
            } else if (inCallActive) {
                finishCurrentCall(true);
            } else {
                triggerDialOrRedial();
            }
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_ENDCALL) {
            if (inCallActive) {
                finishCurrentCall(true);
                return true;
            }
        }
        if (keyCode == KeyEvent.KEYCODE_VOLUME_MUTE || keyCode == KeyEvent.KEYCODE_MUTE) {
            if (inCallActive) {
                toggleInCallMute();
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    // =========================================================================
    // ROOT LAYOUT & TOP BAR
    // =========================================================================
    private void buildRootLayout() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG_MAIN);

        LinearLayout mainCol = new LinearLayout(this);
        mainCol.setOrientation(LinearLayout.VERTICAL);
        mainCol.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mainCol.addView(buildTopBar());

        contentHost = new FrameLayout(this);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        contentHost.setLayoutParams(clp);
        mainCol.addView(contentHost);

        root.addView(mainCol);

        inCallOverlay = buildInCallOverlay();
        inCallOverlay.setVisibility(View.GONE);
        root.addView(inCallOverlay);

        setContentView(root);
    }

    private View buildTopBar() {
        boolean isPort = ScreenOrientationHelper.isPortrait(this);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(BG_TOPBAR);
        wrap.setPadding(dp(12), dp(8), dp(12), dp(8));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));

        // Brand
        TextView brand = new TextView(this);
        brand.setText("REGISCAR FONE");
        brand.setTextColor(ACCENT);
        brand.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        brand.setTypeface(Typeface.DEFAULT_BOLD);
        brand.setPadding(dp(4), 0, dp(12), 0);
        bar.addView(brand);

        LinearLayout tabsHolder = isPort ? new LinearLayout(this) : bar;
        if (isPort) {
            tabsHolder.setOrientation(LinearLayout.HORIZONTAL);
            tabsHolder.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams thp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
            thp.topMargin = dp(8);
            tabsHolder.setLayoutParams(thp);
        }

        // DRIVE-SAFE 3.0 Primary Tabs (3 giant 52dp tabs; Bluetooth/Sync/VCF/OTA grouped cleanly in ☰ Mais!)
        String[] labels = isPort
                ? new String[]{"Teclado", "Contatos", "Chamadas"}
                : new String[]{"Teclado & Favoritos", "Contatos", "Chamadas"};
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            TextView t = new TextView(this);
            t.setText(labels[i]);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, isPort ? 15 : 16);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(isPort ? 10 : 20), dp(10), dp(isPort ? 10 : 20), dp(10));
            LinearLayout.LayoutParams lp = isPort
                    ? new LinearLayout.LayoutParams(0, dp(52), 1f)
                    : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(52));
            if (i < labels.length - 1 || !isPort) lp.rightMargin = dp(10);
            t.setLayoutParams(lp);
            t.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { switchTab(idx); }
            });
            tabButtons[i] = t;
            tabsHolder.addView(t);
        }

        // Spacer
        View sp = new View(this);
        sp.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        bar.addView(sp);

        // BT Status Pill (tapping opens Bluetooth screen)
        btStatusPill = new TextView(this);
        btStatusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btStatusPill.setTypeface(Typeface.DEFAULT_BOLD);
        btStatusPill.setGravity(Gravity.CENTER);
        btStatusPill.setPadding(dp(12), dp(8), dp(12), dp(8));
        btStatusPill.setSingleLine(true);
        btStatusPill.setEllipsize(TextUtils.TruncateAt.END);
        btStatusPill.setMaxWidth(dp(isPort ? 155 : 220));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(50));
        bp.rightMargin = dp(10);
        btStatusPill.setLayoutParams(bp);
        btStatusPill.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { switchTab(TAB_BLUETOOTH); }
        });
        bar.addView(btStatusPill);

        // DRIVE-SAFE 3.0 Grouped Menu Button (☰ Mais: Bluetooth / Sincronizar Agenda / Importar VCF / Atualizar)
        btnMoreTop = makePillButton("☰ Mais", Color.parseColor("#132D42"), ACCENT, ACCENT, 15);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(50));
        mlp.rightMargin = dp(10);
        btnMoreTop.setLayoutParams(mlp);
        btnMoreTop.setPadding(dp(16), 0, dp(16), 0);
        btnMoreTop.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showMoreMenuDialog(); }
        });
        bar.addView(btnMoreTop);

        // Standardized Home button with crisp vector house icon
        TextView btnHome = new TextView(this);
        HomeButtonHelper.styleHomeButton(this, btnHome, "Home");
        btnHome.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(50)));
        btnHome.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { goHome(); }
        });
        bar.addView(btnHome);

        wrap.addView(bar);
        if (isPort) wrap.addView(tabsHolder);
        updateBtStatusViews();
        return wrap;
    }

    private void showMoreMenuDialog() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(14), dp(16), dp(14));
        root.setBackgroundColor(BG_CARD);

        TextView title = new TextView(this);
        title.setText("☰ Mais Opções — RegisCar Fone");
        title.setTextColor(ACCENT);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0, 0, 0, dp(12));
        root.addView(title);

        final AlertDialog dlg = new AlertDialog.Builder(this).setView(root).create();

        // 2x2 Drive-Safe XL Action Grid (74dp tall buttons!)
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r1Lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(74));
        r1Lp.bottomMargin = dp(10);
        row1.setLayoutParams(r1Lp);

        TextView bBt = makeMoreTile("📶  Bluetooth\nParear & Status", activeTab == TAB_BLUETOOTH ? Color.parseColor("#113247") : BG_ELEV, ACCENT, ACCENT);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        lp1.rightMargin = dp(10);
        bBt.setLayoutParams(lp1);
        bBt.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dlg.dismiss();
                switchTab(TAB_BLUETOOTH);
            }
        });
        row1.addView(bBt);

        TextView bSync = makeMoreTile("↻  Sincronizar\nAgenda Bluetooth", BG_ELEV, GREEN, BORDER);
        bSync.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        bSync.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dlg.dismiss();
                triggerPhonebookSyncAndRefresh();
            }
        });
        row1.addView(bSync);
        root.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(74));
        r2Lp.bottomMargin = dp(10);
        row2.setLayoutParams(r2Lp);

        TextView bVcf = makeMoreTile("📂  Importar VCF\ncontatos.vcf", BG_ELEV, AMBER, BORDER);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        lp2.rightMargin = dp(10);
        bVcf.setLayoutParams(lp2);
        bVcf.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dlg.dismiss();
                int n = store.importVcfIfPresent();
                if (n > 0) {
                    Toast.makeText(MainActivity.this, n + " contato(s) importado(s) do contatos.vcf!", Toast.LENGTH_LONG).show();
                    refreshActiveTab();
                } else {
                    Toast.makeText(MainActivity.this, "Coloque seu arquivo em /sdcard/RegisCar/fone/contatos.vcf", Toast.LENGTH_LONG).show();
                }
            }
        });
        row2.addView(bVcf);

        TextView bUpd = makeMoreTile("⬆  Atualizar App\nGitHub OTA", BG_ELEV, TEXT_PRI, BORDER);
        bUpd.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        bUpd.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dlg.dismiss();
                checkUpdatesDialog();
            }
        });
        row2.addView(bUpd);
        root.addView(row2);

        // Extra helper button if speech engine is missing on this head unit
        if (!isVoiceRecognitionAvailable()) {
            TextView bVoicePkg = makePillButton("🎤 Instalar Motor de Voz Google (Play Store)", Color.parseColor("#182A3B"), ACCENT, ACCENT, 14);
            LinearLayout.LayoutParams vpLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
            vpLp.bottomMargin = dp(10);
            bVoicePkg.setLayoutParams(vpLp);
            bVoicePkg.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    dlg.dismiss();
                    openPlayStorePackage("com.google.android.tts");
                }
            });
            root.addView(bVoicePkg);
        }

        TextView bClose = makePillButton("Fechar", BG_MAIN, TEXT_SEC, BORDER, 14);
        bClose.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        bClose.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dlg.dismiss(); }
        });
        root.addView(bClose);

        dlg.show();
    }

    private TextView makeMoreTile(String text, int bgColor, int fgColor, int strokeColor) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(fgColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(10), dp(8), dp(10), dp(8));
        tv.setBackground(roundRect(bgColor, strokeColor, dp(14), dp(1)));
        return tv;
    }

    private void switchTab(int tab) {
        activeTab = tab;
        for (int i = 0; i < tabButtons.length; i++) {
            if (tabButtons[i] == null) continue;
            boolean sel = (i == tab);
            tabButtons[i].setBackground(roundRect(
                    sel ? Color.parseColor("#113247") : BG_CARD,
                    sel ? ACCENT : BORDER, dp(12), dp(sel ? 2 : 1)));
            tabButtons[i].setTextColor(sel ? ACCENT : TEXT_SEC);
        }
        if (btnMoreTop != null) {
            boolean inBt = (tab == TAB_BLUETOOTH);
            btnMoreTop.setBackground(roundRect(
                    inBt ? Color.parseColor("#113247") : Color.parseColor("#132D42"),
                    inBt ? GREEN : ACCENT, dp(12), dp(inBt ? 2 : 1)));
            btnMoreTop.setTextColor(inBt ? GREEN : ACCENT);
        }
        updateMissedTabBadge();

        contentHost.removeAllViews();
        if (tab == TAB_DIALER) {
            contentHost.addView(buildDialerTab());
            updateDialerDisplay();
            refreshFavoritesGrid();
        } else if (tab == TAB_CONTACTS) {
            contentHost.addView(buildContactsTab());
            refreshContactsList();
        } else if (tab == TAB_CALLS) {
            contentHost.addView(buildCallsTab());
            refreshCallsList();
        } else {
            contentHost.addView(buildBluetoothTab());
            refreshBluetoothTab();
        }
    }

    private void refreshActiveTab() {
        if (activeTab == TAB_DIALER) {
            updateDialerDisplay();
            refreshFavoritesGrid();
        } else if (activeTab == TAB_CONTACTS) {
            refreshContactsList();
        } else if (activeTab == TAB_CALLS) {
            refreshCallsList();
        } else if (activeTab == TAB_BLUETOOTH) {
            refreshBluetoothTab();
        }
    }

    private void updateMissedTabBadge() {
        if (tabButtons[TAB_CALLS] == null) return;
        int missed = store.countMissedCalls();
        tabButtons[TAB_CALLS].setText(missed > 0 ? ("Chamadas (" + missed + ")") : "Chamadas");
    }

    private void updateBtStatusViews() {
        if (btStatusPill == null) return;
        boolean supported = btHelper.isBluetoothSupported();
        boolean on = btHelper.isBluetoothEnabled();
        BluetoothPhoneHelper.BtDeviceInfo conn = btHelper.getConnectedPhone();

        int bg, stroke, fg;
        String label;
        if (conn != null) {
            bg = Color.parseColor("#0F2F24");
            stroke = GREEN;
            fg = GREEN;
            label = "● " + conn.name;
        } else if (on) {
            bg = Color.parseColor("#2A2210");
            stroke = AMBER;
            fg = AMBER;
            label = "● BT Ligado";
        } else if (!supported) {
            bg = Color.parseColor("#1B2430");
            stroke = BORDER;
            fg = TEXT_SEC;
            label = "● BT Pronto (Sim.)";
        } else {
            bg = Color.parseColor("#2E1519");
            stroke = RED;
            fg = RED;
            label = "● BT Desligado";
        }
        btStatusPill.setBackground(roundRect(bg, stroke, dp(18), dp(1)));
        btStatusPill.setTextColor(fg);
        btStatusPill.setText(label);
    }

    // =========================================================================
    // TAB 0: DIALER & FAVORITES
    // =========================================================================
    private View buildDialerTab() {
        boolean isPort = ScreenOrientationHelper.isPortrait(this);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(isPort ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        row.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- LEFT/TOP: DIALER CARD ----
        LinearLayout leftCard = makeCard(dp(14));
        LinearLayout.LayoutParams llp = isPort
                ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 58f)
                : new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 52f);
        if (isPort) llp.bottomMargin = dp(10);
        else llp.rightMargin = dp(12);
        leftCard.setLayoutParams(llp);

        // Display box
        LinearLayout dispRow = new LinearLayout(this);
        dispRow.setOrientation(LinearLayout.HORIZONTAL);
        dispRow.setGravity(Gravity.CENTER_VERTICAL);
        dispRow.setBackground(roundRect(Color.parseColor("#0B111A"), BORDER, dp(12), dp(1)));
        dispRow.setPadding(dp(16), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(80));
        dlp.bottomMargin = dp(10);
        dispRow.setLayoutParams(dlp);

        LinearLayout dispTextCol = new LinearLayout(this);
        dispTextCol.setOrientation(LinearLayout.VERTICAL);
        dispTextCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        dialNumberView = new TextView(this);
        dialNumberView.setTextColor(TEXT_PRI);
        dialNumberView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        dialNumberView.setTypeface(Typeface.DEFAULT_BOLD);
        dialNumberView.setSingleLine(true);
        dialNumberView.setEllipsize(TextUtils.TruncateAt.START);
        dialNumberView.setHint("Digite o número");
        dialNumberView.setHintTextColor(Color.parseColor("#475B75"));
        dispTextCol.addView(dialNumberView);

        dialMatchView = new TextView(this);
        dialMatchView.setTextColor(ACCENT);
        dialMatchView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        dialMatchView.setSingleLine(true);
        dialMatchView.setEllipsize(TextUtils.TruncateAt.END);
        dispTextCol.addView(dialMatchView);

        dispRow.addView(dispTextCol);

        TextView btnBack = new TextView(this);
        btnBack.setText("⌫");
        btnBack.setTextColor(TEXT_PRI);
        btnBack.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        btnBack.setGravity(Gravity.CENTER);
        btnBack.setBackground(roundRect(BG_ELEV, BORDER, dp(12), dp(1)));
        btnBack.setLayoutParams(new LinearLayout.LayoutParams(dp(74), dp(60)));
        btnBack.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (dialedBuffer.length() > 0) {
                    dialedBuffer.deleteCharAt(dialedBuffer.length() - 1);
                    updateDialerDisplay();
                }
            }
        });
        btnBack.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                dialedBuffer.setLength(0);
                updateDialerDisplay();
                return true;
            }
        });
        dispRow.addView(btnBack);
        leftCard.addView(dispRow);

        // Keypad 4 rows x 3 cols
        String[][] digits = new String[][]{
                {"1", "2", "3"},
                {"4", "5", "6"},
                {"7", "8", "9"},
                {"*", "0", "#"}
        };
        String[][] subs = new String[][]{
                {"", "ABC", "DEF"},
                {"GHI", "JKL", "MNO"},
                {"PQRS", "TUV", "WXYZ"},
                {"", "+", ""}
        };

        LinearLayout keypadBox = new LinearLayout(this);
        keypadBox.setOrientation(LinearLayout.VERTICAL);
        keypadBox.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        for (int r = 0; r < 4; r++) {
            LinearLayout kr = new LinearLayout(this);
            kr.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            if (r < 3) klp.bottomMargin = dp(10);
            kr.setLayoutParams(klp);

            for (int c = 0; c < 3; c++) {
                final String d = digits[r][c];
                final String s = subs[r][c];
                LinearLayout key = new LinearLayout(this);
                key.setOrientation(LinearLayout.VERTICAL);
                key.setGravity(Gravity.CENTER);
                key.setBackground(roundRect(BG_ELEV, BORDER, dp(14), dp(1)));
                LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (c < 2) kp.rightMargin = dp(10);
                key.setLayoutParams(kp);

                TextView td = new TextView(this);
                td.setText(d);
                td.setTextColor(TEXT_PRI);
                td.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
                td.setTypeface(Typeface.DEFAULT_BOLD);
                td.setGravity(Gravity.CENTER);
                key.addView(td);

                if (!s.isEmpty()) {
                    TextView ts = new TextView(this);
                    ts.setText(s);
                    ts.setTextColor(TEXT_SEC);
                    ts.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                    ts.setGravity(Gravity.CENTER);
                    key.addView(ts);
                }

                key.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (dialedBuffer.length() < 20) {
                            dialedBuffer.append(d);
                            btHelper.playKeyTone(d.charAt(0));
                            updateDialerDisplay();
                        }
                    }
                });
                if ("0".equals(d)) {
                    key.setOnLongClickListener(new View.OnLongClickListener() {
                        @Override public boolean onLongClick(View v) {
                            if (dialedBuffer.length() < 20) {
                                dialedBuffer.append("+");
                                btHelper.playKeyTone('0');
                                updateDialerDisplay();
                            }
                            return true;
                        }
                    });
                }
                kr.addView(key);
            }
            keypadBox.addView(kr);
        }
        leftCard.addView(keypadBox);

        // DRIVE-SAFE 2.0 Action row: GIANT 66dp Ligar + Voz + Salvar + Limpar (10dp dead-zone gaps!)
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(66));
        alp.topMargin = dp(12);
        actions.setLayoutParams(alp);

        TextView btnCall = new TextView(this);
        btnCall.setText("📞 LIGAR");
        btnCall.setTextColor(GREEN_DARK);
        btnCall.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        btnCall.setTypeface(Typeface.DEFAULT_BOLD);
        btnCall.setGravity(Gravity.CENTER);
        btnCall.setBackground(roundRect(GREEN, GREEN, dp(14), 0));
        LinearLayout.LayoutParams clp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 2.0f);
        clp2.rightMargin = dp(10);
        btnCall.setLayoutParams(clp2);
        btnCall.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { triggerDialOrRedial(); }
        });
        actions.addView(btnCall);

        TextView btnVoice = makePillButton("🎤 VOZ", Color.parseColor("#12263A"), ACCENT, ACCENT, 15);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.15f);
        vlp.rightMargin = dp(10);
        btnVoice.setLayoutParams(vlp);
        btnVoice.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startVoiceDial(); }
        });
        actions.addView(btnVoice);

        TextView btnSave = makePillButton("+ Salvar", Color.parseColor("#172738"), ACCENT, BORDER, 14);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.0f);
        slp.rightMargin = dp(10);
        btnSave.setLayoutParams(slp);
        btnSave.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showContactEditorDialog(null, dialedBuffer.toString(), true);
            }
        });
        actions.addView(btnSave);

        TextView btnClear = makePillButton("Limpar", BG_ELEV, TEXT_SEC, BORDER, 14);
        btnClear.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.85f));
        btnClear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialedBuffer.setLength(0);
                updateDialerDisplay();
            }
        });
        actions.addView(btnClear);

        leftCard.addView(actions);
        row.addView(leftCard);

        // ---- RIGHT/BOTTOM: FAVORITES QUICK DIAL CARD ----
        LinearLayout rightCard = makeCard(dp(14));
        rightCard.setLayoutParams(isPort
                ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 42f)
                : new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 48f));

        LinearLayout favHdr = new LinearLayout(this);
        favHdr.setOrientation(LinearLayout.HORIZONTAL);
        favHdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams fhlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fhlp.bottomMargin = dp(10);
        favHdr.setLayoutParams(fhlp);

        TextView favTitle = new TextView(this);
        favTitle.setText("★ Contatos Favoritos");
        favTitle.setTextColor(AMBER);
        favTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        favTitle.setTypeface(Typeface.DEFAULT_BOLD);
        favTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        favHdr.addView(favTitle);

        TextView btnAddFav = makePillButton("+ Novo Favorito", Color.parseColor("#2A2210"), AMBER, AMBER, 12);
        LinearLayout.LayoutParams aflp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34));
        aflp.rightMargin = dp(6);
        btnAddFav.setLayoutParams(aflp);
        btnAddFav.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showContactEditorDialog(null, "", true); }
        });
        favHdr.addView(btnAddFav);

        TextView btnSyncFav = makePillButton("↻ Sinc.", BG_ELEV, TEXT_PRI, BORDER, 12);
        btnSyncFav.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)));
        btnSyncFav.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { triggerPhonebookSyncAndRefresh(); }
        });
        favHdr.addView(btnSyncFav);

        rightCard.addView(favHdr);

        ScrollView favScroll = new ScrollView(this);
        favScroll.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        favoritesGridContainer = new LinearLayout(this);
        favoritesGridContainer.setOrientation(LinearLayout.VERTICAL);
        favScroll.addView(favoritesGridContainer);
        rightCard.addView(favScroll);

        // Quick 1-Tap Emergency & Towing / Insurance Strip (Brasil 190/192/193/191 + Custom Guincho!)
        LinearLayout emgBox = new LinearLayout(this);
        emgBox.setOrientation(LinearLayout.VERTICAL);
        emgBox.setPadding(dp(8), dp(8), dp(8), dp(6));
        emgBox.setBackground(roundRect(Color.parseColor("#1C1216"), Color.parseColor("#4D232A"), dp(12), dp(1)));
        LinearLayout.LayoutParams eblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        eblp.topMargin = dp(8);
        emgBox.setLayoutParams(eblp);

        TextView emgLbl = new TextView(this);
        emgLbl.setText("🚨 EMERGÊNCIA & GUINCHO (1 TOQUE • SEGURE GUINCHO P/ EDITAR)");
        emgLbl.setTextColor(Color.parseColor("#FF8A80"));
        emgLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        emgLbl.setTypeface(Typeface.DEFAULT_BOLD);
        emgLbl.setPadding(0, 0, 0, dp(6));
        emgBox.addView(emgLbl);

        LinearLayout emgRow = new LinearLayout(this);
        emgRow.setOrientation(LinearLayout.HORIZONTAL);
        emgRow.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38)));

        final String[][] emgBtns = new String[][]{
                {"190 Polícia", "190"},
                {"192 SAMU", "192"},
                {"193 Bomb.", "193"},
                {"191 PRF", "191"}
        };
        for (int i = 0; i < emgBtns.length; i++) {
            final String lbl = emgBtns[i][0];
            final String num = emgBtns[i][1];
            TextView b = makePillButton(lbl, Color.parseColor("#2B1419"), Color.parseColor("#FF8A80"), Color.parseColor("#5C252E"), 11);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            if (i > 0) blp.leftMargin = dp(5);
            b.setLayoutParams(blp);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { confirmAndDialEmergency(lbl, num); }
            });
            emgRow.addView(b);
        }

        final String insPhone = store.getInsurancePhone();
        final String insLabel = store.getInsuranceLabel();
        TextView bGuincho = makePillButton(
                TextUtils.isEmpty(insPhone) ? "🛻 + Guincho" : ("🛻 " + insLabel),
                Color.parseColor("#2A2210"), AMBER, AMBER, 11);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.3f);
        glp.leftMargin = dp(5);
        bGuincho.setLayoutParams(glp);
        bGuincho.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String p = store.getInsurancePhone();
                if (TextUtils.isEmpty(p)) {
                    openInsuranceEditorDialog();
                } else {
                    confirmAndDialEmergency(store.getInsuranceLabel(), p);
                }
            }
        });
        bGuincho.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                openInsuranceEditorDialog();
                return true;
            }
        });
        emgRow.addView(bGuincho);
        emgBox.addView(emgRow);
        rightCard.addView(emgBox);

        row.addView(rightCard);
        return row;
    }

    private void confirmAndDialEmergency(final String title, final String phone) {
        new AlertDialog.Builder(this)
                .setTitle("🚨 Discar para " + title + "?")
                .setMessage("Número: " + phone + "\nConfirmar ligação via Bluetooth agora?")
                .setPositiveButton("Ligar Agora", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        startOutgoingCall(title, phone);
                    }
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void openInsuranceEditorDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(12), dp(18), dp(8));
        box.setBackgroundColor(BG_CARD);

        final EditText etLbl = new EditText(this);
        etLbl.setHint("Nome (ex: Porto Seguro, Guincho 24h)");
        etLbl.setText(store.getInsuranceLabel());
        etLbl.setTextColor(TEXT_PRI);
        etLbl.setHintTextColor(TEXT_SEC);
        box.addView(etLbl);

        final EditText etNum = new EditText(this);
        etNum.setHint("Telefone (ex: 08007270800)");
        etNum.setText(store.getInsurancePhone());
        etNum.setInputType(InputType.TYPE_CLASS_PHONE);
        etNum.setTextColor(TEXT_PRI);
        etNum.setHintTextColor(TEXT_SEC);
        box.addView(etNum);

        new AlertDialog.Builder(this)
                .setTitle("🛻 Configurar Seguro / Guincho 24h")
                .setView(box)
                .setPositiveButton("Salvar", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        store.saveInsuranceContact(etLbl.getText().toString(), etNum.getText().toString());
                        Toast.makeText(MainActivity.this, "Contato de Seguro/Guincho salvo!", Toast.LENGTH_SHORT).show();
                        switchTab(TAB_DIALER);
                    }
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private android.content.ComponentName findInstalledRecognitionService() {
        try {
            Intent svcIntent = new Intent(android.speech.RecognitionService.SERVICE_INTERFACE);
            List<android.content.pm.ResolveInfo> services = getPackageManager().queryIntentServices(svcIntent, 0);
            if (services != null && !services.isEmpty()) {
                // Prefer Google TTS / Speech Services (com.google.android.tts) or Google App
                android.content.ComponentName fallback = null;
                for (android.content.pm.ResolveInfo ri : services) {
                    if (ri.serviceInfo == null) continue;
                    String pkg = ri.serviceInfo.packageName;
                    android.content.ComponentName cn = new android.content.ComponentName(pkg, ri.serviceInfo.name);
                    if ("com.google.android.tts".equals(pkg) || "com.google.android.as".equals(pkg)) {
                        return cn;
                    }
                    if (fallback == null) fallback = cn;
                }
                return fallback;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private boolean isVoiceActivityAvailable() {
        try {
            Intent i = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            return i.resolveActivity(getPackageManager()) != null;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean isVoiceRecognitionAvailable() {
        return android.speech.SpeechRecognizer.isRecognitionAvailable(this)
                || findInstalledRecognitionService() != null
                || isVoiceActivityAvailable();
    }

    private void suspendAllMediaAudioForVoice(boolean muteMusicStream) {
        try {
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                if (!voiceAudioSuspended) {
                    am.requestAudioFocus(null, android.media.AudioManager.STREAM_MUSIC,
                            android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE);
                    // Pause Spotify / YouTube Music / MP3 / Radio FM
                    Intent nwdMute = new Intent("com.nwd.action.ACTION_SET_MUTE");
                    nwdMute.putExtra("extra_mute", true);
                    sendBroadcast(nwdMute);
                    Intent radMute = new Intent("com.regiscar.radio.ACTION_SET_MUTE");
                    radMute.putExtra("extra_mute", true);
                    sendBroadcast(radMute);
                    voiceAudioSuspended = true;
                }
                if (muteMusicStream && !voiceStreamMuted) {
                    if (Build.VERSION.SDK_INT >= 23) {
                        am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_MUTE, 0);
                    } else {
                        am.setStreamMute(android.media.AudioManager.STREAM_MUSIC, true);
                    }
                    voiceStreamMuted = true;
                } else if (!muteMusicStream && voiceStreamMuted) {
                    if (Build.VERSION.SDK_INT >= 23) {
                        am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_UNMUTE, 0);
                    } else {
                        am.setStreamMute(android.media.AudioManager.STREAM_MUSIC, false);
                    }
                    voiceStreamMuted = false;
                }
            }
        } catch (Throwable ignored) {}
    }

    private void restoreAllMediaAudioAfterVoice(boolean keepRadioMuted) {
        try {
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                if (voiceStreamMuted) {
                    if (Build.VERSION.SDK_INT >= 23) {
                        am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_UNMUTE, 0);
                    } else {
                        am.setStreamMute(android.media.AudioManager.STREAM_MUSIC, false);
                    }
                    voiceStreamMuted = false;
                }
                if (voiceAudioSuspended) {
                    am.abandonAudioFocus(null);
                    if (!keepRadioMuted) {
                        Intent nwdUnmute = new Intent("com.nwd.action.ACTION_SET_MUTE");
                        nwdUnmute.putExtra("extra_mute", false);
                        sendBroadcast(nwdUnmute);
                        Intent radUnmute = new Intent("com.regiscar.radio.ACTION_SET_MUTE");
                        radUnmute.putExtra("extra_mute", false);
                        sendBroadcast(radUnmute);
                    }
                    voiceAudioSuspended = false;
                }
            }
        } catch (Throwable ignored) {}
    }

    private void executeVoiceAutoDialFromLauncher(String query) {
        String digits = query.replaceAll("[^0-9]", "");
        if (digits.length() >= 3 && digits.length() >= query.replace(" ", "").length() - 2) {
            dialedBuffer.setLength(0);
            dialedBuffer.append(digits);
            updateDialerDisplay();
            startOutgoingCall("", digits);
            return;
        }
        String low = query.toLowerCase(new Locale("pt", "BR"));
        for (FoneStore.ContactItem c : store.loadAllContacts()) {
            if (c.name != null && c.name.toLowerCase(new Locale("pt", "BR")).contains(low)) {
                startOutgoingCall(c.name, c.phone);
                return;
            }
        }
        Toast.makeText(this, "Contato \"" + query + "\" não encontrado na agenda.", Toast.LENGTH_LONG).show();
    }

    private void destroyActiveSpeechRecognizer() {
        destroyActiveSpeechRecognizer(true);
    }

    private void destroyActiveSpeechRecognizer(boolean restoreAudio) {
        try {
            if (activeSpeechRecognizer != null) {
                activeSpeechRecognizer.cancel();
                activeSpeechRecognizer.destroy();
                activeSpeechRecognizer = null;
            }
        } catch (Throwable ignored) {}
        try {
            if (activeVoiceDialog != null && activeVoiceDialog.isShowing()) {
                activeVoiceDialog.dismiss();
            }
            activeVoiceDialog = null;
        } catch (Throwable ignored) {}
        if (restoreAudio) {
            restoreAllMediaAudioAfterVoice(inCallActive);
        }
    }

    private void startVoiceDial() {
        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC_FOR_VOICE);
            return;
        }

        // Layer 1: Native SpeechRecognizer bound directly to com.google.android.tts / RecognitionService!
        // Works on Android 10 head units where "Reconhecimento e síntese de fala" is installed WITHOUT the full Google App!
        android.content.ComponentName svcComp = findInstalledRecognitionService();
        if (svcComp != null || android.speech.SpeechRecognizer.isRecognitionAvailable(this)) {
            startBuiltInSpeechRecognizerDialog(svcComp);
            return;
        }

        // Layer 2: External RecognizerIntent Activity fallback (full Google App)
        if (isVoiceActivityAvailable()) {
            try {
                Intent i = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                i.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                i.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "pt-BR");
                i.putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT,
                        "Diga o nome do contato ou número (ex: \"Ligar para Maria\")");
                startActivityForResult(i, REQ_VOICE_DIAL);
                return;
            } catch (Exception ignored) {}
        }

        // Layer 3: Neither engine installed -> open Play Store shortcut
        showInstallVoiceEngineDialog();
    }

    private void startBuiltInSpeechRecognizerDialog(final android.content.ComponentName svcComp) {
        destroyActiveSpeechRecognizer(false);
        // Interrupt ALL head-unit audio (Radio FM, Spotify, YT Music, MP3) before listening!
        suspendAllMediaAudioForVoice(true);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(22), dp(18), dp(22), dp(18));
        box.setBackgroundColor(BG_CARD);

        final TextView tvMic = new TextView(this);
        tvMic.setText("🎤");
        tvMic.setTextSize(TypedValue.COMPLEX_UNIT_SP, 44);
        tvMic.setGravity(Gravity.CENTER);
        box.addView(tvMic);

        final TextView tvStatus = new TextView(this);
        tvStatus.setText("Ouvindo... Diga o nome do contato ou número");
        tvStatus.setTextColor(ACCENT);
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tvStatus.setTypeface(Typeface.DEFAULT_BOLD);
        tvStatus.setGravity(Gravity.CENTER);
        tvStatus.setPadding(0, dp(8), 0, dp(4));
        box.addView(tvStatus);

        final TextView tvPartial = new TextView(this);
        tvPartial.setText("Ex: \"Ligar para Casa\" ou \"62 99605 0321\"");
        tvPartial.setTextColor(TEXT_SEC);
        tvPartial.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvPartial.setGravity(Gravity.CENTER);
        tvPartial.setPadding(0, dp(4), 0, dp(12));
        box.addView(tvPartial);

        final android.widget.ProgressBar pbRms = new android.widget.ProgressBar(
                this, null, android.R.attr.progressBarStyleHorizontal);
        pbRms.setMax(100);
        pbRms.setProgress(15);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(14));
        rlp.bottomMargin = dp(16);
        pbRms.setLayoutParams(rlp);
        box.addView(pbRms);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));

        final TextView btnRetry = makePillButton("↻ Ouvir Novamente", Color.parseColor("#12263A"), ACCENT, ACCENT, 14);
        LinearLayout.LayoutParams rtp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        rtp.rightMargin = dp(8);
        btnRetry.setLayoutParams(rtp);
        btnRetry.setVisibility(View.GONE);
        btnRow.addView(btnRetry);

        TextView btnCancel = makePillButton("Cancelar", BG_ELEV, TEXT_PRI, BORDER, 14);
        btnCancel.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        btnCancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { destroyActiveSpeechRecognizer(); }
        });
        btnRow.addView(btnCancel);
        box.addView(btnRow);

        activeVoiceDialog = new AlertDialog.Builder(this)
                .setView(box)
                .setCancelable(true)
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override public void onCancel(DialogInterface d) { destroyActiveSpeechRecognizer(); }
                })
                .create();
        activeVoiceDialog.show();

        try {
            activeSpeechRecognizer = (svcComp != null)
                    ? android.speech.SpeechRecognizer.createSpeechRecognizer(this, svcComp)
                    : android.speech.SpeechRecognizer.createSpeechRecognizer(this);
        } catch (Throwable t) {
            try {
                activeSpeechRecognizer = android.speech.SpeechRecognizer.createSpeechRecognizer(this);
            } catch (Throwable t2) {
                destroyActiveSpeechRecognizer();
                showInstallVoiceEngineDialog();
                return;
            }
        }

        final Intent recIntent = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        recIntent.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        recIntent.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "pt-BR");
        recIntent.putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        recIntent.putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 3);
        recIntent.putExtra(android.speech.RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());

        activeSpeechRecognizer.setRecognitionListener(new android.speech.RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle params) {
                tvStatus.setText("🎤 Pode falar agora!");
                tvStatus.setTextColor(GREEN);
            }
            @Override public void onBeginningOfSpeech() {
                tvStatus.setText("🎤 Captando sua voz...");
            }
            @Override public void onRmsChanged(float rmsdB) {
                int pct = Math.max(5, Math.min(100, Math.round((rmsdB + 2f) * 8.5f)));
                pbRms.setProgress(pct);
            }
            @Override public void onBufferReceived(byte[] buffer) {}
            @Override public void onEndOfSpeech() {
                tvStatus.setText("⏳ Processando...");
                tvStatus.setTextColor(AMBER);
            }
            @Override public void onError(int error) {
                String msg;
                switch (error) {
                    case android.speech.SpeechRecognizer.ERROR_AUDIO:
                        msg = "Erro ao capturar áudio do microfone da central."; break;
                    case android.speech.SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                        msg = "Permissão de Microfone negada."; break;
                    case android.speech.SpeechRecognizer.ERROR_NETWORK:
                    case android.speech.SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                        msg = "Sem conexão de internet (baixe o idioma Português offline no app Voz do Google)."; break;
                    case android.speech.SpeechRecognizer.ERROR_NO_MATCH:
                        msg = "Não consegui entender. Fale mais perto do microfone."; break;
                    case android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                        msg = "Nenhuma voz detectada. Tente falar novamente."; break;
                    case android.speech.SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                        msg = "Microfone ocupado. Aguarde 1 segundo e tente de novo."; break;
                    default:
                        msg = "Serviço de voz indisponível (código " + error + ")."; break;
                }
                tvStatus.setText("⚠ " + msg);
                tvStatus.setTextColor(AMBER);
                pbRms.setProgress(0);
                btnRetry.setVisibility(View.VISIBLE);
            }
            @Override public void onResults(Bundle results) {
                ArrayList<String> matches = results != null
                        ? results.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION) : null;
                destroyActiveSpeechRecognizer(false);
                if (matches != null && !matches.isEmpty()) {
                    handleSpokenVoiceQuery(matches.get(0));
                } else {
                    restoreAllMediaAudioAfterVoice(false);
                    Toast.makeText(MainActivity.this, "Nenhuma palavra reconhecida.", Toast.LENGTH_SHORT).show();
                }
            }
            @Override public void onPartialResults(Bundle partialResults) {
                ArrayList<String> parts = partialResults != null
                        ? partialResults.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION) : null;
                if (parts != null && !parts.isEmpty() && !TextUtils.isEmpty(parts.get(0))) {
                    tvPartial.setText("\"" + parts.get(0) + "\"");
                    tvPartial.setTextColor(TEXT_PRI);
                }
            }
            @Override public void onEvent(int eventType, Bundle params) {}
        });

        btnRetry.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                btnRetry.setVisibility(View.GONE);
                tvStatus.setText("Ouvindo... Diga o nome do contato ou número");
                tvStatus.setTextColor(ACCENT);
                try {
                    if (activeSpeechRecognizer != null) activeSpeechRecognizer.startListening(recIntent);
                } catch (Throwable ignored) {}
            }
        });

        try {
            activeSpeechRecognizer.startListening(recIntent);
        } catch (Throwable e) {
            destroyActiveSpeechRecognizer();
            showInstallVoiceEngineDialog();
        }
    }

    private void showInstallVoiceEngineDialog() {
        new AlertDialog.Builder(this)
                .setTitle("🎤 Motor de Voz não instalado")
                .setMessage("Esta central Android ainda não possui um serviço de reconhecimento de voz ativo.\n\n"
                        + "Toque abaixo para instalar na Play Store \"Reconhecimento e síntese de fala\" (Google) ou o \"App Google\".")
                .setPositiveButton("▶ Play Store (Voz Google)", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        openPlayStorePackage("com.google.android.tts");
                    }
                })
                .setNeutralButton("App Google", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        openPlayStorePackage("com.google.android.googlequicksearchbox");
                    }
                })
                .setNegativeButton("Fechar", null)
                .show();
    }

    private void openPlayStorePackage(String pkg) {
        try {
            Intent market = new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + pkg));
            market.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(market);
        } catch (Exception e) {
            try {
                Intent web = new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=" + pkg));
                web.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(web);
            } catch (Exception e2) {
                Toast.makeText(this, "Abra a Google Play Store e busque por: Reconhecimento e síntese de fala", Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VOICE_DIAL && resultCode == RESULT_OK && data != null) {
            ArrayList<String> matches = data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS);
            if (matches != null && !matches.isEmpty()) {
                handleSpokenVoiceQuery(matches.get(0));
            }
        }
    }

    private void initVoiceTts() {
        try {
            voiceTts = new android.speech.tts.TextToSpeech(getApplicationContext(), new android.speech.tts.TextToSpeech.OnInitListener() {
                @Override public void onInit(int status) {
                    if (status == android.speech.tts.TextToSpeech.SUCCESS && voiceTts != null) {
                        try {
                            voiceTts.setLanguage(new Locale("pt", "BR"));
                            voiceTts.setSpeechRate(1.02f);
                            voiceTtsReady = true;
                        } catch (Throwable ignored) {}
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private void speakTts(final String phrase, final Runnable onDone) {
        // Unmute STREAM_MUSIC briefly so the user hears the TTS prompt clearly (while Radio/Spotify remain paused!)
        suspendAllMediaAudioForVoice(false);
        if (voiceTts != null && voiceTtsReady && !TextUtils.isEmpty(phrase)) {
            final String uid = "rf_" + System.currentTimeMillis();
            final boolean[] fired = new boolean[]{false};
            final Runnable safeDone = new Runnable() {
                @Override public void run() {
                    if (!fired[0]) {
                        fired[0] = true;
                        if (onDone != null) uiHandler.post(onDone);
                    }
                }
            };
            try {
                voiceTts.setOnUtteranceProgressListener(new android.speech.tts.UtteranceProgressListener() {
                    @Override public void onStart(String utteranceId) {}
                    @Override public void onDone(String utteranceId) {
                        if (uid.equals(utteranceId)) safeDone.run();
                    }
                    @Override public void onError(String utteranceId) {
                        if (uid.equals(utteranceId)) safeDone.run();
                    }
                });
                Bundle params = new Bundle();
                params.putInt(android.speech.tts.TextToSpeech.Engine.KEY_PARAM_STREAM, android.media.AudioManager.STREAM_MUSIC);
                voiceTts.speak(phrase, android.speech.tts.TextToSpeech.QUEUE_FLUSH, params, uid);
                // Safety fallback timer in case TTS engine never fires onDone
                uiHandler.postDelayed(safeDone, Math.max(2400L, phrase.length() * 85L));
                return;
            } catch (Throwable ignored) {}
        }
        if (onDone != null) uiHandler.postDelayed(onDone, 350L);
    }

    private static String formatPhoneForTts(String phone) {
        if (TextUtils.isEmpty(phone)) return "";
        String d = phone.replaceAll("[^0-9]", "");
        if (d.length() <= 4) {
            // Read short codes like 153 / 190 clearly digit-by-digit ("1 5 3")
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < d.length(); i++) {
                if (i > 0) sb.append(" ");
                sb.append(d.charAt(i));
            }
            return sb.toString();
        }
        return FoneStore.formatPhoneBr(d);
    }

    private void confirmAndDialHandsFree(final String displayName, final String phone) {
        destroyActiveSpeechRecognizer(false);

        final boolean isNamedContact = !TextUtils.isEmpty(displayName)
                && !"Discagem por Voz".equals(displayName)
                && !displayName.replaceAll("[^0-9]", "").equals(phone.replaceAll("[^0-9]", ""));
        final String targetLabel = isNamedContact ? displayName : FoneStore.formatPhoneBr(phone);
        final String spokenTarget = isNamedContact ? displayName : formatPhoneForTts(phone);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(22), dp(18), dp(22), dp(18));
        box.setBackgroundColor(BG_CARD);

        TextView tvTitle = new TextView(this);
        tvTitle.setText("🎤 Confirmar Ligação por Voz");
        tvTitle.setTextColor(ACCENT);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(tvTitle);

        TextView tvTarget = new TextView(this);
        tvTarget.setText(isNamedContact ? (displayName + "\n" + FoneStore.formatPhoneBr(phone)) : FoneStore.formatPhoneBr(phone));
        tvTarget.setTextColor(TEXT_PRI);
        tvTarget.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        tvTarget.setTypeface(Typeface.DEFAULT_BOLD);
        tvTarget.setGravity(Gravity.CENTER);
        tvTarget.setPadding(0, dp(10), 0, dp(8));
        box.addView(tvTarget);

        final TextView tvVoiceHint = new TextView(this);
        tvVoiceHint.setText("🔊 Perguntando: \"Deseja ligar para " + targetLabel + "?\"");
        tvVoiceHint.setTextColor(AMBER);
        tvVoiceHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tvVoiceHint.setTypeface(Typeface.DEFAULT_BOLD);
        tvVoiceHint.setGravity(Gravity.CENTER);
        tvVoiceHint.setPadding(0, dp(4), 0, dp(10));
        box.addView(tvVoiceHint);

        final android.widget.ProgressBar pbRms = new android.widget.ProgressBar(
                this, null, android.R.attr.progressBarStyleHorizontal);
        pbRms.setMax(100);
        pbRms.setProgress(10);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(14));
        rlp.bottomMargin = dp(16);
        pbRms.setLayoutParams(rlp);
        box.addView(pbRms);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));

        TextView btnCancel = makePillButton("✕ Cancelar (NÃO)", BG_ELEV, TEXT_PRI, BORDER, 14);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        clp.rightMargin = dp(8);
        btnCancel.setLayoutParams(clp);
        btnRow.addView(btnCancel);

        final TextView btnRetry = makePillButton("🎤 Ouvir", Color.parseColor("#12263A"), ACCENT, ACCENT, 14);
        LinearLayout.LayoutParams rtp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.8f);
        rtp.rightMargin = dp(8);
        btnRetry.setLayoutParams(rtp);
        btnRetry.setVisibility(View.GONE);
        btnRow.addView(btnRetry);

        TextView btnDial = new TextView(this);
        btnDial.setText("📞 LIGAR (SIM)");
        btnDial.setTextColor(GREEN_DARK);
        btnDial.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        btnDial.setTypeface(Typeface.DEFAULT_BOLD);
        btnDial.setGravity(Gravity.CENTER);
        btnDial.setBackground(roundRect(GREEN, GREEN, dp(12), 0));
        btnDial.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.15f));
        btnRow.addView(btnDial);
        box.addView(btnRow);

        final boolean[] resolved = new boolean[]{false};

        activeVoiceDialog = new AlertDialog.Builder(this)
                .setView(box)
                .setCancelable(true)
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override public void onCancel(DialogInterface d) {
                        resolved[0] = true;
                        destroyActiveSpeechRecognizer();
                    }
                })
                .create();
        activeVoiceDialog.show();

        btnCancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                resolved[0] = true;
                try { if (voiceTts != null) voiceTts.stop(); } catch (Throwable ignored) {}
                destroyActiveSpeechRecognizer();
            }
        });
        btnDial.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                resolved[0] = true;
                try { if (voiceTts != null) voiceTts.stop(); } catch (Throwable ignored) {}
                destroyActiveSpeechRecognizer();
                startOutgoingCall(isNamedContact ? displayName : "", phone);
            }
        });

        final Runnable startYesNoListener = new Runnable() {
            @Override public void run() {
                if (resolved[0] || activeVoiceDialog == null || !activeVoiceDialog.isShowing()) return;
                suspendAllMediaAudioForVoice(true);
                btnRetry.setVisibility(View.GONE);
                tvVoiceHint.setText("🎤 Diga \"SIM\" para ligar ou \"NÃO\" para cancelar");
                tvVoiceHint.setTextColor(GREEN);

                android.content.ComponentName svcComp = findInstalledRecognitionService();
                try {
                    if (activeSpeechRecognizer != null) {
                        activeSpeechRecognizer.cancel();
                        activeSpeechRecognizer.destroy();
                        activeSpeechRecognizer = null;
                    }
                    activeSpeechRecognizer = (svcComp != null)
                            ? android.speech.SpeechRecognizer.createSpeechRecognizer(MainActivity.this, svcComp)
                            : android.speech.SpeechRecognizer.createSpeechRecognizer(MainActivity.this);
                } catch (Throwable t) {
                    tvVoiceHint.setText("Toque em LIGAR (SIM) ou Cancelar abaixo");
                    tvVoiceHint.setTextColor(AMBER);
                    return;
                }

                Intent recIntent = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                recIntent.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                recIntent.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "pt-BR");
                recIntent.putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
                recIntent.putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 5);
                recIntent.putExtra(android.speech.RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());

                activeSpeechRecognizer.setRecognitionListener(new android.speech.RecognitionListener() {
                    @Override public void onReadyForSpeech(Bundle params) {
                        tvVoiceHint.setText("🎤 Pode responder: \"SIM\" ou \"NÃO\"...");
                        tvVoiceHint.setTextColor(GREEN);
                    }
                    @Override public void onBeginningOfSpeech() {}
                    @Override public void onRmsChanged(float rmsdB) {
                        int pct = Math.max(5, Math.min(100, Math.round((rmsdB + 2f) * 8.5f)));
                        pbRms.setProgress(pct);
                    }
                    @Override public void onBufferReceived(byte[] buffer) {}
                    @Override public void onEndOfSpeech() {
                        tvVoiceHint.setText("⏳ Conferindo resposta...");
                        tvVoiceHint.setTextColor(AMBER);
                    }
                    @Override public void onError(int error) {
                        if (resolved[0]) return;
                        pbRms.setProgress(0);
                        tvVoiceHint.setText("⚠ Não ouvi sua resposta. Toque em 'Ouvir' ou 'LIGAR'.");
                        tvVoiceHint.setTextColor(AMBER);
                        btnRetry.setVisibility(View.VISIBLE);
                    }
                    @Override public void onPartialResults(Bundle partialResults) {
                        ArrayList<String> parts = partialResults != null
                                ? partialResults.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION) : null;
                        if (parts != null && !parts.isEmpty() && !TextUtils.isEmpty(parts.get(0))) {
                            String p = parts.get(0).toLowerCase(new Locale("pt", "BR"));
                            tvVoiceHint.setText("🎤 Ouvi: \"" + parts.get(0) + "\"");
                            if (isAffirmativeVoice(p) && !resolved[0]) {
                                resolved[0] = true;
                                destroyActiveSpeechRecognizer();
                                speakTts("Ligando.", null);
                                startOutgoingCall(isNamedContact ? displayName : "", phone);
                            } else if (isNegativeVoice(p) && !resolved[0]) {
                                resolved[0] = true;
                                destroyActiveSpeechRecognizer();
                                speakTts("Ligação cancelada.", null);
                            }
                        }
                    }
                    @Override public void onResults(Bundle results) {
                        if (resolved[0]) return;
                        ArrayList<String> matches = results != null
                                ? results.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION) : null;
                        if (matches != null) {
                            for (String m : matches) {
                                if (m == null) continue;
                                String low = m.toLowerCase(new Locale("pt", "BR"));
                                if (isAffirmativeVoice(low)) {
                                    resolved[0] = true;
                                    destroyActiveSpeechRecognizer();
                                    speakTts("Ligando.", null);
                                    startOutgoingCall(isNamedContact ? displayName : "", phone);
                                    return;
                                }
                                if (isNegativeVoice(low)) {
                                    resolved[0] = true;
                                    destroyActiveSpeechRecognizer();
                                    speakTts("Ligação cancelada.", null);
                                    return;
                                }
                            }
                        }
                        pbRms.setProgress(0);
                        tvVoiceHint.setText("⚠ Diga \"SIM\" para ligar ou \"NÃO\" para cancelar.");
                        tvVoiceHint.setTextColor(AMBER);
                        btnRetry.setVisibility(View.VISIBLE);
                    }
                    @Override public void onEvent(int eventType, Bundle params) {}
                });

                try {
                    activeSpeechRecognizer.startListening(recIntent);
                } catch (Throwable e) {
                    btnRetry.setVisibility(View.VISIBLE);
                }
            }
        };

        btnRetry.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startYesNoListener.run(); }
        });

        // Ask out loud via TTS, then automatically open mic for YES/NO hands-free confirmation!
        speakTts("Deseja ligar para " + spokenTarget + "?", startYesNoListener);
    }

    private static boolean isAffirmativeVoice(String text) {
        if (TextUtils.isEmpty(text)) return false;
        String t = " " + text.replaceAll("[^a-zà-ú0-9 ]", " ") + " ";
        return t.contains(" sim ") || t.contains(" ligar ") || t.contains(" liga ")
                || t.contains(" pode ") || t.contains(" confirma") || t.contains(" ok ")
                || t.contains(" claro ") || t.contains(" isso ") || t.contains(" vai ")
                || t.contains(" chama") || t.contains(" disca") || t.contains(" positivo ")
                || t.contains(" bora ") || t.contains(" yes ");
    }

    private static boolean isNegativeVoice(String text) {
        if (TextUtils.isEmpty(text)) return false;
        String t = " " + text.replaceAll("[^a-zà-ú0-9 ]", " ") + " ";
        return t.contains(" não ") || t.contains(" nao ") || t.contains(" cancela")
                || t.contains(" para ") || t.contains(" parar ") || t.contains(" errado ")
                || t.contains(" negativo ") || t.contains(" desliga") || t.contains(" no ");
    }

    private void handleSpokenVoiceQuery(String rawSpoken) {
        if (TextUtils.isEmpty(rawSpoken)) return;
        String spoken = rawSpoken.trim();
        String cleaned = spoken.toLowerCase(new Locale("pt", "BR"))
                .replace("ligar para ", "")
                .replace("ligar pra ", "")
                .replace("chamar ", "")
                .replace("telefonar para ", "")
                .replace("discar para ", "")
                .replace("discar ", "")
                .trim();

        // 1. Check if spoken text is a phone number
        String digitsOnly = cleaned.replaceAll("[^0-9]", "");
        if (digitsOnly.length() >= 3 && digitsOnly.length() >= cleaned.replace(" ", "").length() - 2) {
            dialedBuffer.setLength(0);
            dialedBuffer.append(digitsOnly);
            updateDialerDisplay();
            confirmAndDialHandsFree("Discagem por Voz", digitsOnly);
            return;
        }

        // 2. Search contacts by name
        List<FoneStore.ContactItem> all = store.loadAllContacts();
        List<FoneStore.ContactItem> found = new ArrayList<FoneStore.ContactItem>();
        for (FoneStore.ContactItem c : all) {
            if (c.name != null && c.name.toLowerCase(new Locale("pt", "BR")).contains(cleaned)) {
                found.add(c);
            }
        }
        if (found.size() == 1) {
            FoneStore.ContactItem c = found.get(0);
            confirmAndDialHandsFree(c.name, c.phone);
        } else if (found.size() > 1) {
            final List<FoneStore.ContactItem> picks = found;
            String[] labels = new String[picks.size()];
            for (int k = 0; k < picks.size(); k++) {
                labels[k] = picks.get(k).name + " — " + picks.get(k).phone;
            }
            new AlertDialog.Builder(this)
                    .setTitle("🎤 Escolha o contato para \"" + spoken + "\"")
                    .setItems(labels, new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int which) {
                            FoneStore.ContactItem c = picks.get(which);
                            startOutgoingCall(c.name, c.phone);
                        }
                    })
                    .setNegativeButton("Cancelar", null)
                    .show();
        } else {
            speakTts("Nenhum contato encontrado com o nome " + cleaned + ".", new Runnable() {
                @Override public void run() { restoreAllMediaAudioAfterVoice(false); }
            });
            Toast.makeText(this, "Entendi \"" + spoken + "\", mas nenhum contato com esse nome está salvo na agenda.", Toast.LENGTH_LONG).show();
        }
    }

    private void updateDialerDisplay() {
        if (dialNumberView == null || dialMatchView == null) return;
        String raw = dialedBuffer.toString();
        if (raw.isEmpty()) {
            dialNumberView.setText("");
            List<FoneStore.CallItem> recent = store.loadCallHistory(FoneStore.CALL_ALL);
            if (!recent.isEmpty()) {
                FoneStore.CallItem last = recent.get(0);
                String who = TextUtils.isEmpty(last.name) ? last.phone : (last.name + " (" + last.phone + ")");
                dialMatchView.setText("Toque em LIGAR para rediscar: " + who);
                dialMatchView.setTextColor(TEXT_SEC);
            } else {
                dialMatchView.setText("Toque em um favorito ou digite o número para ligar");
                dialMatchView.setTextColor(TEXT_SEC);
            }
            return;
        }
        dialNumberView.setText(FoneStore.formatPhoneBr(raw));
        FoneStore.ContactItem match = store.findContactByPhone(raw);
        if (match != null) {
            dialMatchView.setText((match.favorite ? "★ " : "✓ ") + match.name + " • " + match.phone);
            dialMatchView.setTextColor(GREEN);
        } else {
            dialMatchView.setText("Novo número • Toque em '+ Salvar' para guardar na agenda");
            dialMatchView.setTextColor(ACCENT);
        }
    }

    private void refreshFavoritesGrid() {
        if (favoritesGridContainer == null) return;
        favoritesGridContainer.removeAllViews();

        List<FoneStore.ContactItem> favs = store.loadFavorites();
        if (favs.isEmpty()) {
            LinearLayout empty = new LinearLayout(this);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(20), dp(40), dp(20), dp(20));

            TextView t1 = new TextView(this);
            t1.setText("Nenhum contato favorito ainda");
            t1.setTextColor(TEXT_PRI);
            t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            t1.setTypeface(Typeface.DEFAULT_BOLD);
            t1.setGravity(Gravity.CENTER);
            empty.addView(t1);

            TextView t2 = new TextView(this);
            t2.setText("Adicione seus contatos mais ligados (Casa, Esposa, Trabalho) para discar com apenas 1 toque enquanto dirige.");
            t2.setTextColor(TEXT_SEC);
            t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            t2.setGravity(Gravity.CENTER);
            t2.setPadding(0, dp(8), 0, dp(18));
            empty.addView(t2);

            TextView btn = makePillButton("+ Adicionar Primeiro Favorito", Color.parseColor("#113247"), ACCENT, ACCENT, 14);
            btn.setPadding(dp(20), dp(12), dp(20), dp(12));
            btn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showContactEditorDialog(null, "", true); }
            });
            empty.addView(btn);

            favoritesGridContainer.addView(empty);
            return;
        }

        // 2-column automotive tiles
        for (int i = 0; i < favs.size(); i += 2) {
            LinearLayout pairRow = new LinearLayout(this);
            pairRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams prp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            prp.bottomMargin = dp(10);
            pairRow.setLayoutParams(prp);

            pairRow.addView(buildFavoriteTile(favs.get(i), true));
            if (i + 1 < favs.size()) {
                pairRow.addView(buildFavoriteTile(favs.get(i + 1), false));
            } else {
                View filler = new View(this);
                filler.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
                pairRow.addView(filler);
            }
            favoritesGridContainer.addView(pairRow);
        }
    }

    private View buildFavoriteTile(final FoneStore.ContactItem c, boolean addRightMargin) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.HORIZONTAL);
        tile.setGravity(Gravity.CENTER_VERTICAL);
        tile.setBackground(roundRect(BG_ELEV, BORDER, dp(12), dp(1)));
        tile.setPadding(dp(12), dp(12), dp(12), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(86), 1f);
        if (addRightMargin) lp.rightMargin = dp(10);
        tile.setLayoutParams(lp);

        tile.addView(makeAvatar(c.name, dp(48), 18));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ilp.leftMargin = dp(10);
        info.setLayoutParams(ilp);

        TextView nm = new TextView(this);
        nm.setText(c.name);
        nm.setTextColor(TEXT_PRI);
        nm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        nm.setTypeface(Typeface.DEFAULT_BOLD);
        nm.setSingleLine(true);
        nm.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(nm);

        TextView ph = new TextView(this);
        ph.setText(c.phone);
        ph.setTextColor(TEXT_SEC);
        ph.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        ph.setSingleLine(true);
        ph.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(ph);

        TextView hint = new TextView(this);
        hint.setText("★ Toque para ligar");
        hint.setTextColor(GREEN);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        info.addView(hint);

        tile.addView(info);

        tile.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startOutgoingCall(c.name, c.phone); }
        });
        tile.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                showContactEditorDialog(c, c.phone, c.favorite);
                return true;
            }
        });
        return tile;
    }

    // =========================================================================
    // TAB 1: CONTACTS
    // =========================================================================
    private View buildContactsTab() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(12), dp(14), dp(12));
        root.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        tlp.bottomMargin = dp(10);
        toolbar.setLayoutParams(tlp);

        EditText search = new EditText(this);
        search.setHint("Pesquisar contato por nome ou telefone...");
        search.setHintTextColor(TEXT_SEC);
        search.setTextColor(TEXT_PRI);
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        search.setSingleLine(true);
        search.setText(contactsSearchQuery);
        search.setBackground(roundRect(BG_CARD, BORDER, dp(10), dp(1)));
        search.setPadding(dp(14), dp(8), dp(14), dp(8));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        slp.rightMargin = dp(10);
        search.setLayoutParams(slp);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                contactsSearchQuery = s == null ? "" : s.toString().trim();
                refreshContactsList();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        toolbar.addView(search);

        final TextView btnFilterFav = makePillButton(
                contactsOnlyFavs ? "★ Só Favoritos" : "Todos os Contatos",
                contactsOnlyFavs ? Color.parseColor("#2A2210") : BG_CARD,
                contactsOnlyFavs ? AMBER : TEXT_PRI,
                contactsOnlyFavs ? AMBER : BORDER, 13);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(46));
        flp.rightMargin = dp(8);
        btnFilterFav.setLayoutParams(flp);
        btnFilterFav.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                contactsOnlyFavs = !contactsOnlyFavs;
                btnFilterFav.setText(contactsOnlyFavs ? "★ Só Favoritos" : "Todos os Contatos");
                btnFilterFav.setBackground(roundRect(
                        contactsOnlyFavs ? Color.parseColor("#2A2210") : BG_CARD,
                        contactsOnlyFavs ? AMBER : BORDER, dp(10), dp(1)));
                btnFilterFav.setTextColor(contactsOnlyFavs ? AMBER : TEXT_PRI);
                refreshContactsList();
            }
        });
        toolbar.addView(btnFilterFav);

        TextView btnNew = makePillButton("+ Novo Contato", Color.parseColor("#0F2F24"), GREEN, GREEN, 13);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(46));
        nlp.rightMargin = dp(8);
        btnNew.setLayoutParams(nlp);
        btnNew.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showContactEditorDialog(null, "", false); }
        });
        toolbar.addView(btnNew);

        TextView btnSync = makePillButton("↻ Sincronizar BT", Color.parseColor("#113247"), ACCENT, ACCENT, 13);
        btnSync.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(46)));
        btnSync.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { triggerPhonebookSyncAndRefresh(); }
        });
        toolbar.addView(btnSync);

        root.addView(toolbar);

        contactsCountLabel = new TextView(this);
        contactsCountLabel.setTextColor(TEXT_SEC);
        contactsCountLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        contactsCountLabel.setPadding(dp(4), 0, 0, dp(6));
        root.addView(contactsCountLabel);

        ScrollView sv = new ScrollView(this);
        sv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        contactsListContainer = new LinearLayout(this);
        contactsListContainer.setOrientation(LinearLayout.VERTICAL);
        sv.addView(contactsListContainer);
        root.addView(sv);

        return root;
    }

    private void refreshContactsList() {
        if (contactsListContainer == null) return;
        contactsListContainer.removeAllViews();

        List<FoneStore.ContactItem> all = store.loadAllContacts();
        List<FoneStore.ContactItem> filtered = new ArrayList<FoneStore.ContactItem>();
        String qLower = contactsSearchQuery.toLowerCase(Locale.ROOT);
        String qDigits = FoneStore.normalizeDigits(contactsSearchQuery);

        for (FoneStore.ContactItem c : all) {
            if (contactsOnlyFavs && !c.favorite) continue;
            if (!qLower.isEmpty()) {
                boolean matchName = c.name.toLowerCase(Locale.ROOT).contains(qLower);
                boolean matchNum = !qDigits.isEmpty() && FoneStore.normalizeDigits(c.phone).contains(qDigits);
                if (!matchName && !matchNum) continue;
            }
            filtered.add(c);
        }

        if (contactsCountLabel != null) {
            contactsCountLabel.setText(filtered.size() + " contato(s) exibido(s) • Agenda sincronizada com Bluetooth + contatos locais");
        }

        if (filtered.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("Nenhum contato encontrado.\nToque em '+ Novo Contato' para cadastrar ou em '↻ Sincronizar BT' para importar do celular.");
            empty.setTextColor(TEXT_SEC);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(24), dp(48), dp(24), dp(24));
            contactsListContainer.addView(empty);
            return;
        }

        for (final FoneStore.ContactItem c : filtered) {
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.HORIZONTAL);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setBackground(roundRect(BG_CARD, BORDER, dp(12), dp(1)));
            item.setPadding(dp(14), dp(10), dp(14), dp(10));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            item.setLayoutParams(lp);

            item.addView(makeAvatar(c.name, dp(46), 17));

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            ilp.leftMargin = dp(12);
            info.setLayoutParams(ilp);

            TextView nm = new TextView(this);
            nm.setText(c.name);
            nm.setTextColor(TEXT_PRI);
            nm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            nm.setTypeface(Typeface.DEFAULT_BOLD);
            info.addView(nm);

            String srcTag = "bt_sync".equals(c.source) ? " • Agenda Bluetooth" : " • Salvo na Central";
            TextView ph = new TextView(this);
            ph.setText(c.phone + srcTag);
            ph.setTextColor(TEXT_SEC);
            ph.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            info.addView(ph);
            item.addView(info);

            // Favorite toggle
            TextView btnFav = new TextView(this);
            btnFav.setText(c.favorite ? "★ Favorito" : "☆ Favoritar");
            btnFav.setTextColor(c.favorite ? AMBER : TEXT_SEC);
            btnFav.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            btnFav.setTypeface(Typeface.DEFAULT_BOLD);
            btnFav.setGravity(Gravity.CENTER);
            btnFav.setBackground(roundRect(c.favorite ? Color.parseColor("#2A2210") : BG_ELEV,
                    c.favorite ? AMBER : BORDER, dp(10), dp(1)));
            btnFav.setPadding(dp(12), dp(8), dp(12), dp(8));
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
            flp.rightMargin = dp(8);
            btnFav.setLayoutParams(flp);
            btnFav.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    boolean nowFav = store.toggleFavorite(c);
                    Toast.makeText(MainActivity.this,
                            nowFav ? (c.name + " adicionado aos Favoritos") : (c.name + " removido dos Favoritos"),
                            Toast.LENGTH_SHORT).show();
                    refreshContactsList();
                }
            });
            item.addView(btnFav);

            // Edit button
            TextView btnEdit = makePillButton("Editar", BG_ELEV, TEXT_PRI, BORDER, 13);
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
            elp.rightMargin = dp(8);
            btnEdit.setLayoutParams(elp);
            btnEdit.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showContactEditorDialog(c, c.phone, c.favorite); }
            });
            item.addView(btnEdit);

            // Call button
            TextView btnCall = makePillButton("Ligar", GREEN, GREEN_DARK, GREEN, 14);
            btnCall.setLayoutParams(new LinearLayout.LayoutParams(dp(110), dp(42)));
            btnCall.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { startOutgoingCall(c.name, c.phone); }
            });
            item.addView(btnCall);

            contactsListContainer.addView(item);
        }
    }

    // =========================================================================
    // TAB 2: CALL HISTORY (ATENDIDAS, RECEBIDAS, NÃO ATENDIDAS, EFETUADAS)
    // =========================================================================
    private View buildCallsTab() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(12), dp(14), dp(12));
        root.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout filterBar = new LinearLayout(this);
        filterBar.setOrientation(LinearLayout.HORIZONTAL);
        filterBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams fblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        fblp.bottomMargin = dp(10);
        filterBar.setLayoutParams(fblp);

        final int[] filterIds = new int[]{
                FoneStore.CALL_ALL,
                FoneStore.CALL_ANSWERED,
                FoneStore.CALL_RECEIVED,
                FoneStore.CALL_MISSED,
                FoneStore.CALL_OUTGOING
        };
        String[] filterLabels = new String[]{
                "Todas", "✓ Atendidas", "↙ Recebidas", "✕ Não Atendidas", "↗ Efetuadas"
        };

        for (int i = 0; i < filterIds.length; i++) {
            final int fType = filterIds[i];
            TextView b = new TextView(this);
            b.setText(filterLabels[i]);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            b.setTypeface(Typeface.DEFAULT_BOLD);
            b.setGravity(Gravity.CENTER);
            b.setPadding(dp(14), dp(8), dp(14), dp(8));
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
            bp.rightMargin = dp(8);
            b.setLayoutParams(bp);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    activeCallFilter = fType;
                    refreshCallsList();
                }
            });
            callFilterButtons[i] = b;
            filterBar.addView(b);
        }

        View sp = new View(this);
        sp.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        filterBar.addView(sp);

        TextView btnClear = makePillButton("Limpar Histórico", Color.parseColor("#2E1519"), RED, RED, 13);
        btnClear.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        btnClear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("Limpar Histórico Local")
                        .setMessage("Deseja apagar os registros de chamadas salvos no RegisCar Fone?")
                        .setPositiveButton("Limpar", new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface dialog, int which) {
                                store.clearLocalCallHistory();
                                updateMissedTabBadge();
                                refreshCallsList();
                            }
                        })
                        .setNegativeButton("Cancelar", null)
                        .show();
            }
        });
        filterBar.addView(btnClear);

        root.addView(filterBar);

        ScrollView sv = new ScrollView(this);
        sv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        callsListContainer = new LinearLayout(this);
        callsListContainer.setOrientation(LinearLayout.VERTICAL);
        sv.addView(callsListContainer);
        root.addView(sv);

        return root;
    }

    private void refreshCallsList() {
        if (callsListContainer == null) return;

        int missedCount = store.countMissedCalls();
        int[] filterIds = new int[]{
                FoneStore.CALL_ALL, FoneStore.CALL_ANSWERED, FoneStore.CALL_RECEIVED,
                FoneStore.CALL_MISSED, FoneStore.CALL_OUTGOING
        };
        String[] filterLabels = new String[]{
                "Todas",
                "✓ Atendidas",
                "↙ Recebidas",
                missedCount > 0 ? ("✕ Não Atendidas (" + missedCount + ")") : "✕ Não Atendidas",
                "↗ Efetuadas"
        };
        for (int i = 0; i < callFilterButtons.length; i++) {
            if (callFilterButtons[i] == null) continue;
            boolean sel = (filterIds[i] == activeCallFilter);
            int accentColor = (filterIds[i] == FoneStore.CALL_MISSED) ? RED
                    : (filterIds[i] == FoneStore.CALL_ANSWERED) ? GREEN : ACCENT;
            callFilterButtons[i].setText(filterLabels[i]);
            callFilterButtons[i].setBackground(roundRect(
                    sel ? Color.parseColor("#14293D") : BG_CARD,
                    sel ? accentColor : BORDER, dp(10), dp(sel ? 2 : 1)));
            callFilterButtons[i].setTextColor(sel ? accentColor : TEXT_SEC);
        }

        callsListContainer.removeAllViews();
        List<FoneStore.CallItem> calls = store.loadCallHistory(activeCallFilter);

        if (calls.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("Nenhuma chamada encontrada neste filtro.\nAs ligações feitas e recebidas pelo Bluetooth aparecerão aqui automaticamente.");
            empty.setTextColor(TEXT_SEC);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(24), dp(52), dp(24), dp(24));
            callsListContainer.addView(empty);
            return;
        }

        for (final FoneStore.CallItem c : calls) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(roundRect(BG_CARD, BORDER, dp(12), dp(1)));
            row.setPadding(dp(14), dp(10), dp(14), dp(10));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            row.setLayoutParams(lp);

            // Call type badge
            String symbol;
            String typeLabel;
            int color;
            if (c.type == FoneStore.CALL_MISSED) {
                symbol = "✕";
                typeLabel = "Não atendida";
                color = RED;
            } else if (c.type == FoneStore.CALL_ANSWERED) {
                symbol = "✓";
                typeLabel = "Atendida • " + FoneStore.formatDuration(c.durationSec);
                color = GREEN;
            } else {
                symbol = "↗";
                typeLabel = "Efetuada" + (c.durationSec > 0 ? (" • " + FoneStore.formatDuration(c.durationSec)) : "");
                color = ACCENT;
            }

            TextView badge = new TextView(this);
            badge.setText(symbol);
            badge.setTextColor(color);
            badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            badge.setTypeface(Typeface.DEFAULT_BOLD);
            badge.setGravity(Gravity.CENTER);
            badge.setBackground(roundRect(Color.parseColor("#182332"), color, dp(22), dp(1)));
            badge.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(44)));
            row.addView(badge);

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            ilp.leftMargin = dp(12);
            info.setLayoutParams(ilp);

            TextView title = new TextView(this);
            title.setText(TextUtils.isEmpty(c.name) ? c.phone : c.name);
            title.setTextColor(c.type == FoneStore.CALL_MISSED ? RED : TEXT_PRI);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            info.addView(title);

            TextView sub = new TextView(this);
            String numPart = TextUtils.isEmpty(c.name) ? "" : (c.phone + "  •  ");
            sub.setText(numPart + typeLabel + "  •  " + FoneStore.formatCallDate(c.timestampMs));
            sub.setTextColor(TEXT_SEC);
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            info.addView(sub);

            row.addView(info);

            TextView btnSave = makePillButton("★ Salvar", BG_ELEV, AMBER, BORDER, 13);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
            slp.rightMargin = dp(8);
            btnSave.setLayoutParams(slp);
            btnSave.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    FoneStore.ContactItem existing = store.findContactByPhone(c.phone);
                    showContactEditorDialog(existing, c.phone, true);
                }
            });
            row.addView(btnSave);

            TextView btnCall = makePillButton("Ligar", GREEN, GREEN_DARK, GREEN, 14);
            btnCall.setLayoutParams(new LinearLayout.LayoutParams(dp(110), dp(42)));
            btnCall.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { startOutgoingCall(c.name, c.phone); }
            });
            row.addView(btnCall);

            callsListContainer.addView(row);
        }
    }

    // =========================================================================
    // TAB 3: BLUETOOTH & EMERGENCY
    // =========================================================================
    private View buildBluetoothTab() {
        boolean isPort = ScreenOrientationHelper.isPortrait(this);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(isPort ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        row.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- LEFT/TOP: Bluetooth Controls + Paired Devices ----
        LinearLayout leftCol = new LinearLayout(this);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams llp = isPort
                ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 52f)
                : new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 58f);
        if (isPort) llp.bottomMargin = dp(10);
        else llp.rightMargin = dp(12);
        leftCol.setLayoutParams(llp);

        // Connection status card
        LinearLayout statusCard = makeCard(dp(14));
        LinearLayout.LayoutParams sclp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sclp.bottomMargin = dp(12);
        statusCard.setLayoutParams(sclp);

        TextView stTitle = new TextView(this);
        stTitle.setText("Conexão Bluetooth Hands-Free (Celular)");
        stTitle.setTextColor(ACCENT);
        stTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        stTitle.setTypeface(Typeface.DEFAULT_BOLD);
        statusCard.addView(stTitle);

        btMainStatusText = new TextView(this);
        btMainStatusText.setTextColor(TEXT_PRI);
        btMainStatusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        btMainStatusText.setPadding(0, dp(6), 0, dp(12));
        statusCard.addView(btMainStatusText);

        LinearLayout btnRow1 = new LinearLayout(this);
        btnRow1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r1p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        r1p.bottomMargin = dp(8);
        btnRow1.setLayoutParams(r1p);

        btToggleBtn = makePillButton("Alternar Bluetooth", Color.parseColor("#113247"), ACCENT, ACCENT, 13);
        LinearLayout.LayoutParams tbp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        tbp.rightMargin = dp(8);
        btToggleBtn.setLayoutParams(tbp);
        btToggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!btHelper.isBluetoothSupported()) {
                    Toast.makeText(MainActivity.this, "Adaptador Bluetooth indisponível neste dispositivo", Toast.LENGTH_SHORT).show();
                    return;
                }
                boolean next = !btHelper.isBluetoothEnabled();
                btHelper.setBluetoothEnabled(next);
                Toast.makeText(MainActivity.this, next ? "Ligando Bluetooth..." : "Desligando Bluetooth...", Toast.LENGTH_SHORT).show();
                uiHandler.postDelayed(new Runnable() {
                    @Override public void run() {
                        updateBtStatusViews();
                        refreshBluetoothTab();
                    }
                }, 1200);
            }
        });
        btnRow1.addView(btToggleBtn);

        TextView btnSysBt = makePillButton("Config. Bluetooth do Sistema", BG_ELEV, TEXT_PRI, BORDER, 13);
        btnSysBt.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        btnSysBt.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { btHelper.openBluetoothSettings(); }
        });
        btnRow1.addView(btnSysBt);
        statusCard.addView(btnRow1);

        LinearLayout btnRow2 = new LinearLayout(this);
        btnRow2.setOrientation(LinearLayout.HORIZONTAL);
        btnRow2.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));

        TextView btnSyncPb = makePillButton("↻ Sincronizar Agenda (PBAP)", Color.parseColor("#0F2F24"), GREEN, GREEN, 13);
        LinearLayout.LayoutParams pbp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        pbp.rightMargin = dp(8);
        btnSyncPb.setLayoutParams(pbp);
        btnSyncPb.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { triggerPhonebookSyncAndRefresh(); }
        });
        btnRow2.addView(btnSyncPb);

        TextView btnVcf = makePillButton("Importar contatos.vcf", BG_ELEV, AMBER, BORDER, 13);
        btnVcf.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        btnVcf.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int n = store.importVcfIfPresent();
                if (n > 0) {
                    Toast.makeText(MainActivity.this, n + " contato(s) importado(s) do contatos.vcf!", Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(MainActivity.this, "Coloque seu arquivo em /sdcard/RegisCar/fone/contatos.vcf", Toast.LENGTH_LONG).show();
                }
            }
        });
        btnRow2.addView(btnVcf);
        statusCard.addView(btnRow2);

        leftCol.addView(statusCard);

        // Paired devices card
        LinearLayout pairedCard = makeCard(dp(14));
        pairedCard.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView pTitle = new TextView(this);
        pTitle.setText("Celulares Pareados");
        pTitle.setTextColor(TEXT_PRI);
        pTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        pTitle.setTypeface(Typeface.DEFAULT_BOLD);
        pTitle.setPadding(0, 0, 0, dp(10));
        pairedCard.addView(pTitle);

        ScrollView psv = new ScrollView(this);
        psv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        btPairedContainer = new LinearLayout(this);
        btPairedContainer.setOrientation(LinearLayout.VERTICAL);
        psv.addView(btPairedContainer);
        pairedCard.addView(psv);

        leftCol.addView(pairedCard);
        row.addView(leftCol);

        // ---- RIGHT/BOTTOM: Emergency Brasil + SWC Info ----
        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        rightCol.setLayoutParams(isPort
                ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 48f)
                : new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 42f));

        LinearLayout emCard = makeCard(dp(14));
        LinearLayout.LayoutParams eclp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        eclp.bottomMargin = dp(12);
        emCard.setLayoutParams(eclp);

        TextView emTitle = new TextView(this);
        emTitle.setText("Emergência Rápida (Brasil)");
        emTitle.setTextColor(RED);
        emTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        emTitle.setTypeface(Typeface.DEFAULT_BOLD);
        emTitle.setPadding(0, 0, 0, dp(10));
        emCard.addView(emTitle);

        String[][] emItems = new String[][]{
                {"190", "Polícia Militar"},
                {"192", "SAMU Ambulância"},
                {"193", "Bombeiros"},
                {"191", "Polícia Rodoviária"}
        };

        for (int i = 0; i < emItems.length; i += 2) {
            LinearLayout er = new LinearLayout(this);
            er.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams erp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(80));
            if (i == 0) erp.bottomMargin = dp(8);
            er.setLayoutParams(erp);

            for (int j = 0; j < 2; j++) {
                final String num = emItems[i + j][0];
                final String lbl = emItems[i + j][1];
                LinearLayout tile = new LinearLayout(this);
                tile.setOrientation(LinearLayout.VERTICAL);
                tile.setGravity(Gravity.CENTER);
                tile.setBackground(roundRect(Color.parseColor("#2A151A"), RED, dp(12), dp(1)));
                LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (j == 0) tp.rightMargin = dp(8);
                tile.setLayoutParams(tp);

                TextView tn = new TextView(this);
                tn.setText(num);
                tn.setTextColor(RED);
                tn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
                tn.setTypeface(Typeface.DEFAULT_BOLD);
                tn.setGravity(Gravity.CENTER);
                tile.addView(tn);

                TextView tl = new TextView(this);
                tl.setText(lbl);
                tl.setTextColor(TEXT_PRI);
                tl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                tl.setGravity(Gravity.CENTER);
                tile.addView(tl);

                tile.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { confirmEmergencyCall(lbl, num); }
                });
                er.addView(tile);
            }
            emCard.addView(er);
        }
        rightCol.addView(emCard);

        // SWC / Tips card
        LinearLayout tipCard = makeCard(dp(14));
        tipCard.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView tipTitle = new TextView(this);
        tipTitle.setText("Comandos de Volante (SWC) & Dicas");
        tipTitle.setTextColor(ACCENT);
        tipTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tipTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tipTitle.setPadding(0, 0, 0, dp(8));
        tipCard.addView(tipTitle);

        TextView tipBody = new TextView(this);
        tipBody.setText(
                "• Botão Atender no volante: atende chamada, desliga ou redisca o último número.\n"
                        + "• Botão Desligar no volante: encerra a chamada ativa.\n"
                        + "• Botão Mudo no volante: silencia/ativa o microfone durante a ligação.\n"
                        + "• Integração K4811/NWD: envia o áudio direto para os alto-falantes do carro.\n"
                        + "• Pasta de backup: /sdcard/RegisCar/fone/");
        tipBody.setTextColor(TEXT_SEC);
        tipBody.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tipBody.setLineSpacing(dp(4), 1f);
        tipCard.addView(tipBody);

        rightCol.addView(tipCard);
        row.addView(rightCol);
        return row;
    }

    private void refreshBluetoothTab() {
        if (btMainStatusText == null || btPairedContainer == null) return;
        btMainStatusText.setText(btHelper.getConnectionBadgeText());

        boolean on = btHelper.isBluetoothEnabled();
        if (btToggleBtn != null) {
            btToggleBtn.setText(on ? "Bluetooth: LIGADO" : "Bluetooth: DESLIGADO");
            btToggleBtn.setTextColor(on ? GREEN : TEXT_SEC);
            btToggleBtn.setBackground(roundRect(
                    on ? Color.parseColor("#0F2F24") : BG_ELEV,
                    on ? GREEN : BORDER, dp(10), dp(1)));
        }

        btPairedContainer.removeAllViews();
        List<BluetoothPhoneHelper.BtDeviceInfo> paired = btHelper.getPairedPhones();
        if (paired.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("Nenhum celular pareado listado no momento.\n\nNo carro, pareie seu celular em 'Config. Bluetooth do Sistema' ativando o compartilhamento de contatos (PBAP) para exibir agenda e chamadas aqui.");
            empty.setTextColor(TEXT_SEC);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            empty.setPadding(dp(8), dp(12), dp(8), dp(12));
            btPairedContainer.addView(empty);
            return;
        }

        for (final BluetoothPhoneHelper.BtDeviceInfo d : paired) {
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.HORIZONTAL);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setBackground(roundRect(BG_ELEV, d.connected ? GREEN : BORDER, dp(10), dp(1)));
            item.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            item.setLayoutParams(lp);

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView nm = new TextView(this);
            nm.setText(d.name);
            nm.setTextColor(TEXT_PRI);
            nm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            nm.setTypeface(Typeface.DEFAULT_BOLD);
            info.addView(nm);

            TextView mac = new TextView(this);
            mac.setText(d.address + (d.connected ? " • Conectado (Hands-Free)" : " • Pareado"));
            mac.setTextColor(d.connected ? GREEN : TEXT_SEC);
            mac.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            info.addView(mac);

            item.addView(info);

            TextView btnConn = makePillButton(
                    d.connected ? "Conectado" : "Conectar",
                    d.connected ? Color.parseColor("#0F2F24") : Color.parseColor("#113247"),
                    d.connected ? GREEN : ACCENT,
                    d.connected ? GREEN : ACCENT, 13);
            btnConn.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)));
            btnConn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    Toast.makeText(MainActivity.this, "Conectando a " + d.name + "...", Toast.LENGTH_SHORT).show();
                    btHelper.triggerConnectDevice(d.address);
                }
            });
            item.addView(btnConn);

            btPairedContainer.addView(item);
        }
    }

    // =========================================================================
    // FULLSCREEN AUTOMOTIVE IN-CALL / INCOMING CALL HUD OVERLAY
    // =========================================================================
    private FrameLayout buildInCallOverlay() {
        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(Color.parseColor("#F4080D14"));
        overlay.setClickable(true);

        boolean isPortCall = ScreenOrientationHelper.isPortrait(this);
        LinearLayout centerRow = new LinearLayout(this);
        centerRow.setOrientation(isPortCall ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        centerRow.setGravity(Gravity.CENTER);
        centerRow.setPadding(dp(isPortCall ? 18 : 28), dp(20), dp(isPortCall ? 18 : 28), dp(20));
        centerRow.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Main Call Card
        LinearLayout callCard = new LinearLayout(this);
        callCard.setOrientation(LinearLayout.VERTICAL);
        callCard.setGravity(Gravity.CENTER_HORIZONTAL);
        callCard.setBackground(roundRect(BG_CARD, ACCENT, dp(20), dp(2)));
        callCard.setPadding(dp(26), dp(22), dp(26), dp(22));
        callCard.setLayoutParams(new LinearLayout.LayoutParams(
                isPortCall ? ViewGroup.LayoutParams.MATCH_PARENT : dp(580), ViewGroup.LayoutParams.WRAP_CONTENT));

        inCallAvatar = makeAvatar("R", dp(88), 32);
        callCard.addView(inCallAvatar);

        inCallName = new TextView(this);
        inCallName.setTextColor(TEXT_PRI);
        inCallName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        inCallName.setTypeface(Typeface.DEFAULT_BOLD);
        inCallName.setGravity(Gravity.CENTER);
        inCallName.setPadding(0, dp(14), 0, dp(4));
        callCard.addView(inCallName);

        inCallNumber = new TextView(this);
        inCallNumber.setTextColor(TEXT_SEC);
        inCallNumber.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        inCallNumber.setGravity(Gravity.CENTER);
        callCard.addView(inCallNumber);

        inCallStatus = new TextView(this);
        inCallStatus.setTextColor(GREEN);
        inCallStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        inCallStatus.setTypeface(Typeface.DEFAULT_BOLD);
        inCallStatus.setGravity(Gravity.CENTER);
        inCallStatus.setPadding(0, dp(10), 0, dp(4));
        callCard.addView(inCallStatus);

        inCallChannelBadge = new TextView(this);
        inCallChannelBadge.setTextColor(TEXT_SEC);
        inCallChannelBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        inCallChannelBadge.setGravity(Gravity.CENTER);
        inCallChannelBadge.setPadding(0, 0, 0, dp(16));
        callCard.addView(inCallChannelBadge);

        // Active Call Controls
        inCallActiveControls = new LinearLayout(this);
        inCallActiveControls.setOrientation(LinearLayout.VERTICAL);
        inCallActiveControls.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout optRow = new LinearLayout(this);
        optRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams orp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        orp.bottomMargin = dp(16);
        optRow.setLayoutParams(orp);

        btnInCallMute = makePillButton("Mudo: OFF", BG_ELEV, TEXT_PRI, BORDER, 14);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        mp.rightMargin = dp(10);
        btnInCallMute.setLayoutParams(mp);
        btnInCallMute.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleInCallMute(); }
        });
        optRow.addView(btnInCallMute);

        btnInCallDtmfToggle = makePillButton("Teclado DTMF", BG_ELEV, ACCENT, BORDER, 14);
        LinearLayout.LayoutParams dp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        dp2.rightMargin = dp(10);
        btnInCallDtmfToggle.setLayoutParams(dp2);
        btnInCallDtmfToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                inCallDtmfVisible = !inCallDtmfVisible;
                inCallDtmfPanel.setVisibility(inCallDtmfVisible ? View.VISIBLE : View.GONE);
                btnInCallDtmfToggle.setBackground(roundRect(
                        inCallDtmfVisible ? Color.parseColor("#113247") : BG_ELEV,
                        inCallDtmfVisible ? ACCENT : BORDER, dp(10), dp(1)));
            }
        });
        optRow.addView(btnInCallDtmfToggle);

        btnInCallAudio = makePillButton("Áudio: Carro", Color.parseColor("#0F2F24"), GREEN, GREEN, 13);
        LinearLayout.LayoutParams ap2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        ap2.rightMargin = dp(8);
        btnInCallAudio.setLayoutParams(ap2);
        btnInCallAudio.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                inCallCarAudio = !inCallCarAudio;
                btHelper.setCarAudioRoute(inCallCarAudio);
                updateInCallControlStyles();
            }
        });
        optRow.addView(btnInCallAudio);

        btnInCallOemBt = makePillButton("📲 BT Central", Color.parseColor("#2A2210"), AMBER, AMBER, 13);
        btnInCallOemBt.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        btnInCallOemBt.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String clean = FoneStore.normalizeDigits(currentCallPhone);
                if (!btHelper.launchOemBluetoothOrSystemDialer(clean)) {
                    Toast.makeText(MainActivity.this,
                            "Nenhum app BT proprietário encontrado nesta central. Verifique a conexão HFP nas Configurações Bluetooth.",
                            Toast.LENGTH_LONG).show();
                }
            }
        });
        optRow.addView(btnInCallOemBt);

        inCallActiveControls.addView(optRow);

        TextView btnHangup = new TextView(this);
        btnHangup.setText("DESLIGAR CHAMADA");
        btnHangup.setTextColor(Color.WHITE);
        btnHangup.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        btnHangup.setTypeface(Typeface.DEFAULT_BOLD);
        btnHangup.setGravity(Gravity.CENTER);
        btnHangup.setBackground(roundRect(RED, RED, dp(14), 0));
        btnHangup.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)));
        btnHangup.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finishCurrentCall(true); }
        });
        inCallActiveControls.addView(btnHangup);
        callCard.addView(inCallActiveControls);

        // Incoming Call Controls
        inCallIncomingControls = new LinearLayout(this);
        inCallIncomingControls.setOrientation(LinearLayout.HORIZONTAL);
        inCallIncomingControls.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(66)));
        inCallIncomingControls.setVisibility(View.GONE);

        TextView btnDecline = new TextView(this);
        btnDecline.setText("RECUSAR");
        btnDecline.setTextColor(Color.WHITE);
        btnDecline.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        btnDecline.setTypeface(Typeface.DEFAULT_BOLD);
        btnDecline.setGravity(Gravity.CENTER);
        btnDecline.setBackground(roundRect(RED, RED, dp(14), 0));
        LinearLayout.LayoutParams declP = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        declP.rightMargin = dp(14);
        btnDecline.setLayoutParams(declP);
        btnDecline.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finishCurrentCall(true); }
        });
        inCallIncomingControls.addView(btnDecline);

        TextView btnAnswer = new TextView(this);
        btnAnswer.setText("ATENDER");
        btnAnswer.setTextColor(GREEN_DARK);
        btnAnswer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        btnAnswer.setTypeface(Typeface.DEFAULT_BOLD);
        btnAnswer.setGravity(Gravity.CENTER);
        btnAnswer.setBackground(roundRect(GREEN, GREEN, dp(14), 0));
        btnAnswer.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        btnAnswer.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { acceptIncomingCall(); }
        });
        inCallIncomingControls.addView(btnAnswer);
        callCard.addView(inCallIncomingControls);

        centerRow.addView(callCard);

        // Optional DTMF keypad panel
        inCallDtmfPanel = makeCard(dp(16));
        LinearLayout.LayoutParams dtp = new LinearLayout.LayoutParams(
                isPortCall ? ViewGroup.LayoutParams.MATCH_PARENT : dp(340), ViewGroup.LayoutParams.WRAP_CONTENT);
        if (isPortCall) dtp.topMargin = dp(14);
        else dtp.leftMargin = dp(18);
        inCallDtmfPanel.setLayoutParams(dtp);
        inCallDtmfPanel.setVisibility(View.GONE);

        TextView dtmfHdr = new TextView(this);
        dtmfHdr.setText("Teclado DTMF (Ramal / Menu)");
        dtmfHdr.setTextColor(ACCENT);
        dtmfHdr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        dtmfHdr.setTypeface(Typeface.DEFAULT_BOLD);
        dtmfHdr.setGravity(Gravity.CENTER);
        inCallDtmfPanel.addView(dtmfHdr);

        inCallDtmfEntered = new TextView(this);
        inCallDtmfEntered.setTextColor(TEXT_PRI);
        inCallDtmfEntered.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        inCallDtmfEntered.setTypeface(Typeface.DEFAULT_BOLD);
        inCallDtmfEntered.setGravity(Gravity.CENTER);
        inCallDtmfEntered.setPadding(0, dp(6), 0, dp(10));
        inCallDtmfPanel.addView(inCallDtmfEntered);

        String[][] dtmfKeys = new String[][]{
                {"1", "2", "3"},
                {"4", "5", "6"},
                {"7", "8", "9"},
                {"*", "0", "#"}
        };
        for (int r = 0; r < 4; r++) {
            LinearLayout kr = new LinearLayout(this);
            kr.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
            if (r < 3) klp.bottomMargin = dp(8);
            kr.setLayoutParams(klp);
            for (int c = 0; c < 3; c++) {
                final char ch = dtmfKeys[r][c].charAt(0);
                TextView k = new TextView(this);
                k.setText(String.valueOf(ch));
                k.setTextColor(TEXT_PRI);
                k.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
                k.setTypeface(Typeface.DEFAULT_BOLD);
                k.setGravity(Gravity.CENTER);
                k.setBackground(roundRect(BG_ELEV, BORDER, dp(10), dp(1)));
                LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (c < 2) kp.rightMargin = dp(8);
                k.setLayoutParams(kp);
                k.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        btHelper.sendDtmfDigit(ch);
                        dtmfDigits.append(ch);
                        inCallDtmfEntered.setText(dtmfDigits.toString());
                    }
                });
                kr.addView(k);
            }
            inCallDtmfPanel.addView(kr);
        }
        centerRow.addView(inCallDtmfPanel);

        overlay.addView(centerRow);
        return overlay;
    }

    private void triggerDialOrRedial() {
        String raw = dialedBuffer.toString().trim();
        if (raw.isEmpty()) {
            List<FoneStore.CallItem> recent = store.loadCallHistory(FoneStore.CALL_ALL);
            if (!recent.isEmpty()) {
                FoneStore.CallItem last = recent.get(0);
                dialedBuffer.append(FoneStore.normalizeDigits(last.phone));
                updateDialerDisplay();
                Toast.makeText(this, "Número preenchido. Toque novamente em LIGAR.", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "Digite um número para ligar", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        FoneStore.ContactItem match = store.findContactByPhone(raw);
        startOutgoingCall(match != null ? match.name : "", raw);
    }

    private void startOutgoingCall(String name, String phone) {
        String clean = phone == null ? "" : phone.replaceAll("[^0-9+*#]", "");
        if (clean.isEmpty()) return;

        if (TextUtils.isEmpty(name)) {
            FoneStore.ContactItem match = store.findContactByPhone(clean);
            if (match != null) name = match.name;
        }

        currentCallName = name == null ? "" : name;
        currentCallPhone = FoneStore.formatPhoneBr(clean);
        currentCallType = FoneStore.CALL_OUTGOING;
        inCallActive = true;
        inCallIncoming = false;
        inCallMicMuted = false;
        inCallCarAudio = true;
        inCallDtmfVisible = false;
        dtmfDigits.setLength(0);
        callStartEpochMs = System.currentTimeMillis();

        btHelper.setCarAudioRoute(true);
        bindInCallOverlay();
        if (inCallChannelBadge != null) {
            inCallChannelBadge.setText("Conectando canal Bluetooth Hands-Free (HFP)...");
            inCallChannelBadge.setTextColor(ACCENT);
        }
        inCallOverlay.setVisibility(View.VISIBLE);
        uiHandler.removeCallbacks(callTimerTick);
        uiHandler.post(callTimerTick);

        btHelper.dialNumber(clean, new BluetoothPhoneHelper.DialCallback() {
            @Override public void onDialResult(final BluetoothPhoneHelper.DialResult result) {
                uiHandler.post(new Runnable() {
                    @Override public void run() {
                        if (!inCallActive || inCallChannelBadge == null || result == null) return;
                        inCallChannelBadge.setText(result.channelLabel);
                        inCallChannelBadge.setTextColor(result.realChannelConfirmed ? GREEN : AMBER);
                    }
                });
            }
        });
    }

    private void showIncomingCallOverlay(String phone) {
        FoneStore.ContactItem match = store.findContactByPhone(phone);
        currentCallName = match != null ? match.name : "";
        currentCallPhone = FoneStore.formatPhoneBr(phone);
        currentCallType = FoneStore.CALL_MISSED; // becomes CALL_ANSWERED once accepted
        inCallActive = true;
        inCallIncoming = true;
        inCallMicMuted = false;
        inCallCarAudio = true;
        inCallDtmfVisible = false;
        dtmfDigits.setLength(0);
        callStartEpochMs = System.currentTimeMillis();

        bindInCallOverlay();
        inCallOverlay.setVisibility(View.VISIBLE);
    }

    private void acceptIncomingCall() {
        inCallIncoming = false;
        currentCallType = FoneStore.CALL_ANSWERED;
        callStartEpochMs = System.currentTimeMillis();
        btHelper.setCarAudioRoute(true);
        btHelper.answerCall();
        bindInCallOverlay();
        uiHandler.removeCallbacks(callTimerTick);
        uiHandler.post(callTimerTick);
    }

    private void finishCurrentCall(boolean sendHangup) {
        uiHandler.removeCallbacks(callTimerTick);
        if (sendHangup) btHelper.hangupCall();

        int dur = inCallIncoming ? 0 : (int) Math.max(0, (System.currentTimeMillis() - callStartEpochMs) / 1000L);
        if (!TextUtils.isEmpty(currentCallPhone)) {
            store.recordCall(currentCallName, currentCallPhone, currentCallType, dur);
        }

        inCallActive = false;
        inCallIncoming = false;
        inCallOverlay.setVisibility(View.GONE);
        updateMissedTabBadge();
        refreshActiveTab();
    }

    private void toggleInCallMute() {
        inCallMicMuted = !inCallMicMuted;
        btHelper.setMicMuted(inCallMicMuted);
        updateInCallControlStyles();
    }

    private void bindInCallOverlay() {
        String displayTitle = TextUtils.isEmpty(currentCallName) ? currentCallPhone : currentCallName;
        updateAvatarView(inCallAvatar, displayTitle);
        inCallName.setText(displayTitle);
        inCallNumber.setText(TextUtils.isEmpty(currentCallName) ? "Chamada Bluetooth Hands-Free" : currentCallPhone);
        inCallStatus.setText(inCallIncoming ? "Chamada recebida no celular..." : "Chamando via Bluetooth • 00:00");
        inCallStatus.setTextColor(inCallIncoming ? AMBER : GREEN);
        inCallActiveControls.setVisibility(inCallIncoming ? View.GONE : View.VISIBLE);
        inCallIncomingControls.setVisibility(inCallIncoming ? View.VISIBLE : View.GONE);
        inCallDtmfPanel.setVisibility(View.GONE);
        inCallDtmfEntered.setText("");
        updateInCallControlStyles();
    }

    private void updateInCallControlStyles() {
        if (btnInCallMute != null) {
            btnInCallMute.setText(inCallMicMuted ? "Mudo: ATIVO" : "Mudo: OFF");
            btnInCallMute.setTextColor(inCallMicMuted ? RED : TEXT_PRI);
            btnInCallMute.setBackground(roundRect(
                    inCallMicMuted ? Color.parseColor("#2E1519") : BG_ELEV,
                    inCallMicMuted ? RED : BORDER, dp(10), dp(1)));
        }
        if (btnInCallAudio != null) {
            btnInCallAudio.setText(inCallCarAudio ? "Áudio: Carro" : "Áudio: Celular");
            btnInCallAudio.setTextColor(inCallCarAudio ? GREEN : AMBER);
            btnInCallAudio.setBackground(roundRect(
                    inCallCarAudio ? Color.parseColor("#0F2F24") : Color.parseColor("#2A2210"),
                    inCallCarAudio ? GREEN : AMBER, dp(10), dp(1)));
        }
    }

    // =========================================================================
    // DIALOGS: CONTACT EDITOR, EMERGENCY CONFIRM, SYNC, OTA UPDATES
    // =========================================================================
    private void showContactEditorDialog(final FoneStore.ContactItem existing, String initialPhone, boolean defaultFav) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(12), dp(20), dp(8));

        final EditText etName = new EditText(this);
        etName.setHint("Nome do contato (ex: Casa, Esposa, Oficina)");
        if (existing != null) etName.setText(existing.name);
        form.addView(etName);

        final EditText etPhone = new EditText(this);
        etPhone.setHint("Telefone com DDD (ex: 62999998888)");
        etPhone.setInputType(InputType.TYPE_CLASS_PHONE);
        etPhone.setText(existing != null ? existing.phone : FoneStore.formatPhoneBr(initialPhone));
        form.addView(etPhone);

        final CheckBox cbFav = new CheckBox(this);
        cbFav.setText("Fixar nos Contatos Favoritos (1-toque na tela inicial)");
        cbFav.setChecked(existing != null ? existing.favorite : defaultFav);
        form.addView(cbFav);

        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(existing != null ? "Editar Contato" : "Novo Contato")
                .setView(form)
                .setPositiveButton("Salvar", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        String nm = etName.getText().toString().trim();
                        String ph = etPhone.getText().toString().trim();
                        if (FoneStore.normalizeDigits(ph).length() < 3) {
                            Toast.makeText(MainActivity.this, "Informe um telefone válido", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (nm.isEmpty()) nm = FoneStore.formatPhoneBr(ph);
                        store.saveOrUpdateContact(nm, ph, cbFav.isChecked());
                        Toast.makeText(MainActivity.this, "Contato salvo!", Toast.LENGTH_SHORT).show();
                        refreshActiveTab();
                    }
                })
                .setNegativeButton("Cancelar", null);

        if (existing != null && "local".equals(existing.source)) {
            b.setNeutralButton("Excluir", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface dialog, int which) {
                    store.deleteLocalContact(existing.phone);
                    Toast.makeText(MainActivity.this, "Contato excluído", Toast.LENGTH_SHORT).show();
                    refreshActiveTab();
                }
            });
        }
        b.show();
    }

    private void confirmEmergencyCall(final String label, final String number) {
        new AlertDialog.Builder(this)
                .setTitle("Ligação de Emergência")
                .setMessage("Confirma discar para " + label + " (" + number + ") pelo celular conectado no Bluetooth?")
                .setPositiveButton("LIGAR " + number, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        startOutgoingCall(label, number);
                    }
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void triggerPhonebookSyncAndRefresh() {
        triggerPhonebookSyncAndRefresh(false);
    }

    private void triggerPhonebookSyncAndRefresh(final boolean silent) {
        if (isSyncingPbap) {
            if (!silent) Toast.makeText(this, "Sincronização Bluetooth já em andamento...", Toast.LENGTH_SHORT).show();
            return;
        }
        isSyncingPbap = true;
        btHelper.triggerPhonebookSync();
        final BluetoothPhoneHelper.BtDeviceInfo conn = btHelper.getConnectedPhone();
        if (!silent) {
            String targetName = conn != null ? conn.name : "celular Bluetooth";
            Toast.makeText(this, "Sincronizando agenda e chamadas de " + targetName + " (PBAP)...", Toast.LENGTH_SHORT).show();
        }

        new Thread(new Runnable() {
            @Override public void run() {
                final int vcfCount = store.importVcfIfPresent();
                final int oemCount = store.importFromOemBluetoothProviders();
                final PbapSyncClient.SyncResult pbap = (conn != null)
                        ? PbapSyncClient.syncFromPhone(conn.address, store) : null;
                isSyncingPbap = false;

                uiHandler.post(new Runnable() {
                    @Override public void run() {
                        updateMissedTabBadge();
                        refreshActiveTab();
                        if (silent) return;

                        int totalNewContacts = vcfCount + oemCount + (pbap != null ? pbap.contactsSynced : 0);
                        int totalNewCalls = pbap != null ? pbap.callsSynced : 0;

                        if (totalNewContacts > 0 || totalNewCalls > 0) {
                            Toast.makeText(MainActivity.this,
                                    "✓ Sincronizado: " + totalNewContacts + " contato(s) e " + totalNewCalls + " chamada(s)!",
                                    Toast.LENGTH_LONG).show();
                        } else if (conn != null) {
                            String detail = (pbap != null && !TextUtils.isEmpty(pbap.message))
                                    ? pbap.message
                                    : "Nenhum contato retornado pelo celular.";
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle("📱 Liberar Agenda no " + conn.name)
                                    .setMessage(detail + "\n\n"
                                            + "📌 Passo rápido no iPhone (iOS):\n"
                                            + "1. Abra Ajustes → Bluetooth no iPhone\n"
                                            + "2. Toque no ícone (i) ao lado da central\n"
                                            + "3. Ative 'Sincronizar Contatos' (marque Favoritos, Recentes e Todos os Contatos)\n"
                                            + "4. Depois toque em 'Tentar Novamente' abaixo!\n\n"
                                            + "💡 Dica alternativa: você também pode exportar seus contatos (.vcf) e enviar pelo Portal Web REGISCAR para a pasta Downloads.")
                                    .setPositiveButton("↻ Tentar Novamente", new DialogInterface.OnClickListener() {
                                        @Override public void onClick(DialogInterface d, int w) {
                                            triggerPhonebookSyncAndRefresh(false);
                                        }
                                    })
                                    .setNegativeButton("Fechar", null)
                                    .show();
                        } else {
                            Toast.makeText(MainActivity.this,
                                    "Conecte seu celular no Bluetooth da central para sincronizar a agenda (ou coloque um arquivo .vcf em /Download).",
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }).start();
    }

    private void checkUpdatesDialog() {
        Toast.makeText(this, "Verificando atualizações do RegisCar Fone no GitHub...", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                final List<UpdateManager.ReleaseInfo> rels = updateManager.fetchReleases();
                final String err = updateManager.getLastError();
                uiHandler.post(new Runnable() {
                    @Override public void run() {
                        if (rels.isEmpty()) {
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle("RegisCar Fone v" + updateManager.getInstalledVersion())
                                    .setMessage(TextUtils.isEmpty(err)
                                            ? "Nenhuma release encontrada no GitHub (" + UpdateManager.REPO + ")."
                                            : err)
                                    .setPositiveButton("OK", null)
                                    .show();
                            return;
                        }
                        final UpdateManager.ReleaseInfo latest = rels.get(0);
                        String status = latest.compareToInstalled > 0
                                ? ("Nova versão disponível: " + latest.tagName)
                                : ("Você já está na versão mais recente (" + latest.tagName + ")");
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("Atualizações — RegisCar Fone")
                                .setMessage("Instalada: v" + updateManager.getInstalledVersion() + "\n"
                                        + status + "\n\n"
                                        + (TextUtils.isEmpty(latest.notes) ? "" : latest.notes))
                                .setPositiveButton(latest.compareToInstalled > 0 ? "Baixar e Instalar" : "Reinstalar",
                                        new DialogInterface.OnClickListener() {
                                            @Override public void onClick(DialogInterface dialog, int which) {
                                                downloadAndInstallRelease(latest);
                                            }
                                        })
                                .setNegativeButton("Fechar", null)
                                .show();
                    }
                });
            }
        }).start();
    }

    private void downloadAndInstallRelease(final UpdateManager.ReleaseInfo rel) {
        Toast.makeText(this, "Baixando " + rel.apkName + "...", Toast.LENGTH_LONG).show();
        new Thread(new Runnable() {
            @Override public void run() {
                final File apk = updateManager.downloadApk(rel);
                final String err = updateManager.getLastError();
                uiHandler.post(new Runnable() {
                    @Override public void run() {
                        if (apk == null) {
                            Toast.makeText(MainActivity.this, TextUtils.isEmpty(err) ? "Falha no download" : err, Toast.LENGTH_LONG).show();
                        } else {
                            boolean ok = updateManager.launchInstaller(MainActivity.this, apk);
                            if (!ok) {
                                Toast.makeText(MainActivity.this, "Autorize instalação de fontes desconhecidas e tente novamente.", Toast.LENGTH_LONG).show();
                            }
                        }
                    }
                });
            }
        }).start();
    }

    private void goHome() {
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(home);
        } catch (Exception e) {
            finish();
        }
    }

    // =========================================================================
    // UI HELPERS
    // =========================================================================
    private LinearLayout makeCard(int pad) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundRect(BG_CARD, BORDER, dp(14), dp(1)));
        card.setPadding(pad, pad, pad, pad);
        return card;
    }

    private TextView makePillButton(String text, int bg, int fg, int stroke, int sp) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextColor(fg);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        b.setBackground(roundRect(bg, stroke, dp(10), dp(1)));
        return b;
    }

    private TextView makeAvatar(String name, int sizePx, int textSp) {
        TextView av = new TextView(this);
        av.setGravity(Gravity.CENTER);
        av.setTextColor(Color.WHITE);
        av.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
        av.setTypeface(Typeface.DEFAULT_BOLD);
        av.setLayoutParams(new LinearLayout.LayoutParams(sizePx, sizePx));
        updateAvatarView(av, name);
        return av;
    }

    private void updateAvatarView(TextView av, String name) {
        String initials = extractInitials(name);
        int idx = Math.abs((name == null ? "" : name).hashCode()) % AVATAR_COLORS.length;
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(AVATAR_COLORS[idx]);
        av.setBackground(gd);
        av.setText(initials);
    }

    private static String extractInitials(String name) {
        if (TextUtils.isEmpty(name)) return "#";
        String clean = name.trim();
        String[] parts = clean.split("\\s+");
        if (parts.length >= 2 && !parts[0].isEmpty() && !parts[1].isEmpty()) {
            return ("" + parts[0].charAt(0) + parts[1].charAt(0)).toUpperCase(Locale.ROOT);
        }
        return clean.substring(0, Math.min(2, clean.length())).toUpperCase(Locale.ROOT);
    }

    private GradientDrawable roundRect(int fill, int stroke, int radiusPx, int strokeWidthPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(radiusPx);
        if (strokeWidthPx > 0) gd.setStroke(strokeWidthPx, stroke);
        return gd;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
