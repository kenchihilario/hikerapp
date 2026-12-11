package ph.trailwatch.hikerphone;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.animation.LayoutTransition;
import android.animation.ValueAnimator;
import android.transition.AutoTransition;
import android.transition.TransitionManager;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.location.Location;
import android.location.LocationManager;
import android.util.Log;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CountDownTimer;
import android.os.Handler;
import android.os.IBinder;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import android.text.Editable;
import android.text.TextWatcher;
import org.json.JSONObject;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.ArrayList;
import java.util.List;

public final class MainActivity extends Activity implements TransportManager.Listener {
    private static final PathInterpolator UI_EASING = new PathInterpolator(0.22f, 1f, 0.36f, 1f);
    private static final int LOCATION_PERMISSION_REQUEST = 10;
    private static final int EXPORT_REQUEST = 11;
    private static final int BLUETOOTH_PERMISSION_REQUEST = 12;
    private static final int BLUETOOTH_ENABLE_REQUEST = 13;
    private static final int DEFAULT_USB_BAUD_RATE = 115200;
    private static final String ESP32_BLUETOOTH_NAME = "ESP32_Tracker";
    private static final String TRAILHIKE_BLUETOOTH_NAME = "TrailHike";
    private static final String ESP32_PAIRING_NAMES_HINT =
            "\"" + TRAILHIKE_BLUETOOTH_NAME + "\" (or \"" + ESP32_BLUETOOTH_NAME + "\")";
    private int BG;
    private int TEXT;
    private int MUTED;
    private int HINT;
    private int GREEN;
    private int AMBER;
    private int ERROR;
    private int ERROR_TEXT;

    private EditText nodeField;
    private EditText movementThresholdField;
    private EditText inactivityStillnessField;
    private EditText inactivityResponseField;
    private TextView stateView;
    private TextView gpsView;
    private TextView safetyView;
    private TextView nodeErrorView;
    private TextView thresholdErrorView;
    private TextView fixValue;
    private TextView recordsValue;
    private TextView taggedValue;
    private TextView sosTitleView;
    private TextView sosSubtitleView;
    private TextView locationErrorMessage;
    private TextView connectionStripText;
    private TextView permissionStatusView;
    private TextView gpsStatusView;
    private TextView gpsStateView;
    private TextView skyStatusView;
    private TextView gpsSourceHintView;
    private TextView bluetoothStatusView;
    private TextView esp32LinkStatusView;
    private TextView batteryStatusView;
    private Button checkpointButton;
    private TextView detailsToggle;
    private TextView trackHelpView;
    private LinearLayout detailsContainer;
    private LinearLayout skyStatusRow;
    private LinearLayout nodeCard;
    private ScrollView homeScrollView;
    private StatusRowViews locationRow;
    private StatusRowViews gpsRow;
    private StatusRowViews bluetoothRow;
    private StatusRowViews esp32Row;
    private StatusRowViews batteryRow;
    private StatusRowViews skyRow;
    private Button locationFixButton;
    private boolean detailsExpanded;
    private long lastFixTimeMillis;
    private long trackingStartedAtMillis;
    private long lastEstimatedFixTimeMillis;
    private GpsSample latestGpsSample;
    private GpsSample latestEstimatedSample;
    private String lastFixProvider;
    private Float lastFixAccuracy;
    private Integer lastFixSatellites;
    private long sessionSampleCount;
    private boolean trackingServiceRunning;
    private boolean hasQualifyingFix;
    private long batteryUpdatedAtMillis;
    private boolean bluetoothReceiverRegistered;
    private final BroadcastReceiver bluetoothStateReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(intent.getAction())) {
                Log.d("TrailwatchStatus", "Bluetooth state changed: " + intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR));
                updateBluetoothStatus();
            }
        }
    };
    private final Runnable gpsAgeUpdater = new Runnable() {
        @Override public void run() {
            updateGpsStatus();
            updateGpsPositionDisplay();
            mainHandler.postDelayed(this, 1000L);
        }
    };
    private String[] pendingPermissions;
    private boolean requestingBackgroundPermission;
    private boolean batteryOptimizationPromptShown;
    private int phoneBatteryPercent = -1;
    private boolean phoneCharging;
    private Button trackButton;
    private Button exportButton;
    private Button clearLogsButton;
    private Button cancelSosButton;
    private Button simulatorButton;
    private Button transportActionButton;
    private Button pairDeviceButton;
    private Spinner deviceSpinner;
    private ArrayAdapter<String> deviceArrayAdapter;
    private final List<BluetoothDevice> pairedBluetoothDevices = new ArrayList<>();
    private final List<UsbDevice> supportedUsbDevices = new ArrayList<>();
    private final List<String> transportDeviceLabels = new ArrayList<>();
    private int selectedDeviceIndex = -1;
    private boolean suppressDeviceCallback;
    private boolean transportObserverRegistered;
    private String pendingBluetoothAddress;
    private View sosTouchTarget;
    private ProgressBar gpsSpinner;
    private ProgressBar sosProgress;
    private View skeletonLong;
    private View skeletonShort;
    private View locationErrorCard;
    private View sosErrorCard;
    private Spinner designSpinner;
    private RadioGroup modeSelector;
    private RadioButton testModeOption;
    private RadioButton liveModeOption;
    private LinearLayout simulationCard;
    private LocationTrackingService service;
    private FakeEsp32Transport fakeEsp32Transport;
    private HikerSafetyState simulationState;
    private boolean bound;
    private boolean requestedStart;
    private boolean notificationNoticeShown;
    private boolean sosHoldTriggered;
    private boolean suppressDesignCallback;
    private boolean changingModeSelection;
    private int lastAnimatedModeId = View.NO_ID;
    private TransportManager transportManager;
    private SharedPreferences prefs;
    private final Handler mainHandler = new Handler(android.os.Looper.getMainLooper());
    private final Runnable sosHoldAction = () -> {
        sosHoldTriggered = true;
        sosProgress.setProgress(1000);
        sosTitleView.setText("SOS requested");
        sosSubtitleView.setText("Saving locally if no radio link");
        triggerSOS();
    };
    private CountDownTimer inactivityCountdown;
    private AlertDialog inactivityDialog;
    private CountDownTimer simulationCountdown;
    private CountDownTimer sosProgressTimer;
    private AlertDialog simulationDialog;
    private boolean simulationPromptPending;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        BG = getColor(R.color.tw_bg);
        TEXT = getColor(R.color.tw_text_primary);
        MUTED = getColor(R.color.tw_text_secondary);
        HINT = getColor(R.color.tw_hint);
        GREEN = getColor(R.color.tw_primary);
        AMBER = getColor(R.color.tw_warn_text);
        ERROR = getColor(R.color.tw_error);
        ERROR_TEXT = getColor(R.color.tw_error_text);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        if (Build.VERSION.SDK_INT >= 26) {
            View decor = getWindow().getDecorView();
            decor.setSystemUiVisibility(decor.getSystemUiVisibility()
                    | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        prefs = getSharedPreferences("hiker", MODE_PRIVATE);
        transportManager = TransportManager.getInstance(getApplicationContext());
        resetSimulationState();
        setContentView(buildScreen());
        renderStoredState();
    }

    private View buildScreen() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        ScrollView scroll = new ScrollView(this);
        homeScrollView = scroll;
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, 0, 1f);
        root.addView(scroll, scrollLp);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(20), dp(16), dp(20), dp(16));
        if (animationsEnabled()) {
            LayoutTransition transitions = new LayoutTransition();
            transitions.setDuration(240L);
            transitions.setInterpolator(LayoutTransition.APPEARING, UI_EASING);
            transitions.setInterpolator(LayoutTransition.CHANGE_APPEARING, UI_EASING);
            transitions.setInterpolator(LayoutTransition.DISAPPEARING, UI_EASING);
            transitions.setInterpolator(LayoutTransition.CHANGE_DISAPPEARING, UI_EASING);
            transitions.setInterpolator(LayoutTransition.CHANGING, UI_EASING);
            transitions.setAnimateParentHierarchy(false);
            page.setLayoutTransition(transitions);
        }
        scroll.addView(page, new ScrollView.LayoutParams(-1, -2));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logoMark = new ImageView(this);
        logoMark.setImageResource(R.drawable.tw_brand_mark);
        logoMark.setContentDescription("Trailwatch logo");
        logoMark.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        logoLp.rightMargin = dp(12);
        header.addView(logoMark, logoLp);

        LinearLayout identity = new LinearLayout(this);
        identity.setOrientation(LinearLayout.VERTICAL);
        TextView brand = text("trailwatch", 20, TEXT, true);
        identity.addView(brand);
        TextView title = text("HIKER", 11, MUTED, true);
        title.setLetterSpacing(0.12f);
        identity.addView(title);
        header.addView(identity, new LinearLayout.LayoutParams(0, -2, 1f));

        modeSelector = new RadioGroup(this);
        modeSelector.setOrientation(RadioGroup.HORIZONTAL);
        modeSelector.setBackground(getDrawable(R.drawable.tw_mode_track));
        modeSelector.setPadding(dp(3), dp(3), dp(3), dp(3));
        testModeOption = modeOption("TEST", R.drawable.tw_mode_test, "TEST mode");
        liveModeOption = modeOption("LIVE", R.drawable.tw_mode_live, "LIVE mode");
        testModeOption.setMinWidth(dp(64));
        testModeOption.setMinHeight(dp(48));
        liveModeOption.setMinWidth(dp(64));
        liveModeOption.setMinHeight(dp(48));
        modeSelector.addView(testModeOption, new RadioGroup.LayoutParams(-2, -2));
        modeSelector.addView(liveModeOption, new RadioGroup.LayoutParams(-2, -2));
        modeSelector.check(prefs.getBoolean("test_mode", true) ? testModeOption.getId() : liveModeOption.getId());
        modeSelector.setOnCheckedChangeListener((group, checkedId) -> {
            if (changingModeSelection) return;
            boolean enteringLive = checkedId == liveModeOption.getId();
            boolean currentlyTest = prefs.getBoolean("test_mode", true);
            if (enteringLive && currentlyTest) {
                selectOperatingMode(true);
                new AlertDialog.Builder(this)
                        .setTitle("Switch to LIVE mode?")
                        .setMessage("LIVE mode turns off the TEST flag and hides the simulator. GPS and safety records stay on this phone. If an ESP32 is connected, GPS/SOS lines are handed to it, but base delivery is not confirmed.")
                        .setNegativeButton("Stay in TEST", (dialog, which) -> selectOperatingMode(true))
                        .setPositiveButton("Switch to LIVE", (dialog, which) -> applyOperatingMode(false))
                        .setOnCancelListener(dialog -> selectOperatingMode(true))
                        .show();
            } else {
                applyOperatingMode(!enteringLive);
            }
        });
        header.addView(modeSelector);
        page.addView(header);

        LinearLayout strip = new LinearLayout(this);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        strip.setPadding(dp(12), dp(10), dp(12), dp(10));
        strip.setBackground(getDrawable(R.drawable.tw_strip_warning));
        ImageView noSignal = new ImageView(this);
        noSignal.setImageResource(R.drawable.ic_signal_off);
        noSignal.setContentDescription("No radio signal");
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(24), dp(24));
        iconLp.rightMargin = dp(10);
        strip.addView(noSignal, iconLp);
        connectionStripText = text("Radio link not set up. GPS/SOS stay on phone.", 13,
                getColor(R.color.tw_warn_text), false);
        strip.addView(connectionStripText, new LinearLayout.LayoutParams(0, -2, 1f));
        addBlock(page, strip);
        LinearLayout statusCard = card();
        statusCard.addView(label("STATUS"));

        locationRow = addCompactStatusRow(statusCard, "Location");
        locationFixButton = button("Fix", R.drawable.tw_button_ghost);
        locationFixButton.setTextSize(12);
        LinearLayout.LayoutParams fixLp = new LinearLayout.LayoutParams(dp(48), -2);
        fixLp.leftMargin = dp(4);
        locationRow.row.addView(locationFixButton, fixLp);
        locationFixButton.setOnClickListener(v -> openAppSettings());

        gpsRow = addCompactStatusRow(statusCard, "GPS");
        bluetoothRow = addCompactStatusRow(statusCard, "Bluetooth");
        esp32Row = addCompactStatusRow(statusCard, "ESP32 link");
        batteryRow = addCompactStatusRow(statusCard, "Battery");
        skyRow = addCompactStatusRow(statusCard, "Sky");
        skyStatusRow = skyRow.row;
        skyStatusRow.setVisibility(View.GONE);

        detailsToggle = text("Details  ⌄", 12, MUTED, true);
        detailsToggle.setSingleLine(true);
        detailsToggle.setMinHeight(dp(36));
        detailsToggle.setFocusable(true);
        detailsToggle.setClickable(true);
        detailsToggle.setContentDescription("Show GPS and permission details");
        detailsToggle.setOnClickListener(v -> toggleStatusDetails());
        statusCard.addView(detailsToggle, params(-1, -2));

        detailsContainer = new LinearLayout(this);
        detailsContainer.setOrientation(LinearLayout.VERTICAL);
        detailsContainer.setVisibility(View.GONE);
        permissionStatusView = detailLine("");
        gpsStatusView = detailLine("GPS · permission unknown · services unknown · service STOPPED · no fix");
        gpsStateView = detailLine("GPS state · waiting");
        skyStatusView = detailLine("Sky: waiting for satellite status");
        gpsSourceHintView = detailLine("GPS satellite = direct GPS_PROVIDER fix. Fused estimate = Android-selected sources; this app cannot tell whether Wi-Fi or mobile-network signals contributed.");
        bluetoothStatusView = detailLine("Phone Bluetooth · unknown");
        esp32LinkStatusView = detailLine("ESP32 Link · DISCONNECTED");
        batteryStatusView = detailLine("Battery · —");
        detailsContainer.addView(permissionStatusView, params(-1, -2));
        detailsContainer.addView(gpsStatusView, params(-1, -2));
        detailsContainer.addView(gpsStateView, params(-1, -2));
        detailsContainer.addView(skyStatusView, params(-1, -2));
        detailsContainer.addView(gpsSourceHintView, params(-1, -2));
        detailsContainer.addView(bluetoothStatusView, params(-1, -2));
        detailsContainer.addView(esp32LinkStatusView, params(-1, -2));
        detailsContainer.addView(batteryStatusView, params(-1, -2));
        statusCard.addView(detailsContainer, params(-1, -2));
        addBlock(page, statusCard);

        locationErrorCard = buildLocationErrorCard();
        locationErrorCard.setVisibility(View.GONE);
        addBlock(page, locationErrorCard);
        sosErrorCard = buildSosErrorCard();
        sosErrorCard.setVisibility(View.GONE);
        addBlock(page, sosErrorCard);

        LinearLayout gpsCard = card();
        gpsCard.setPadding(dp(20), dp(20), dp(20), dp(20));
        gpsCard.addView(label("GPS TRACKING"));
        LinearLayout gpsTitleRow = new LinearLayout(this);
        gpsTitleRow.setGravity(Gravity.CENTER_VERTICAL);
        gpsSpinner = new ProgressBar(this);
        gpsSpinner.setIndeterminate(true);
        gpsSpinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(GREEN));
        LinearLayout.LayoutParams spinnerLp = new LinearLayout.LayoutParams(dp(28), dp(28));
        spinnerLp.rightMargin = dp(10);
        gpsTitleRow.addView(gpsSpinner, spinnerLp);
        stateView = text("Not tracking", 34, TEXT, true);
        gpsTitleRow.addView(stateView, new LinearLayout.LayoutParams(0, -2, 1f));
        gpsCard.addView(gpsTitleRow);
        gpsView = text("No records yet", 14, MUTED, false);
        LinearLayout.LayoutParams gpsInfoLp = params(-1, -2);
        gpsInfoLp.topMargin = dp(4);
        gpsCard.addView(gpsView, gpsInfoLp);
        checkpointButton = button("Hold still 30s · checkpoint", R.drawable.tw_button_ghost);
        LinearLayout.LayoutParams checkpointLp = params(-1, -2);
        checkpointLp.topMargin = dp(8);
        gpsCard.addView(checkpointButton, checkpointLp);
        checkpointButton.setOnTouchListener((view, event) -> {
            if (event.getAction() == MotionEvent.ACTION_DOWN) {
                if (service == null || !service.isActive()) {
                    Toast.makeText(this, "Start GPS tracking before checkpoint capture", Toast.LENGTH_SHORT).show();
                } else if (service.beginCheckpointCapture()) {
                    checkpointButton.setText("Keep holding still for 30 seconds");
                }
                return true;
            }
            if (event.getAction() == MotionEvent.ACTION_UP || event.getAction() == MotionEvent.ACTION_CANCEL) {
                String result = service == null ? "Tracking stopped" : service.finishCheckpointCapture();
                checkpointButton.setText("Hold still 30s · checkpoint");
                Toast.makeText(this, result, Toast.LENGTH_LONG).show();
                if (service != null) recordsValue.setText(Long.toString(service.getRecordCount()));
                if (event.getAction() == MotionEvent.ACTION_UP) view.performClick();
                return true;
            }
            return true;
        });
        skeletonLong = skeletonBar(0.72f);
        skeletonShort = skeletonBar(0.46f);
        gpsCard.addView(skeletonLong);
        LinearLayout.LayoutParams skeletonShortLp = params(-1, dp(7));
        skeletonShortLp.topMargin = dp(6);
        gpsCard.addView(skeletonShort, skeletonShortLp);
        View divider = new View(this);
        divider.setBackgroundColor(getColor(R.color.tw_border));
        LinearLayout.LayoutParams dividerLp = params(-1, dp(1));
        dividerLp.topMargin = dp(12);
        dividerLp.bottomMargin = dp(10);
        gpsCard.addView(divider, dividerLp);
        LinearLayout metrics = new LinearLayout(this);
        metrics.setOrientation(LinearLayout.HORIZONTAL);
        metrics.setBackground(getDrawable(R.drawable.tw_metrics));
        metrics.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams metricsLp = params(-1, -2);
        metricsLp.topMargin = dp(10);
        metrics.addView(metric("FIX", "—"), new LinearLayout.LayoutParams(0, -2, 1f));
        View metricGap1 = new View(this);
        metrics.addView(metricGap1, new LinearLayout.LayoutParams(dp(10), 1));
        metrics.addView(metric("RECORDS", "0"), new LinearLayout.LayoutParams(0, -2, 1f));
        View metricGap2 = new View(this);
        metrics.addView(metricGap2, new LinearLayout.LayoutParams(dp(10), 1));
        metrics.addView(metric("TAGGED", "TEST"), new LinearLayout.LayoutParams(0, -2, 1f));
        fixValue = (TextView) ((LinearLayout) metrics.getChildAt(0)).getChildAt(1);
        recordsValue = (TextView) ((LinearLayout) metrics.getChildAt(2)).getChildAt(1);
        taggedValue = (TextView) ((LinearLayout) metrics.getChildAt(4)).getChildAt(1);
        gpsCard.addView(metrics, metricsLp);
        safetyView = text("", 14, GREEN, true);
        LinearLayout.LayoutParams safetyLp = params(-1, -2);
        safetyLp.topMargin = dp(10);
        gpsCard.addView(safetyView, safetyLp);
        safetyView.setVisibility(View.GONE);
        cancelSosButton = button("Cancel SOS", R.drawable.tw_button_ghost);
        LinearLayout.LayoutParams cancelSosLp = params(-1, -2);
        cancelSosLp.topMargin = dp(8);
        gpsCard.addView(cancelSosButton, cancelSosLp);
        cancelSosButton.setVisibility(View.GONE);
        cancelSosButton.setOnClickListener(v -> confirmCancelSos());
        addBlock(page, gpsCard);

        nodeCard = card();
        TextView nodeLabel = label("HIKER NODE ID");
        nodeField = field("Node ID from the dashboard, e.g. N1", false);
        nodeField.setText(prefs.getString("node_id", ""));
        nodeLabel.setLabelFor(nodeField.getId());
        nodeCard.addView(nodeLabel);
        nodeCard.addView(nodeField);
        nodeErrorView = text("Enter your ID to continue.", 13, ERROR_TEXT, false);
        LinearLayout.LayoutParams nodeErrorLp = params(-1, -2);
        nodeErrorLp.topMargin = dp(4);
        nodeCard.addView(nodeErrorView, nodeErrorLp);
        nodeField.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { updateNodeIdState(false); }
            @Override public void afterTextChanged(Editable s) { }
        });
        addBlock(page, nodeCard);

        LinearLayout linkCard = card();
        TextView linkLabel = label("ESP32 TRANSPORT");
        designSpinner = new Spinner(this);
        designSpinner.setId(View.generateViewId());
        designSpinner.setMinimumHeight(dp(48));
        designSpinner.setPopupBackgroundDrawable(getDrawable(R.drawable.tw_card));
        linkLabel.setLabelFor(designSpinner.getId());
        String[] transportTypes = {"Bluetooth Classic SPP", "USB serial", "Simulated (TEST only)"};
        ArrayAdapter<String> transportAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, transportTypes);
        transportAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        designSpinner.setAdapter(transportAdapter);
        suppressDesignCallback = true;
        designSpinner.setSelection(transportManager.getSelectedType().ordinal());
        suppressDesignCallback = false;
        designSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                if (suppressDesignCallback || position < 0 || position >= TransportType.values().length) return;
                transportManager.selectType(TransportType.values()[position]);
                refreshTransportDevices();
                updateTransportActionButton();
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });
        deviceSpinner = new Spinner(this);
        deviceSpinner.setId(View.generateViewId());
        deviceSpinner.setMinimumHeight(dp(48));
        deviceSpinner.setPopupBackgroundDrawable(getDrawable(R.drawable.tw_card));
        deviceArrayAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, transportDeviceLabels);
        deviceArrayAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        deviceSpinner.setAdapter(deviceArrayAdapter);
        deviceSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                if (!suppressDeviceCallback) selectedDeviceIndex = position;
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { selectedDeviceIndex = -1; }
        });
        Switch checkpointInUseSwitch = new Switch(this);
        checkpointInUseSwitch.setText("Checkpoint in use");
        checkpointInUseSwitch.setTextColor(TEXT);
        checkpointInUseSwitch.setTextSize(14);
        checkpointInUseSwitch.setChecked(transportManager.isCheckpointInUse());
        checkpointInUseSwitch.setOnCheckedChangeListener((buttonView, checked) ->
                transportManager.setCheckpointInUse(checked));
        linkCard.addView(checkpointInUseSwitch, params(-1, -2));
        TextView checkpointUseHint = text("Turn ON if a checkpoint relays your uplinks.", 12, MUTED, false);
        linkCard.addView(checkpointUseHint, params(-1, -2));
        TextView checkpointTimeoutHint = text(
                "On: 4 s relayed reply window. Off: 2 s direct reply window.", 12, MUTED, false);
        linkCard.addView(checkpointTimeoutHint, params(-1, -2));
        LinearLayout transportButtons = new LinearLayout(this);
        transportButtons.setOrientation(LinearLayout.HORIZONTAL);
        pairDeviceButton = button("Pair device", R.drawable.tw_button_ghost);
        pairDeviceButton.setOnClickListener(v -> startActivity(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)));
        transportActionButton = button("Connect", R.drawable.tw_button_primary);
        transportActionButton.setOnClickListener(v -> toggleEsp32Connection());
        LinearLayout.LayoutParams pairLp = new LinearLayout.LayoutParams(0, -2, 1f);
        pairLp.rightMargin = dp(6);
        transportButtons.addView(pairDeviceButton, pairLp);
        LinearLayout.LayoutParams connectLp = new LinearLayout.LayoutParams(0, -2, 1f);
        connectLp.leftMargin = dp(6);
        transportButtons.addView(transportActionButton, connectLp);
        linkCard.addView(linkLabel);
        linkCard.addView(designSpinner);
        linkCard.addView(deviceSpinner);
        linkCard.addView(transportButtons);
        addBlock(page, linkCard);

        LinearLayout inactivityCard = card();
        TextView inactivityLabel = label("INACTIVITY CHECK · METERS");
        movementThresholdField = field("Set a threshold to enable", true);
        inactivityLabel.setLabelFor(movementThresholdField.getId());
        movementThresholdField.setText(prefs.contains("movement_threshold_meters")
                ? Float.toString(prefs.getFloat("movement_threshold_meters", 0f)) : "");
        inactivityCard.addView(inactivityLabel);
        inactivityCard.addView(movementThresholdField);
        Switch keepCpuAwakeSwitch = new Switch(this);
        keepCpuAwakeSwitch.setText("Keep CPU awake while tracking");
        keepCpuAwakeSwitch.setTextColor(TEXT);
        keepCpuAwakeSwitch.setTextSize(14);
        keepCpuAwakeSwitch.setChecked(prefs.getBoolean("keep_cpu_awake", true));
        keepCpuAwakeSwitch.setOnCheckedChangeListener((buttonView, checked) -> {
            prefs.edit().putBoolean("keep_cpu_awake", checked).apply();
            if (service != null) service.setKeepCpuAwake(checked);
        });
        inactivityCard.addView(keepCpuAwakeSwitch, params(-1, -2));
        TextView keepCpuAwakeHint = text("On: steadier GPS and Bluetooth with the screen off, uses more battery. Off: saves battery, but some phones may pause tracking.", 12, MUTED, false);
        LinearLayout.LayoutParams keepCpuAwakeHintLp = params(-1, -2);
        keepCpuAwakeHintLp.topMargin = dp(2);
        inactivityCard.addView(keepCpuAwakeHint, keepCpuAwakeHintLp);
        TextView stillnessLabel = label("MINUTES BEFORE ARE YOU OK?");
        inactivityStillnessField = field("30", false);
        inactivityStillnessField.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        inactivityStillnessField.setText(Integer.toString(prefs.getInt("inactivity_stillness_minutes", 30)));
        stillnessLabel.setLabelFor(inactivityStillnessField.getId());
        inactivityCard.addView(stillnessLabel);
        inactivityCard.addView(inactivityStillnessField);
        TextView responseLabel = label("SECONDS TO RESPOND");
        inactivityResponseField = field("15", false);
        inactivityResponseField.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        inactivityResponseField.setText(Integer.toString(prefs.getInt("inactivity_response_seconds", 15)));
        responseLabel.setLabelFor(inactivityResponseField.getId());
        inactivityCard.addView(responseLabel);
        inactivityCard.addView(inactivityResponseField);
        TextView inactivityHint = text("Leave distance blank to disable the inactivity check.", 12, MUTED, false);
        LinearLayout.LayoutParams inactivityHintLp = params(-1, -2);
        inactivityHintLp.topMargin = dp(3);
        inactivityCard.addView(inactivityHint, inactivityHintLp);
        thresholdErrorView = text("Enter a positive distance in meters.", 13, ERROR_TEXT, false);
        LinearLayout.LayoutParams thresholdErrorLp = params(-1, -2);
        thresholdErrorLp.topMargin = dp(3);
        inactivityCard.addView(thresholdErrorView, thresholdErrorLp);
        thresholdErrorView.setVisibility(View.GONE);
        addBlock(page, inactivityCard);

        LinearLayout toolsCard = card();
        toolsCard.addView(label("TOOLS"));
        toolsCard.addView(buildUtilityRow());
        addBlock(page, toolsCard);

        simulationCard = buildSimulatorPanel();

        LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.VERTICAL);
        dock.setPadding(dp(20), dp(4), dp(20), dp(4));
        trackButton = new Button(this, null, 0, R.style.WidgetTrailwatchPrimaryButton);
        trackButton.setAllCaps(false);
        trackButton.setTextSize(16);
        trackButton.setGravity(Gravity.CENTER);
        trackButton.setMinimumHeight(dp(56));
        trackButton.setOnClickListener(v -> {
            boolean active = prefs.getBoolean("tracking_active", false);
            if (!active && !isNodeIdValid()) {
                scrollToNodeId();
                return;
            }
            onTrackPressed();
        });
        dock.addView(trackButton, params(-1, -2));
        trackHelpView = text("Enter your hiker ID below to start", 12, MUTED, false);
        trackHelpView.setSingleLine(true);
        LinearLayout.LayoutParams trackHelpLp = params(-1, -2);
        trackHelpLp.topMargin = dp(2);
        dock.addView(trackHelpView, trackHelpLp);

        FrameLayout sosFrame = new FrameLayout(this);
        sosFrame.setBackground(rippleBackground(R.drawable.tw_button_sos, true, 16));
        sosFrame.setMinimumHeight(dp(64));
        sosFrame.setClickable(true);
        sosFrame.setFocusable(true);
        sosFrame.setContentDescription("Hold for SOS. Press and hold for 2 seconds.");
        LinearLayout sosTextBlock = new LinearLayout(this);
        sosTextBlock.setGravity(Gravity.CENTER);
        sosTextBlock.setOrientation(LinearLayout.VERTICAL);
        sosTitleView = text("Hold for SOS", 18, getColor(R.color.tw_on_sos), true);
        sosSubtitleView = text("Press and hold 2 seconds", 13, getColor(R.color.tw_on_sos), false);
        sosTitleView.setGravity(Gravity.CENTER);
        sosSubtitleView.setGravity(Gravity.CENTER);
        sosTextBlock.addView(sosTitleView);
        sosTextBlock.addView(sosSubtitleView);
        FrameLayout.LayoutParams sosTextLp = new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER);
        sosFrame.addView(sosTextBlock, sosTextLp);
        sosProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        sosProgress.setMax(1000);
        sosProgress.setProgress(0);
        sosProgress.setProgressTintList(android.content.res.ColorStateList.valueOf(getColor(R.color.tw_on_sos)));
        sosProgress.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(getColor(R.color.tw_error_border)));
        FrameLayout.LayoutParams progressLp = new FrameLayout.LayoutParams(-1, dp(4), Gravity.BOTTOM);
        progressLp.leftMargin = dp(16);
        progressLp.rightMargin = dp(16);
        progressLp.bottomMargin = dp(8);
        sosFrame.addView(sosProgress, progressLp);
        sosTouchTarget = sosFrame;
        sosTouchTarget.setOnTouchListener(this::onSosTouch);
        sosTouchTarget.setOnLongClickListener(v -> { if (!sosHoldTriggered) { sosHoldTriggered = true; triggerSOS(); } return true; });
        LinearLayout.LayoutParams sosLp = params(-1, -2);
        sosLp.topMargin = dp(4);
        dock.addView(sosFrame, sosLp);

        TextView footer = text("Saved on this phone · delivery not confirmed", 12, MUTED, false);
        footer.setSingleLine(true);
        footer.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams footerLp = params(-1, -2);
        footerLp.topMargin = dp(2);
        dock.addView(footer, footerLp);
        root.addView(dock, params(-1, -2));
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            int topInset;
            int bottomInset;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                topInset = bars.top;
                bottomInset = bars.bottom;
            } else {
                topInset = insets.getSystemWindowInsetTop();
                bottomInset = insets.getSystemWindowInsetBottom();
            }
            page.setPadding(dp(20), dp(16) + topInset, dp(20), dp(16));
            dock.setPadding(dp(20), dp(4), dp(20), dp(4) + bottomInset);
            return insets;
        });

        updateNodeIdState(false);
        updateHardwareStatus();
        updateModeDisplay();
        renderStoredState();
        return root;
    }

    private RadioButton modeOption(String title, int background, String description) {
        RadioButton option = new RadioButton(this);
        option.setId(View.generateViewId());
        option.setText(title);
        option.setTextSize(14);
        option.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        option.setGravity(Gravity.CENTER);
        option.setButtonDrawable((Drawable) null);
        option.setBackground(rippleBackground(background, false, 24));
        option.setPadding(dp(8), 0, dp(8), 0);
        option.setMinHeight(dp(48));
        option.setContentDescription(description);
        option.setTextColor(MUTED);
        return option;
    }

    private LinearLayout card() {
        LinearLayout view = new LinearLayout(this, null, 0, R.style.TrailwatchCard);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setPadding(dp(16), dp(16), dp(16), dp(16));
        view.setBackground(getDrawable(R.drawable.tw_card));
        return view;
    }

    private static final class StatusRowViews {
        final LinearLayout row;
        final View dot;
        final TextView value;

        StatusRowViews(LinearLayout row, View dot, TextView value) {
            this.row = row;
            this.dot = dot;
            this.value = value;
        }
    }

    private StatusRowViews addCompactStatusRow(LinearLayout parent, String labelText) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(2), 0, dp(2));
        View dot = new View(this);
        LinearLayout.LayoutParams dotLp = params(dp(8), dp(8));
        dotLp.rightMargin = dp(8);
        row.addView(dot, dotLp);

        TextView rowLabel = text(labelText, 13, TEXT, true);
        rowLabel.setSingleLine(true);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(dp(76), -2);
        row.addView(rowLabel, labelLp);

        TextView value = text("—", 13, MUTED, false);
        value.setSingleLine(true);
        value.setEllipsize(android.text.TextUtils.TruncateAt.END);
        value.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        row.addView(value, new LinearLayout.LayoutParams(0, -2, 1f));
        parent.addView(row, params(-1, -2));
        setStatusDot(dot, getColor(R.color.tw_disabled_text));
        return new StatusRowViews(row, dot, value);
    }

    private TextView detailLine(String value) {
        TextView view = text(value, 11, MUTED, false);
        view.setGravity(Gravity.TOP);
        return view;
    }

    private void toggleStatusDetails() {
        detailsExpanded = !detailsExpanded;
        if (animationsEnabled() && detailsContainer.getParent() instanceof ViewGroup) {
            AutoTransition transition = new AutoTransition();
            transition.setDuration(240L);
            transition.setInterpolator(UI_EASING);
            TransitionManager.beginDelayedTransition((ViewGroup) detailsContainer.getParent(), transition);
        }
        detailsContainer.setVisibility(detailsExpanded ? View.VISIBLE : View.GONE);
        detailsToggle.setText(detailsExpanded ? "Details  ⌃" : "Details  ⌄");
        detailsToggle.setContentDescription(detailsExpanded
                ? "Hide GPS and permission details" : "Show GPS and permission details");
    }

    private void openAppSettings() {
        Intent intent = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName()));
        startActivity(intent);
    }

    private boolean isNodeIdValid() {
        return nodeField != null && nodeField.getText().toString().trim().matches("[A-Za-z0-9_-]{1,16}");
    }

    private void scrollToNodeId() {
        if (nodeCard != null && homeScrollView != null) {
            homeScrollView.post(() -> homeScrollView.smoothScrollTo(0, nodeCard.getTop()));
        }
        if (nodeField != null) nodeField.requestFocus();
    }

    private boolean animationsEnabled() {
        return Build.VERSION.SDK_INT >= 26 && ValueAnimator.areAnimatorsEnabled();
    }

    private void animateScaleChange(View view) {
        if (view == null || !animationsEnabled() || !view.isLaidOut()) return;
        view.animate().cancel();
        view.setScaleX(0.97f);
        view.setScaleY(0.97f);
        view.animate().scaleX(1f).scaleY(1f).setDuration(240L).setInterpolator(UI_EASING).start();
    }

    private void setTextWithScale(TextView view, String value) {
        if (view == null || view.getText().toString().contentEquals(value)) return;
        if (!animationsEnabled() || !view.isLaidOut()) {
            view.setText(value);
            return;
        }
        view.animate().cancel();
        view.setScaleX(0.98f);
        view.setScaleY(0.98f);
        view.setText(value);
        view.animate().scaleX(1f).scaleY(1f).setDuration(240L).setInterpolator(UI_EASING).start();
    }

    private void setStatusDot(View dot, int color) {
        if (dot == null) return;
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(color);
        dot.setBackground(circle);
    }

    private Drawable rippleBackground(int drawableId, boolean sos, int radiusDp) {
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.RECTANGLE);
        mask.setColor(android.graphics.Color.WHITE);
        mask.setCornerRadius(dp(radiusDp));
        int rippleColor = getColor(sos ? R.color.tw_ripple_on_sos : R.color.tw_ripple);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), getDrawable(drawableId), mask);
    }

    private TextView label(String value) {
        TextView view = text(value, 11, MUTED, true);
        view.setTextAppearance(R.style.TrailwatchLabel);
        view.setTextColor(MUTED);
        view.setLetterSpacing(0.09f);
        LinearLayout.LayoutParams lp = params(-1, -2);
        lp.bottomMargin = dp(4);
        view.setLayoutParams(lp);
        return view;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        if (size >= 33) view.setTextAppearance(R.style.TextAppearanceTrailwatchScreenTitle);
        else if (size >= 24) view.setTextAppearance(R.style.TextAppearanceTrailwatchCardTitle);
        else if (size >= 21) view.setTextAppearance(R.style.TextAppearanceTrailwatchHeader);
        else if (size >= 16) view.setTextAppearance(R.style.TextAppearanceTrailwatchBody);
        else if (size >= 13) view.setTextAppearance(R.style.TextAppearanceTrailwatchCaption);
        else view.setTextAppearance(R.style.TextAppearanceTrailwatchLabel);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(android.graphics.Typeface.create(bold ? "sans-serif-medium" : "sans-serif",
                android.graphics.Typeface.NORMAL));
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private EditText field(String hint, boolean decimal) {
        EditText view = new EditText(this, null, 0, R.style.WidgetTrailwatchField);
        view.setId(View.generateViewId());
        view.setSingleLine(true);
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        view.setClickable(true);
        view.setShowSoftInputOnFocus(true);
        view.setInputType(decimal
                ? android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                : android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        view.setTextSize(16);
        view.setTextColor(TEXT);
        view.setHintTextColor(HINT);
        view.setHint(hint);
        view.setMinHeight(dp(48));
        view.setPadding(dp(12), 0, dp(12), 0);
        view.setBackground(getDrawable(R.drawable.tw_field));
        if (decimal) {
            view.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                    | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        }
        return view;
    }

    private LinearLayout metric(String title, String value) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView heading = label(title);
        heading.setLetterSpacing(0.08f);
        box.addView(heading);
        TextView data = text(value, 16, TEXT, true);
        data.setSingleLine(true);
        box.addView(data);
        return box;
    }

    private View skeletonBar(float fraction) {
        View bar = new View(this);
        bar.setBackground(getDrawable(R.drawable.tw_skeleton));
        float density = getResources().getDisplayMetrics().density;
        int screenDp = (int) (getResources().getDisplayMetrics().widthPixels / density);
        int width = Math.max(dp(72), dp(screenDp - 40 - 28) * Math.round(fraction * 100f) / 100);
        bar.setLayoutParams(params(width, dp(7)));
        bar.setVisibility(View.GONE);
        return bar;
    }

    private void addBlock(LinearLayout parent, View child) {
        LinearLayout.LayoutParams lp = params(-1, -2);
        lp.topMargin = dp(16);
        parent.addView(child, lp);
    }

    private LinearLayout buildLocationErrorCard() {
        LinearLayout card = card();
        card.setBackground(getDrawable(R.drawable.tw_strip_error));
        TextView title = label("LOCATION ERROR");
        title.setTextColor(ERROR);
        card.addView(title);
        card.addView(text("Location is off", 22, TEXT, true));
        locationErrorMessage = text("Allow location, including in the background, so tracking continues with the screen off.", 14, ERROR_TEXT, false);
        LinearLayout.LayoutParams messageLp = params(-1, -2);
        messageLp.topMargin = dp(4);
        card.addView(locationErrorMessage, messageLp);
        Button settings = button("Open settings", R.drawable.tw_button_ghost);
        settings.setOnClickListener(v -> {
            Intent intent = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        });
        LinearLayout.LayoutParams buttonLp = params(-1, -2);
        buttonLp.topMargin = dp(8);
        card.addView(settings, buttonLp);
        return card;
    }

    private LinearLayout buildSosErrorCard() {
        LinearLayout card = card();
        card.setBackground(getDrawable(R.drawable.tw_strip_error));
        TextView title = label("SOS NOT SENT");
        title.setTextColor(ERROR);
        card.addView(title);
        card.addView(text("SOS saved on this phone, not sent. Use your normal emergency procedure.", 14, ERROR_TEXT, false));
        return card;
    }

    private LinearLayout buildUtilityRow() {
        LinearLayout group = new LinearLayout(this);
        group.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        simulatorButton = button("Simulator", R.drawable.tw_button_ghost);
        simulatorButton.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_simulator, 0, 0, 0);
        simulatorButton.setCompoundDrawablePadding(dp(8));
        simulatorButton.setOnClickListener(v -> openSimulatorPanel());
        LinearLayout.LayoutParams simLp = new LinearLayout.LayoutParams(0, -2, 1f);
        simLp.rightMargin = dp(6);
        row.addView(simulatorButton, simLp);
        exportButton = button("Export log", R.drawable.tw_button_ghost);
        exportButton.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_export, 0, 0, 0);
        exportButton.setCompoundDrawablePadding(dp(8));
        exportButton.setOnClickListener(v -> exportLog());
        LinearLayout.LayoutParams exportLp = new LinearLayout.LayoutParams(0, -2, 1f);
        exportLp.leftMargin = dp(6);
        row.addView(exportButton, exportLp);
        group.addView(row, params(-1, -2));
        clearLogsButton = button("Clear logs", R.drawable.tw_button_ghost);
        clearLogsButton.setOnClickListener(v -> confirmClearLogs());
        LinearLayout.LayoutParams clearLp = params(-1, -2);
        clearLp.topMargin = dp(8);
        group.addView(clearLogsButton, clearLp);
        return group;
    }

    private Button button(String title, int background) {
        int style = background == R.drawable.tw_button_ghost
                ? R.style.WidgetTrailwatchGhostButton : R.style.WidgetTrailwatchButton;
        Button view = new Button(this, null, 0, style);
        view.setAllCaps(false);
        view.setText(title);
        view.setTextSize(14);
        view.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        view.setTextColor(background == R.drawable.tw_button_primary ? getColor(R.color.tw_on_primary) : TEXT);
        view.setGravity(Gravity.CENTER);
        view.setBackground(rippleBackground(background, false, 16));
        view.setMinimumHeight(dp(48));
        view.setMinHeight(dp(48));
        view.setPadding(dp(10), 0, dp(10), 0);
        view.setStateListAnimator(null);
        return view;
    }

    private LinearLayout buildSimulatorPanel() {
        LinearLayout panel = card();
        panel.addView(text("Hardware-free simulation, local only, never sends to ESP32", 18, TEXT, true));
        TextView description = text("Use these controls to try phone alerts before the board is available. Simulated flags stay separate from real phone state.", 14, MUTED, false);
        LinearLayout.LayoutParams descriptionLp = params(-1, -2);
        descriptionLp.topMargin = dp(6);
        panel.addView(description, descriptionLp);
        addSimulationButton(panel, "Simulate OFF TRAIL alert", () -> simulateDownlink(HikerDownlink.Type.ALERT));
        addSimulationButton(panel, "Simulate STORM - TURN BACK", () -> simulateDownlink(HikerDownlink.Type.STORM_TURN_BACK));
        addSimulationButton(panel, "Simulate SOS RECEIVED", () -> simulateDownlink(HikerDownlink.Type.SOS_RECEIVED));
        addSimulationButton(panel, "Simulate 3 missed replies → LINK LOST", this::simulateThreeMissedReplies);
        addSimulationButton(panel, "Simulate reply restored", () -> simulationState.onReplySlotClosed(true));
        addSimulationButton(panel, "Simulate battery below 20%", () -> simulationState.onBatteryPercent(19));
        addSimulationButton(panel, "Simulate ARE YOU OK? prompt", this::simulateInactivityPrompt);
        addSimulationButton(panel, "Reset simulated alerts", this::resetSimulationState);
        panel.addView(text("Simulated link · runs the real service path, no real board", 14, MUTED, false));
        addSimulationButton(panel, "Connect simulated link", this::connectSimulatedLink);
        addSimulationButton(panel, "Disconnect simulated link", this::disconnectSimulatedLink);
        addSimulationButton(panel, "Send simulated ACK", this::sendSimulatedAck);
        addSimulationButton(panel, "Miss reply slot", () -> closeSimulatedReplySlot(false));
        addSimulationButton(panel, "Receive reply slot", () -> closeSimulatedReplySlot(true));
        return panel;
    }

    private void openSimulatorPanel() {
        if (!prefs.getBoolean("test_mode", true)) return;
        ViewGroup oldParent = (ViewGroup) simulationCard.getParent();
        if (oldParent != null) oldParent.removeView(simulationCard);
        ScrollView content = new ScrollView(this);
        content.setFillViewport(true);
        content.setPadding(dp(16), dp(8), dp(16), dp(8));
        content.addView(simulationCard);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Simulator")
                .setView(content)
                .setPositiveButton("Done", null)
                .create();
        dialog.setOnDismissListener(ignored -> {
            ViewGroup parent = (ViewGroup) simulationCard.getParent();
            if (parent != null) parent.removeView(simulationCard);
        });
        dialog.show();
    }

    private void updateNodeIdState(boolean showInvalid) {
        if (nodeField == null) return;
        String value = nodeField.getText().toString().trim();
        boolean valid = value.matches("[A-Za-z0-9_-]{1,16}");
        boolean active = prefs != null && prefs.getBoolean("tracking_active", false);
        if (valid) {
            nodeErrorView.setVisibility(View.GONE);
            nodeField.setBackground(getDrawable(R.drawable.tw_field));
        } else {
            nodeErrorView.setText(value.isEmpty() ? "Enter your ID to continue." : "Use 1–16 letters, numbers, _ or -.");
            nodeErrorView.setVisibility(View.VISIBLE);
            nodeField.setBackground(getDrawable(R.drawable.tw_field_error));
        }
        if (trackButton != null) updateTrackButton(active);
    }

    private void updateConnectionStrip() {
        if (connectionStripText == null) return;
        boolean testMode = prefs.getBoolean("test_mode", true);
        boolean connected = transportManager != null && transportManager.isConnected();
        boolean simulated = connected && transportManager.isSimulated();
        String message;
        if (!connected) {
            message = testMode
                    ? "Radio link not set up. GPS/SOS stay on phone."
                    : "LIVE · no ESP32 link · delivery not confirmed";
        } else if (simulated) {
            message = "SIMULATED link · no real ESP32 · delivery not confirmed";
        } else {
            String transportName = transportManager.getSelectedType() == TransportType.BLUETOOTH
                    ? "Bluetooth" : "USB";
            message = (testMode ? "" : "LIVE · ") + transportName
                    + " link connected · delivery not confirmed";
        }
        setTextWithScale(connectionStripText, message);
    }

    private void showLocationError(String message) {
        if (locationErrorCard == null) return;
        locationErrorMessage.setText(message == null ? "Permission is needed for this feature. Open app settings to change it." : message);
        locationErrorCard.setVisibility(View.VISIBLE);
        locationErrorCard.setContentDescription(message == null ? "Permission required" : message);
    }

    private boolean onSosTouch(View view, MotionEvent event) {
        if (event.getAction() == MotionEvent.ACTION_DOWN) {
            sosHoldTriggered = false;
            sosTitleView.setText("Keep holding SOS");
            sosSubtitleView.setText("Hold until the bar completes");
            startSosProgress();
            mainHandler.postDelayed(sosHoldAction, 2000L);
            return true;
        }
        if (event.getAction() == MotionEvent.ACTION_UP || event.getAction() == MotionEvent.ACTION_CANCEL) {
            mainHandler.removeCallbacks(sosHoldAction);
            if (sosProgressTimer != null) sosProgressTimer.cancel();
            sosProgress.setProgress(0);
            if (!sosHoldTriggered) {
                sosTitleView.setText("Hold for SOS");
                sosSubtitleView.setText("Press and hold 2 seconds");
                if (event.getAction() == MotionEvent.ACTION_UP) Toast.makeText(this, "Keep holding the SOS button for 2 seconds", Toast.LENGTH_SHORT).show();
            } else {
                sosTitleView.setText("SOS saved");
                sosSubtitleView.setText("Hold again · 2 seconds");
            }
            return true;
        }
        return true;
    }

    private void startSosProgress() {
        if (sosProgressTimer != null) sosProgressTimer.cancel();
        sosProgress.setProgress(0);
        sosProgressTimer = new CountDownTimer(2000L, 40L) {
            @Override public void onTick(long remaining) {
                sosProgress.setProgress((int) ((2000L - remaining) * 1000L / 2000L));
            }
            @Override public void onFinish() { sosProgress.setProgress(1000); }
        }.start();
    }

    private void triggerSOS() {
        String nodeId = nodeField.getText().toString().trim();
        if (!nodeId.matches("[A-Za-z0-9_-]{1,16}")) {
            updateNodeIdState(true);
            sosTitleView.setText("Hold for SOS");
            sosSubtitleView.setText("Enter your hiker ID first");
            return;
        }
        prefs.edit().putString("node_id", nodeId).putBoolean("flag_emergency", true).apply();
        cancelSosButton.setVisibility(View.VISIBLE);
        if (service != null) {
            service.requestManualSOS();
            if (!service.isTransportConnected() || service.isTransportSimulated()) sosErrorCard.setVisibility(View.VISIBLE);
        } else {
            appendLocalEvent("SOS_PENDING", "Manual SOS requested · not sent to an ESP32", true);
            AlertFeedback.alert(this, "SOS_PENDING");
            safetyView.setText("SOS NOT SENT · saved on this phone");
            safetyView.setVisibility(View.VISIBLE);
            sosErrorCard.setVisibility(View.VISIBLE);
            new AlertDialog.Builder(this)
                    .setTitle("SOS saved on this phone")
                    .setMessage("SOS saved on this phone, not sent. Use your normal emergency procedure.")
                    .setPositiveButton("Understood", null)
                    .show();
        }
    }

    private void confirmCancelSos() {
        new AlertDialog.Builder(this)
                .setTitle("Cancel SOS?")
                .setMessage("Clear the emergency flag stored on this phone? Delivery is still unconfirmed.")
                .setNegativeButton("Keep SOS", null)
                .setPositiveButton("Cancel SOS", (dialog, which) -> cancelSos())
                .show();
    }

    private void cancelSos() {
        String message = "SOS cancelled on this phone · delivery not confirmed";
        if (service != null) {
            service.cancelEmergency();
        } else {
            prefs.edit().putBoolean("flag_emergency", false)
                    .putString("last_event_type", "SOS_CANCELLED")
                    .putString("last_event_message", message)
                    .apply();
            appendLocalEvent("SOS_CANCELLED", message, false);
            safetyView.setText(message);
            safetyView.setTextColor(GREEN);
            safetyView.setVisibility(View.VISIBLE);
        }
        cancelSosButton.setVisibility(View.GONE);
        sosErrorCard.setVisibility(View.GONE);
    }

    private void onTrackPressed() {
        if (prefs.getBoolean("tracking_active", false)) {
            if (service != null) service.stopTracking();
            else stopService(new Intent(this, LocationTrackingService.class));
            prefs.edit().putBoolean("tracking_active", false).apply();
            renderStoredState();
            return;
        }
        String nodeId = nodeField.getText().toString().trim();
        if (!nodeId.matches("[A-Za-z0-9_-]{1,16}")) {
            updateNodeIdState(true);
            return;
        }
        if (!saveInactivitySettings()) return;
        prefs.edit().putString("node_id", nodeId).apply();
        requestedStart = true;
        maybePromptBatteryOptimization(() -> showPreTrackingChecklist(
                () -> requestForegroundLocationWithExplanation()));
    }

    private void showPreTrackingChecklist(Runnable onContinue) {
        LocationManager manager = (LocationManager) getSystemService(LOCATION_SERVICE);
        boolean locationOn;
        if (Build.VERSION.SDK_INT >= 28 && manager != null) locationOn = manager.isLocationEnabled();
        else locationOn = manager != null && (manager.isProviderEnabled(LocationManager.GPS_PROVIDER)
                || manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER));
        boolean precise = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        boolean gpsEnabled = manager != null && manager.isProviderEnabled(LocationManager.GPS_PROVIDER);
        android.os.PowerManager power = (android.os.PowerManager) getSystemService(POWER_SERVICE);
        boolean batteryExempt = Build.VERSION.SDK_INT < 23 || (power != null && power.isIgnoringBatteryOptimizations(getPackageName()));
        android.app.NotificationManager notifications = getSystemService(android.app.NotificationManager.class);
        boolean notificationsAllowed = (Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
                && notifications != null && notifications.areNotificationsEnabled();

        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(dp(20), dp(8), dp(20), dp(4));
        addChecklistRow(rows, "Location services", locationOn, android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS);
        addChecklistRow(rows, "Precise location permission", precise, android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        addChecklistRow(rows, "GPS provider", gpsEnabled, android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS);
        addChecklistRow(rows, "Battery optimization exemption", batteryExempt, "battery_settings");
        addChecklistRow(rows, "Notifications allowed", notificationsAllowed, "notifications");
        requestedStart = true;
        new AlertDialog.Builder(this).setTitle("Pre-tracking checklist")
                .setMessage("These settings are recommendations. You can continue if a row is not ready.")
                .setView(rows)
                .setNegativeButton("Cancel", (dialog, which) -> requestedStart = false)
                .setPositiveButton("Start anyway", (dialog, which) -> onContinue.run())
                .show();
    }

    private void addChecklistRow(LinearLayout parent, String title, boolean ready, String settingsAction) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView status = text(title + " · " + (ready ? "READY" : "NEEDS ATTENTION"), 13,
                ready ? GREEN : AMBER, false);
        row.addView(status, new LinearLayout.LayoutParams(0, -2, 1f));
        if (!ready) {
            Button open = button("Settings", R.drawable.tw_button_ghost);
            open.setOnClickListener(view -> {
                Intent intent;
                if ("battery_settings".equals(settingsAction)) {
                    openBatterySettings();
                    return;
                } else if ("notifications".equals(settingsAction)) {
                    intent = new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, getPackageName());
                } else if (android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS.equals(settingsAction)) {
                    intent = new Intent(settingsAction, Uri.parse("package:" + getPackageName()));
                } else {
                    intent = new Intent(settingsAction);
                }
                try { startActivity(intent); } catch (RuntimeException ignored) {
                    Toast.makeText(this, "Open Trailwatch in system settings", Toast.LENGTH_SHORT).show();
                }
            });
            row.addView(open, params(-2, -2));
        }
        LinearLayout.LayoutParams rowLp = params(-1, -2);
        rowLp.bottomMargin = dp(4);
        parent.addView(row, rowLp);
    }

    private boolean saveInactivitySettings() {
        if (!saveMovementThreshold()) return false;
        try {
            int stillnessMinutes = Integer.parseInt(inactivityStillnessField.getText().toString().trim());
            int responseSeconds = Integer.parseInt(inactivityResponseField.getText().toString().trim());
            if (stillnessMinutes <= 0 || responseSeconds <= 0) throw new NumberFormatException();
            prefs.edit()
                    .putInt("inactivity_stillness_minutes", stillnessMinutes)
                    .putInt("inactivity_response_seconds", responseSeconds)
                    .apply();
        } catch (NumberFormatException e) {
            inactivityStillnessField.setBackground(getDrawable(R.drawable.tw_field_error));
            inactivityResponseField.setBackground(getDrawable(R.drawable.tw_field_error));
            thresholdErrorView.setText("Enter positive whole-minute and whole-second values.");
            thresholdErrorView.setVisibility(View.VISIBLE);
            return false;
        }
        inactivityStillnessField.setBackground(getDrawable(R.drawable.tw_field));
        inactivityResponseField.setBackground(getDrawable(R.drawable.tw_field));
        thresholdErrorView.setText("Enter a positive distance in meters.");
        thresholdErrorView.setVisibility(View.GONE);
        return true;
    }

    private boolean saveMovementThreshold() {
        String raw = movementThresholdField.getText().toString().trim();
        if (raw.isEmpty()) {
            prefs.edit().remove("movement_threshold_meters").apply();
            movementThresholdField.setBackground(getDrawable(R.drawable.tw_field));
            thresholdErrorView.setVisibility(View.GONE);
            return true;
        }
        try {
            float value = Float.parseFloat(raw);
            if (!Float.isFinite(value) || value <= 0f) throw new NumberFormatException();
            prefs.edit().putFloat("movement_threshold_meters", value).apply();
        } catch (NumberFormatException e) {
            movementThresholdField.setBackground(getDrawable(R.drawable.tw_field_error));
            thresholdErrorView.setVisibility(View.VISIBLE);
            return false;
        }
        movementThresholdField.setBackground(getDrawable(R.drawable.tw_field));
        thresholdErrorView.setText("Enter a positive distance in meters.");
        thresholdErrorView.setVisibility(View.GONE);
        return true;
    }

    private void startTrackingService(String nodeId) {
        android.location.LocationManager locationManager =
                (android.location.LocationManager) getSystemService(LOCATION_SERVICE);
        if (locationManager == null || !locationManager.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER)) {
            prefs.edit().putBoolean("tracking_active", false).apply();
            showLocationError("Turn on Location / GPS");
            updateTrackButton(false);
            return;
        }
        locationErrorCard.setVisibility(View.GONE);
        hasQualifyingFix = false;
        Intent intent = new Intent(this, LocationTrackingService.class).putExtra("node_id", nodeId);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent); else startService(intent);
        bindToTrackingService();
        showLoadingState();
    }

    private void bindToTrackingService() {
        if (bound) return;
        bound = bindService(new Intent(this, LocationTrackingService.class), connection, Context.BIND_AUTO_CREATE);
    }

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((LocationTrackingService.LocalBinder) binder).getService();
            service.setTestMode(prefs.getBoolean("test_mode", true));
            service.setListener(new LocationTrackingService.Listener() {
                @Override public void onSample(GpsSample sample, long records) { showSample(sample, records); }
                @Override public void onGpsFix(Location location, Integer satellites, long records) {
                    lastFixTimeMillis = System.currentTimeMillis();
                    Log.d("TrailwatchStatus", "GPS fix provider=" + location.getProvider() + " accuracyMeters=" + (location.hasAccuracy() ? location.getAccuracy() : "unknown") + " satellites=" + satellites + " samples=" + records);
                    updateGpsStatus(location, satellites, records);
                    updateGpsPositionDisplay();
                }
                @Override public void onBatteryUpdate(int percent, boolean charging, long updatedAtMillis) {
                    phoneBatteryPercent = percent;
                    phoneCharging = charging;
                    batteryUpdatedAtMillis = updatedAtMillis;
                    Log.d("TrailwatchStatus", "Battery update percent=" + percent + " charging=" + charging);
                    updateBatteryStatus();
                }
                @Override public void onStatus(String message, boolean active) {
                    trackingServiceRunning = active;
                    if (active && service != null) {
                        trackingStartedAtMillis = service.getTrackingStartedAtMillis();
                        lastFixTimeMillis = service.getLastGpsFixTimeMillis();
                    }
                    updateGpsStatus();
                    if (!active && service.isTransportSimulated()) service.installTransport(null, PhoneLinkDesign.BLE);
                    if (active) {
                        showLoadingState();
                        locationErrorCard.setVisibility(View.GONE);
                    } else {
                        stateView.setText("Not tracking");
                        gpsSpinner.setVisibility(View.GONE);
                        skeletonLong.setVisibility(View.GONE);
                        skeletonShort.setVisibility(View.GONE);
                        gpsView.setText(new LocalSampleStore(MainActivity.this).getRecordCount() == 0
                                ? "No records yet" : "Records saved on this phone");
                        if (isLocationError(message)) {
                            showLocationError(message);
                        }
                    }
                    updateTrackButton(prefs.getBoolean("tracking_active", false));
                    nodeField.setEnabled(!active);
                    movementThresholdField.setEnabled(!active);
                    inactivityStillnessField.setEnabled(!active);
                    inactivityResponseField.setEnabled(!active);
                    updateModeDisplay();
                }
                @Override public void onSafetyEvent(String type, String message, boolean urgent, HikerFlags flags) {
                    if ("STATE".equals(type) && "No active phone warning".equals(message)) {
                        safetyView.setVisibility(View.GONE);
                        return;
                    }
                    safetyView.setText(message);
                    safetyView.setVisibility(View.VISIBLE);
                    safetyView.setTextColor(urgent ? ERROR : flags.lowBattery ? AMBER : GREEN);
                    if ("SOS_PENDING".equals(type)) {
                        cancelSosButton.setVisibility(View.VISIBLE);
                        if (!service.isTransportConnected() || service.isTransportSimulated()) sosErrorCard.setVisibility(View.VISIBLE);
                    } else if ("SOS_CANCELLED".equals(type)) {
                        cancelSosButton.setVisibility(View.GONE);
                        sosErrorCard.setVisibility(View.GONE);
                    }
                    updateHardwareStatus();
                    if ("OFF_TRAIL".equals(type) || "STORM_TURN_BACK".equals(type) || "SOS_RECEIVED".equals(type)) showSafetyDialog(message);
                }
                @Override public void onInactivityPrompt(long seconds) { showInactivityPrompt(seconds); }
            });
            recordsValue.setText(Long.toString(service.getRecordCount()));
            updateTrackButton(service.isActive());
            movementThresholdField.setEnabled(!service.isActive());
            inactivityStillnessField.setEnabled(!service.isActive());
            inactivityResponseField.setEnabled(!service.isActive());
            updateHardwareStatus();
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            if (service != null && service.isTransportSimulated()) service.installTransport(null, PhoneLinkDesign.BLE);
            service = null;
            updateHardwareStatus();
        }
    };

    private void showSample(GpsSample s, long records) {
        recordsValue.setText(Long.toString(records));
        sessionSampleCount = records;
        updateGpsStatus();
        if (s.estimated) {
            latestEstimatedSample = s;
            lastEstimatedFixTimeMillis = System.currentTimeMillis();
            updateGpsPositionDisplay();
            return;
        }

        latestGpsSample = s;
        String accuracy = s.accuracyMeters == null ? "Unknown" : String.format(Locale.US, "%.1f m", s.accuracyMeters);
        String quality = s.quality;
        if (s.stale) quality += " · stale";
        if (s.mock) quality += " · mock";
        String sats = s.satellitesUsed == null ? "Sats —" : s.satellitesUsed + " sats";
        String battery = s.phoneBatteryPercent == null ? "Phone —" : "Phone " + s.phoneBatteryPercent + "%";
        String position;
        boolean weakGps = s.filteredHeld || "DEGRADED".equals(s.filteredQuality)
                || "POOR".equals(s.filteredQuality);
        if (s.filteredLatitude != null && s.filteredLongitude != null) {
            String filteredAccuracy = s.filteredAccuracyM == null ? "—"
                    : String.format(Locale.US, "%.1f m", s.filteredAccuracyM);
            position = String.format(Locale.US, "Filtered %.6f, %.6f · accuracy %s · Raw %.6f, %.6f",
                    s.filteredLatitude, s.filteredLongitude, filteredAccuracy, s.latitude, s.longitude);
            if (s.filteredLocked) position += " · locked";
            if (s.filteredHeld) position += " · held filtered position";
        } else {
            position = String.format(Locale.US, "Filtered — · Raw %.6f, %.6f", s.latitude, s.longitude);
        }
        if (s.qualifiesAsInitialFix()) hasQualifyingFix = true;
        stateView.setText(hasQualifyingFix ? "Tracking" : "Waiting for GPS fix…");
        gpsView.setText((weakGps ? "Weak GPS signal · " : "") + position + " · " + sats + " · " + battery);
        gpsView.setTextColor(MUTED);
        fixValue.setText(quality + " · " + accuracy);
        fixValue.setTextColor(MUTED);
        taggedValue.setText(s.flags != null && s.flags.testMode ? "TEST" : "REAL");
        taggedValue.setTextColor(s.flags != null && s.flags.testMode ? AMBER : GREEN);
        gpsSpinner.setVisibility(hasQualifyingFix ? View.GONE : View.VISIBLE);
        skeletonLong.setVisibility(View.GONE);
        skeletonShort.setVisibility(View.GONE);
        updateGpsPositionDisplay();
    }

    private void updateGpsPositionDisplay() {
        if (!trackingServiceRunning || gpsView == null) return;
        if (stateView != null && "Waiting for GPS fix…".contentEquals(stateView.getText())
                && service != null && service.isNoFixAfter60Seconds()) {
            gpsView.setText(waitingForGpsDetail());
            gpsView.setTextColor(MUTED);
            return;
        }
        long now = System.currentTimeMillis();
        long gpsReference = Math.max(lastFixTimeMillis, trackingStartedAtMillis);
        boolean gpsMissing = gpsReference > 0L && now - gpsReference >= 20_000L;
        boolean fusedFresh = latestEstimatedSample != null && lastEstimatedFixTimeMillis > 0L
                && now - lastEstimatedFixTimeMillis >= 0L && now - lastEstimatedFixTimeMillis <= 15_000L;
        if (gpsMissing && fusedFresh) {
            GpsSample estimate = latestEstimatedSample;
            String accuracy = estimate.estimatedAccuracyM == null ? "unavailable"
                    : String.format(Locale.US, "±%.1f m", estimate.estimatedAccuracyM);
            String message = "No GPS — estimated position (fused; Wi-Fi/mobile network may contribute), accuracy " + accuracy;
            if (estimate.estimatedLatitude != null && estimate.estimatedLongitude != null) {
                message += String.format(Locale.US, " · %.6f, %.6f",
                        estimate.estimatedLatitude, estimate.estimatedLongitude);
            }
            gpsView.setText(message);
            gpsView.setTextColor(AMBER);
            fixValue.setText("ESTIMATED · " + accuracy);
            fixValue.setTextColor(AMBER);
            return;
        }
        if (latestGpsSample != null) {
            GpsSample gps = latestGpsSample;
            String sats = gps.satellitesUsed == null ? "Sats —" : gps.satellitesUsed + " sats";
            String battery = gps.phoneBatteryPercent == null ? "Phone —" : "Phone " + gps.phoneBatteryPercent + "%";
            boolean weakGps = gps.filteredHeld || "DEGRADED".equals(gps.filteredQuality)
                    || "POOR".equals(gps.filteredQuality);
            String position;
            if (gps.filteredLatitude != null && gps.filteredLongitude != null) {
                String filteredAccuracy = gps.filteredAccuracyM == null ? "—"
                        : String.format(Locale.US, "%.1f m", gps.filteredAccuracyM);
                position = String.format(Locale.US, "Filtered %.6f, %.6f · accuracy %s · Raw %.6f, %.6f",
                        gps.filteredLatitude, gps.filteredLongitude, filteredAccuracy, gps.latitude, gps.longitude);
                if (gps.filteredLocked) position += " · locked";
                if (gps.filteredHeld) position += " · held filtered position";
            } else {
                position = String.format(Locale.US, "Filtered — · Raw %.6f, %.6f", gps.latitude, gps.longitude);
            }
            gpsView.setText((weakGps ? "Weak GPS signal · " : "") + position + " · " + sats + " · " + battery);
            gpsView.setTextColor(MUTED);
        }
    }

    private void showInactivityPrompt(long seconds) {
        if (isFinishing()) return;
        if (inactivityDialog != null && inactivityDialog.isShowing()) return;
        inactivityDialog = new AlertDialog.Builder(this)
                .setTitle("ARE YOU OK?")
                .setMessage("No movement has been detected. Respond within " + seconds + " seconds.")
                .setCancelable(false)
                .setPositiveButton("I'm OK", null)
                .create();
        inactivityDialog.setOnShowListener(dialog -> inactivityDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (inactivityCountdown != null) inactivityCountdown.cancel();
            if (service != null) service.respondToInactivityPrompt();
            inactivityDialog.dismiss();
        }));
        inactivityDialog.show();
        inactivityCountdown = new CountDownTimer(Math.max(1L, seconds) * 1000L, 1000L) {
            @Override public void onTick(long remaining) {
                if (inactivityDialog != null && inactivityDialog.isShowing()) {
                    inactivityDialog.setMessage("No movement has been detected. Respond within " + ((remaining + 999L) / 1000L) + " seconds.");
                }
            }
            @Override public void onFinish() {
                if (inactivityDialog != null && inactivityDialog.isShowing()) {
                    inactivityDialog.setMessage("Time expired · emergency flag set");
                    inactivityDialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                }
            }
        }.start();
    }

    private void showSafetyDialog(String message) {
        showSafetyDialog(message, false);
    }

    private void showSafetyDialog(String message, boolean simulation) {
        if (isFinishing()) return;
        new AlertDialog.Builder(this).setTitle(simulation ? "Simulation alert" : "Trailwatch warning").setMessage(message)
                .setPositiveButton("Understood", null).show();
    }

    private void renderStoredState() {
        boolean active = prefs.getBoolean("tracking_active", false);
        updateTrackButton(active);
        nodeField.setEnabled(!active);
        long records = new LocalSampleStore(this).getRecordCount();
        recordsValue.setText(Long.toString(records));
        taggedValue.setText(prefs.getBoolean("test_mode", true) ? "TEST" : "REAL");
        taggedValue.setTextColor(prefs.getBoolean("test_mode", true) ? AMBER : GREEN);
        if (active) showLoadingState();
        else {
            stateView.setText("Not tracking");
            gpsView.setText(records == 0 ? "No records yet" : "Records saved on this phone");
            gpsSpinner.setVisibility(View.GONE);
            skeletonLong.setVisibility(View.GONE);
            skeletonShort.setVisibility(View.GONE);
        }
        String lastSafetyMessage = prefs.getString("last_event_message", "");
        if (!lastSafetyMessage.isEmpty()) {
            safetyView.setText(lastSafetyMessage);
            safetyView.setVisibility(View.VISIBLE);
        }
        boolean emergencyPending = prefs.getBoolean("flag_emergency", false);
        cancelSosButton.setVisibility(emergencyPending ? View.VISIBLE : View.GONE);
        if (emergencyPending) {
            safetyView.setText("SOS PENDING · delivery not confirmed");
            safetyView.setVisibility(View.VISIBLE);
            boolean showNotSentCard = service == null || !service.isTransportConnected() || service.isTransportSimulated();
            sosErrorCard.setVisibility(showNotSentCard ? View.VISIBLE : View.GONE);
        } else {
            sosErrorCard.setVisibility(View.GONE);
            if (prefs.getBoolean("flag_link_lost", false)) { safetyView.setText("LINK LOST"); safetyView.setVisibility(View.VISIBLE); }
            else if (prefs.getBoolean("flag_low_battery", false)) { safetyView.setText("Phone battery below 20%"); safetyView.setVisibility(View.VISIBLE); }
            else if (prefs.getBoolean("flag_turn_back_received", false)) { safetyView.setText("STORM - TURN BACK received"); safetyView.setVisibility(View.VISIBLE); }
        }
        updateNodeIdState(false);
        updateModeDisplay();
    }

    private String waitingForGpsDetail() {
        if (service != null && service.isNoFixAfter60Seconds()) {
            int visible = Math.max(0, service.getSatellitesVisible());
            int used = Math.max(0, service.getSatellitesUsed());
            return "No GPS fix yet · " + visible + " satellites visible, " + used
                    + " used. Phone GPS needs open sky and does not work indoors. Go outside and wait 3-5 minutes.";
        }
        return "Move to open sky. Records start at first fix.";
    }

    private void showLoadingState() {
        stateView.setText("Waiting for GPS fix…");
        gpsView.setText(waitingForGpsDetail());
        gpsView.setTextColor(MUTED);
        gpsSpinner.setVisibility(View.VISIBLE);
        skeletonLong.setVisibility(View.VISIBLE);
        skeletonShort.setVisibility(View.VISIBLE);
    }

    private void updateTrackButton(boolean active) {
        if (trackButton == null) return;
        boolean validNode = isNodeIdValid();
        setTextWithScale(trackButton, active ? "Stop tracking" : "Start GPS tracking");
        trackButton.setEnabled(true);
        if (active) {
            trackButton.setBackground(rippleBackground(R.drawable.tw_button_ghost, false, 16));
            trackButton.setTextColor(getColor(R.color.tw_text_primary));
        } else if (validNode) {
            trackButton.setBackground(rippleBackground(R.drawable.tw_button_primary, false, 16));
            trackButton.setTextColor(getColor(R.color.tw_on_primary));
        } else {
            GradientDrawable disabled = new GradientDrawable();
            disabled.setColor(getColor(R.color.tw_disabled_bg));
            disabled.setCornerRadius(dp(16));
            disabled.setStroke(dp(1), getColor(R.color.tw_border));
            trackButton.setBackground(disabled);
            trackButton.setTextColor(getColor(R.color.tw_hint));
        }
        if (trackHelpView != null) {
            trackHelpView.setVisibility(!active && !validNode ? View.VISIBLE : View.GONE);
        }
    }

    private boolean isLocationError(String message) {
        return message != null && (message.contains("Location permission")
                || message.contains("Turn on Location") || message.contains("GPS was turned off")
                || message.contains("Could not start GPS"));
    }

    private void updateHardwareStatus() {
        updateConnectionStrip();
    }

    private void selectOperatingMode(boolean testMode) {
        if (modeSelector == null) return;
        int id = testMode ? testModeOption.getId() : liveModeOption.getId();
        if (modeSelector.getCheckedRadioButtonId() != id) {
            changingModeSelection = true;
            try {
                modeSelector.check(id);
            } finally {
                changingModeSelection = false;
            }
        }
    }

    private void applyOperatingMode(boolean testMode) {
        boolean previous = prefs.getBoolean("test_mode", true);
        prefs.edit().putBoolean("test_mode", testMode).apply();
        selectOperatingMode(testMode);
        if (service != null) service.setTestMode(testMode);
        else if (previous != testMode) appendLocalEvent(testMode ? "TEST_MODE_ON" : "LIVE_MODE_ON",
                testMode ? "TEST mode enabled · records marked TEST" : "LIVE mode selected · records stay on this phone; ESP32 handoff only while connected, base delivery not confirmed", false);
        if (!testMode) resetSimulationState();
        updateModeDisplay();
    }

    private void updateModeDisplay() {
        if (prefs == null) return;
        boolean testMode = prefs.getBoolean("test_mode", true);
        boolean tracking = prefs.getBoolean("tracking_active", false);
        updateConnectionStrip();
        if (modeSelector != null) {
            int selectedModeId = testMode ? testModeOption.getId() : liveModeOption.getId();
            if (lastAnimatedModeId != View.NO_ID && lastAnimatedModeId != selectedModeId) {
                animateScaleChange(testMode ? testModeOption : liveModeOption);
            }
            lastAnimatedModeId = selectedModeId;
            modeSelector.setEnabled(!tracking);
            testModeOption.setEnabled(!tracking);
            liveModeOption.setEnabled(!tracking);
            testModeOption.setTextColor(testMode ? getColor(R.color.tw_on_amber) : MUTED);
            liveModeOption.setTextColor(!testMode ? getColor(R.color.tw_on_primary) : MUTED);
        }
        if (simulatorButton != null) simulatorButton.setVisibility(testMode ? View.VISIBLE : View.GONE);
        if (taggedValue != null) {
            taggedValue.setText(testMode ? "TEST" : "REAL");
            taggedValue.setTextColor(testMode ? AMBER : GREEN);
        }
    }

    private void addSimulationButton(LinearLayout parent, String title, Runnable action) {
        Button button = button(title, R.drawable.tw_button_ghost);
        button.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = params(-1, -2);
        lp.topMargin = dp(4);
        parent.addView(button, lp);
    }

    private void resetSimulationState() {
        if (simulationCountdown != null) simulationCountdown.cancel();
        if (simulationDialog != null && simulationDialog.isShowing()) simulationDialog.dismiss();
        simulationPromptPending = false;
        simulationState = new HikerSafetyState();
        simulationState.restoreFlags(false, false, false, false, true);
        simulationState.setListener(this::onSimulationSafetyEvent);
        if (safetyView != null) {
            safetyView.setVisibility(View.GONE);
        }
    }

    private void connectSimulatedLink() {
        if (!prefs.getBoolean("test_mode", true)) return;
        if (service == null || !service.isActive()) {
            Toast.makeText(this, "Start GPS tracking first", Toast.LENGTH_SHORT).show();
            return;
        }
        if (fakeEsp32Transport == null) fakeEsp32Transport = new FakeEsp32Transport();
        service.installTransport(fakeEsp32Transport, PhoneLinkDesign.BLE);
    }

    private void disconnectSimulatedLink() {
        if (service != null && service.isTransportSimulated()) service.installTransport(null, PhoneLinkDesign.BLE);
    }

    private void sendSimulatedAck() {
        if (!prefs.getBoolean("test_mode", true)) return;
        FakeEsp32Transport fake = service == null ? null : service.getSimulatedTransport();
        if (fake == null) {
            Toast.makeText(this, "Connect the simulated link first", Toast.LENGTH_SHORT).show();
            return;
        }
        fake.fakeDownlink(new HikerDownlink(nodeField.getText().toString().trim(), null, null, HikerDownlink.Type.ACKNOWLEDGEMENT));
    }

    private void closeSimulatedReplySlot(boolean received) {
        if (!prefs.getBoolean("test_mode", true)) return;
        FakeEsp32Transport fake = service == null ? null : service.getSimulatedTransport();
        if (fake == null) {
            Toast.makeText(this, "Connect the simulated link first", Toast.LENGTH_SHORT).show();
            return;
        }
        fake.closeReplySlot(received);
    }

    private void simulateDownlink(HikerDownlink.Type type) {
        String id = nodeField == null ? "" : nodeField.getText().toString().trim();
        simulationState.onDownlink(new HikerDownlink(id, null, null, type));
    }

    private void simulateThreeMissedReplies() {
        simulationState.onReplySlotClosed(false);
        simulationState.onReplySlotClosed(false);
        simulationState.onReplySlotClosed(false);
    }

    private void onSimulationSafetyEvent(String type, String message, boolean urgent) {
        String visible = "SIMULATION · " + message;
        appendLocalEvent(type, visible, urgent, "SIMULATION");
        safetyView.setText(visible);
        safetyView.setVisibility(View.VISIBLE);
        safetyView.setTextColor(urgent ? ERROR : AMBER);
        if (urgent || "LOW_BATTERY".equals(type)) AlertFeedback.alert(this, type);
        if ("OFF_TRAIL".equals(type) || "STORM_TURN_BACK".equals(type) || "SOS_RECEIVED".equals(type)) {
            showSafetyDialog(visible, true);
        }
    }

    private void simulateInactivityPrompt() {
        if (simulationPromptPending || isFinishing()) return;
        simulationPromptPending = true;
        appendLocalEvent("INACTIVITY_PROMPT", "SIMULATION · ARE YOU OK? Response required within 15 seconds", true, "SIMULATION");
        AlertFeedback.alert(this, "INACTIVITY_PROMPT");
        simulationDialog = new AlertDialog.Builder(this)
                .setTitle("SIMULATION · ARE YOU OK?")
                .setMessage("This is a test prompt. Respond within 15 seconds.")
                .setCancelable(false)
                .setPositiveButton("I'm OK", null)
                .create();
        simulationDialog.setOnShowListener(dialog -> simulationDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            simulationPromptPending = false;
            if (simulationCountdown != null) simulationCountdown.cancel();
            appendLocalEvent("INACTIVITY_CONFIRMED", "SIMULATION · Hiker answered I'm OK", false, "SIMULATION");
            safetyView.setText("SIMULATION · Hiker checked in");
            safetyView.setVisibility(View.VISIBLE);
            simulationDialog.dismiss();
        }));
        simulationDialog.show();
        simulationCountdown = new CountDownTimer(15000L, 1000L) {
            @Override public void onTick(long remaining) {
                if (simulationDialog != null && simulationDialog.isShowing()) {
                    simulationDialog.setMessage("Test prompt · respond within " + ((remaining + 999L) / 1000L) + " seconds.");
                }
            }
            @Override public void onFinish() {
                if (!simulationPromptPending) return;
                simulationPromptPending = false;
                if (simulationDialog != null && simulationDialog.isShowing()) simulationDialog.dismiss();
                simulationState.requestEmergency("inactivity timeout");
            }
        }.start();
    }

    private void appendLocalEvent(String type, String message, boolean urgent) {
        appendLocalEvent(type, message, urgent, prefs.getBoolean("test_mode", true) ? "TEST" : "REAL");
    }

    private void appendLocalEvent(String type, String message, boolean urgent, String source) {
        try {
            JSONObject event = new JSONObject();
            event.put("record_type", "safety_event");
            String id = prefs.getString("node_id", "");
            event.put("node_id", id.isEmpty() ? JSONObject.NULL : id);
            event.put("captured_at_utc", Instant.now().toString());
            event.put("event_type", type);
            event.put("message", message);
            event.put("urgent", urgent);
            event.put("source", source);
            new LocalSampleStore(this).appendRecord(event);
        } catch (Exception ignored) { }
    }

    private void exportLog() {
        if (new LocalSampleStore(this).getRecordCount() == 0) {
            Toast.makeText(this, "No GPS or safety records to export yet", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/x-ndjson");
        intent.putExtra(Intent.EXTRA_TITLE, LocalSampleStore.FILE_NAME);
        startActivityForResult(intent, EXPORT_REQUEST);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == BLUETOOTH_ENABLE_REQUEST) {
            if (result == RESULT_OK && pendingBluetoothAddress != null) {
                transportManager.connectBluetooth(pendingBluetoothAddress);
            } else {
                transportManager.reportError(TransportType.BLUETOOTH, "Phone Bluetooth was not enabled");
            }
            pendingBluetoothAddress = null;
            return;
        }
        if (request != EXPORT_REQUEST || result != RESULT_OK || data == null || data.getData() == null) return;
        boolean exported = false;
        try (FileInputStream in = new FileInputStream(new LocalSampleStore(this).getFile());
             OutputStream out = getContentResolver().openOutputStream(data.getData(), "wt")) {
            if (out == null) throw new IllegalStateException("Could not open export destination");
            byte[] buffer = new byte[8192]; int n;
            while ((n = in.read(buffer)) >= 0) out.write(buffer, 0, n);
            exported = true;
        } catch (Exception e) {
            Toast.makeText(this, "Export failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
        if (exported) {
            Toast.makeText(this, "GPS and safety log exported", Toast.LENGTH_SHORT).show();
            askToClearAfterExport();
        }
    }

    private void confirmClearLogs() {
        new AlertDialog.Builder(this)
                .setTitle("Clear local logs?")
                .setMessage("This removes the GPS and safety records saved on this phone. This cannot be undone.")
                .setNegativeButton("Keep logs", null)
                .setPositiveButton("Continue", (dialog, which) -> confirmDeleteLogs())
                .show();
    }

    private void askToClearAfterExport() {
        new AlertDialog.Builder(this)
                .setTitle("Export complete")
                .setMessage("Would you also like to clear the local copy from this phone?")
                .setNegativeButton("Keep local copy", null)
                .setPositiveButton("Continue", (dialog, which) -> confirmDeleteLogs())
                .show();
    }

    private void confirmDeleteLogs() {
        new AlertDialog.Builder(this)
                .setTitle("Delete all local logs?")
                .setMessage("Confirm permanent deletion of every saved GPS sample and safety event.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete logs", (dialog, which) -> clearLocalLogs())
                .show();
    }

    private void clearLocalLogs() {
        boolean cleared;
        if (service != null) {
            cleared = service.clearLocalLog();
        } else {
            java.io.File logFile = new LocalSampleStore(this).getFile();
            cleared = !logFile.exists() || logFile.delete();
        }
        if (!cleared) {
            Toast.makeText(this, "Could not clear local logs", Toast.LENGTH_LONG).show();
            return;
        }
        sessionSampleCount = 0;
        recordsValue.setText("0");
        if (!trackingServiceRunning) gpsView.setText("No records yet");
        updateGpsStatus();
        Toast.makeText(this, "Local logs cleared", Toast.LENGTH_SHORT).show();
    }

    private void requestForegroundLocationWithExplanation() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            continuePermissionFlow();
            return;
        }
        explainAndRequest("Location permission", "GPS tracking uses your location to record the hiker's position.",
                new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION});
    }

    private void continuePermissionFlow() {
        if (Build.VERSION.SDK_INT >= 29 && checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            explainAndRequest("Background location", "Background location lets GPS tracking continue while the screen is off.",
                    new String[]{Manifest.permission.ACCESS_BACKGROUND_LOCATION});
            return;
        }
        requestOptionalPermissions();
    }

    private void requestOptionalPermissions() {
        java.util.ArrayList<String> missing = new java.util.ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) missing.add(Manifest.permission.POST_NOTIFICATIONS);
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) missing.add(Manifest.permission.BLUETOOTH_SCAN);
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) missing.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        if (missing.isEmpty()) { finishPermissionFlow(); return; }
        String reason = missing.get(0).equals(Manifest.permission.POST_NOTIFICATIONS)
                ? "Notifications are used for safety alerts and the foreground tracking service."
                : "Bluetooth permissions are used to connect to the ESP32 board. GPS-only tracking still works if denied.";
        explainAndRequest("Permission needed", reason, missing.toArray(new String[0]));
    }

    private void explainAndRequest(String title, String message, String[] permissions) {
        pendingPermissions = permissions;
        new AlertDialog.Builder(this).setTitle(title).setMessage(message)
                .setPositiveButton("Continue", (dialog, which) -> requestPermissions(pendingPermissions, LOCATION_PERMISSION_REQUEST))
                .setNegativeButton("Not now", (dialog, which) -> onPermissionDenied(permissions[0]))
                .show();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(request, permissions, grantResults);
        if (request == BLUETOOTH_PERMISSION_REQUEST) {
            handleBluetoothPermissionResult(grantResults);
            return;
        }
        if (request != LOCATION_PERMISSION_REQUEST) return;
        String denied = null;
        for (int i = 0; i < grantResults.length; i++) if (grantResults[i] != PackageManager.PERMISSION_GRANTED) { denied = permissions[i]; break; }
        if (denied != null) { onPermissionDenied(denied); return; }
        if (requestingBackgroundPermission) requestingBackgroundPermission = false;
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            onPermissionDenied(Manifest.permission.ACCESS_FINE_LOCATION);
            return;
        }
        if (Build.VERSION.SDK_INT >= 29 && checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestingBackgroundPermission = true;
            continuePermissionFlow();
            return;
        }
        requestOptionalPermissions();
    }

    private void onPermissionDenied(String permission) {
        requestedStart = false;
        String label = permission.equals(Manifest.permission.POST_NOTIFICATIONS) ? "Notifications permission denied." : permission.startsWith("android.permission.BLUETOOTH") ? "Bluetooth permission denied; GPS-only mode is available." : "Location permission denied.";
        showLocationError(label + " Open app settings to change permissions.");
        updatePermissionStatus();
        if (permission.startsWith("android.permission.BLUETOOTH") || permission.equals(Manifest.permission.POST_NOTIFICATIONS)) finishPermissionFlow();
    }

    private void finishPermissionFlow() {
        updatePermissionStatus();
        if (requestedStart && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            requestedStart = false;
            String id = prefs.getString("node_id", "");
            if (gpsEnabled()) startTrackingService(id);
        }
    }

    private boolean gpsEnabled() {
        android.location.LocationManager manager = (android.location.LocationManager) getSystemService(LOCATION_SERVICE);
        if (manager != null && manager.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER)) return true;
        new AlertDialog.Builder(this).setTitle("Turn on GPS").setMessage("GPS must be on to track the hiker's location.")
                .setPositiveButton("Settings", (dialog, which) -> startActivity(new Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)))
                .setNegativeButton("Cancel", null).show();
        return false;
    }

    private void updatePermissionStatus() {
        if (permissionStatusView == null) return;
        boolean locationGranted = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        boolean backgroundGranted = Build.VERSION.SDK_INT < 29
                || checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED;
        boolean notificationsGranted = Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        boolean bt = Build.VERSION.SDK_INT >= 31
                ? checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                    && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                : checkSelfPermission(Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED;
        String loc = locationGranted ? "Location: on" : "Location: off";
        String bg = backgroundGranted ? "Background: on" : "Background: off";
        String notify = notificationsGranted ? "Notifications: on" : "Notifications: off";
        permissionStatusView.setText(loc + " · " + bg + " · " + notify + " · Bluetooth: " + (bt ? "permission on" : "permission off"));

        if (locationRow != null) {
            locationRow.value.setText(!locationGranted ? "Off"
                    : backgroundGranted ? "On" : "On · Background off");
            locationFixButton.setVisibility(!locationGranted || !backgroundGranted ? View.VISIBLE : View.GONE);
            setStatusDot(locationRow.dot, !locationGranted ? ERROR
                    : !backgroundGranted || !notificationsGranted || !bt ? AMBER : GREEN);
        }
    }

    private void updateGpsStatus() {
        LocationManager manager = (LocationManager) getSystemService(LOCATION_SERVICE);
        boolean gpsOn = manager != null && manager.isProviderEnabled(LocationManager.GPS_PROVIDER);
        boolean permission = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        long reference = lastFixTimeMillis > 0 ? lastFixTimeMillis : trackingStartedAtMillis;
        long age = reference > 0 ? Math.max(0, (System.currentTimeMillis() - reference) / 1000L) : -1;
        String fix = age < 0 ? "no fix yet" : "last fix " + age + " s ago";
        String provider = lastFixProvider == null ? "" : " · " + lastFixProvider;
        gpsStatusView.setText("GPS · permission " + (permission ? "granted" : "denied")
                + " · services " + (gpsOn ? "ON" : "OFF")
                + " · tracking service " + (trackingServiceRunning ? "RUNNING" : "STOPPED")
                + provider + " · " + (lastFixAccuracy == null ? "accuracy —" : String.format(Locale.US, "accuracy %.1f m", lastFixAccuracy))
                + " · " + (lastFixSatellites == null ? "satellites —" : "satellites " + lastFixSatellites)
                + " · " + fix + " · samples " + sessionSampleCount);
        gpsStatusView.setTextColor(age > 30 ? AMBER : MUTED);

        String state = trackingServiceRunning && service != null ? service.getGpsState() : "STOPPED";
        String stateText = "GPS state · " + state;
        long lostAge = -1L;
        if (trackingServiceRunning && service != null && "LOST".equals(state)) {
            lostAge = service.getGpsLostAgeSeconds();
            String ago = lostAge < 60L ? lostAge + " s ago" : (lostAge / 60L) + " min ago";
            Float lastAccuracy = service.getLastGpsAccuracyM();
            stateText += " · GPS lost " + ago + ", last fix "
                    + (lastAccuracy == null ? "±—" : String.format(Locale.US, "±%.1f m", lastAccuracy));
        }
        gpsStateView.setText(stateText);
        int stateColor = "GOOD".equals(state) ? GREEN : "WEAK".equals(state) ? AMBER
                : "LOST".equals(state) ? ERROR : "ESTIMATED".equals(state)
                ? getColor(R.color.tw_lake_blue_text) : MUTED;
        gpsStateView.setTextColor(stateColor);

        String accuracy = lastFixAccuracy == null ? "" : String.format(Locale.US, "±%.0f m", lastFixAccuracy);
        String compactGps;
        if (!trackingServiceRunning) {
            compactGps = "Stopped";
        } else if ("LOST".equals(state)) {
            String ago = lostAge < 0 ? "" : lostAge < 60L ? lostAge + " s ago" : (lostAge / 60L) + " min ago";
            compactGps = ago.isEmpty() ? "Lost" : "Lost " + ago;
        } else if ("GOOD".equals(state)) {
            compactGps = "Good" + (accuracy.isEmpty() ? "" : " · " + accuracy)
                    + (lastFixSatellites == null ? "" : " · " + lastFixSatellites + " sats");
        } else if ("ESTIMATED".equals(state)) {
            compactGps = "Estimated" + (accuracy.isEmpty() ? "" : " · " + accuracy);
        } else if (trackingServiceRunning && ("WEAK".equals(state) || "POOR".equals(state) || "DEGRADED".equals(state))) {
            compactGps = "Weak" + (accuracy.isEmpty() ? "" : " · " + accuracy);
        } else {
            compactGps = "Searching…";
        }
        gpsRow.value.setText(compactGps);
        gpsRow.value.setTextColor(stateColor);
        int gpsDot = !permission || !gpsOn ? ERROR
                : !trackingServiceRunning ? getColor(R.color.tw_disabled_text)
                : "LOST".equals(state) ? ERROR
                : "GOOD".equals(state) && age >= 0 && age <= 30 ? GREEN
                : "WEAK".equals(state) || "POOR".equals(state) || "DEGRADED".equals(state)
                    || "ESTIMATED".equals(state) || age < 0 || age > 30 ? AMBER
                : getColor(R.color.tw_disabled_text);
        setStatusDot(gpsRow.dot, gpsDot);

        int visible = service == null ? -1 : service.getSatellitesVisible();
        int used = service == null ? -1 : service.getSatellitesUsed();
        Float bestCn0 = service == null ? null : service.getBestSatelliteCn0DbHz();
        String sky = "Sky: " + (visible < 0 ? "—" : visible) + " visible · "
                + (used < 0 ? "—" : used) + " used · best signal "
                + (bestCn0 == null ? "—" : String.format(Locale.US, "%.1f dB-Hz", bestCn0));
        if (service != null && service.isNoFixAfter60Seconds()) {
            sky += " · No fix yet, go to open sky, away from buildings and trees";
        }
        skyStatusView.setText(sky);
        boolean noFixWarning = service != null && service.isNoFixAfter60Seconds();
        skyStatusView.setTextColor(noFixWarning ? AMBER : MUTED);
        skyRow.value.setText(visible < 0 || used < 0 ? "—" : visible + " visible · " + used + " used");
        setStatusDot(skyRow.dot, noFixWarning ? AMBER : visible > 0 ? GREEN
                : getColor(R.color.tw_disabled_text));
        skyStatusRow.setVisibility(trackingServiceRunning ? View.VISIBLE : View.GONE);
    }

    private void updateGpsStatus(Location location, Integer satellites, long records) {
        String rawProvider = location.getProvider();
        lastFixProvider = LocationManager.GPS_PROVIDER.equals(rawProvider) ? "GPS satellite"
                : LocationManager.NETWORK_PROVIDER.equals(rawProvider) ? "network"
                : "fused".equalsIgnoreCase(rawProvider) ? "fused" : rawProvider;
        lastFixAccuracy = location.hasAccuracy() ? location.getAccuracy() : null;
        lastFixSatellites = satellites;
        lastFixTimeMillis = System.currentTimeMillis();
        sessionSampleCount = records;
        updateGpsStatus();
    }

    private void updateBluetoothStatus() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        String adapterState;
        try { adapterState = adapter == null ? "not supported" : adapter.isEnabled() ? "ON" : "OFF"; }
        catch (SecurityException denied) { adapterState = "permission denied"; }
        bluetoothStatusView.setText("Phone Bluetooth · " + adapterState);
        bluetoothRow.value.setText("ON".equals(adapterState) ? "On"
                : "not supported".equals(adapterState) ? "Not supported" : "Off");
        bluetoothStatusView.setTextColor("permission denied".equals(adapterState) ? AMBER : MUTED);
        setStatusDot(bluetoothRow.dot, "ON".equals(adapterState) ? GREEN
                : "OFF".equals(adapterState) || "permission denied".equals(adapterState) ? AMBER
                : getColor(R.color.tw_disabled_text));
    }

    private void refreshTransportDevices() {
        if (transportManager == null || deviceArrayAdapter == null) return;
        pairedBluetoothDevices.clear();
        supportedUsbDevices.clear();
        transportDeviceLabels.clear();
        TransportType type = transportManager.getSelectedType();
        int selected = -1;
        if (type == TransportType.BLUETOOTH) {
            pairedBluetoothDevices.addAll(transportManager.getPairedBluetoothDevices());
            String lastAddress = prefs.getString(TransportManager.PREF_LAST_BLUETOOTH_ADDRESS, "");
            for (int i = 0; i < pairedBluetoothDevices.size(); i++) {
                BluetoothDevice device = pairedBluetoothDevices.get(i);
                String name = safeBluetoothName(device);
                transportDeviceLabels.add(name + " · " + device.getAddress());
                if (device.getAddress().equals(lastAddress)) selected = i;
            }
            if (selected < 0 && !pairedBluetoothDevices.isEmpty()) {
                selected = 0;
                for (int i = 0; i < pairedBluetoothDevices.size(); i++) {
                    if (isSupportedEsp32BluetoothName(safeBluetoothName(pairedBluetoothDevices.get(i)))) {
                        selected = i;
                        break;
                    }
                }
            }
            if (pairedBluetoothDevices.isEmpty()) {
                transportDeviceLabels.add("No paired devices · pair " + ESP32_PAIRING_NAMES_HINT);
            }
        } else if (type == TransportType.USB) {
            supportedUsbDevices.addAll(transportManager.getSupportedUsbDevices());
            for (int i = 0; i < supportedUsbDevices.size(); i++) {
                UsbDevice device = supportedUsbDevices.get(i);
                transportDeviceLabels.add(String.format(Locale.US, "USB %04X:%04X · device %d",
                        device.getVendorId(), device.getProductId(), device.getDeviceId()));
            }
            if (supportedUsbDevices.isEmpty()) transportDeviceLabels.add("No supported USB serial device found");
            else selected = 0;
        } else {
            transportDeviceLabels.add("SIMULATED · no real ESP32");
            selected = 0;
        }
        suppressDeviceCallback = true;
        deviceArrayAdapter.clear();
        deviceArrayAdapter.addAll(transportDeviceLabels);
        deviceArrayAdapter.notifyDataSetChanged();
        selectedDeviceIndex = selected;
        if (!transportDeviceLabels.isEmpty()) deviceSpinner.setSelection(selected >= 0 ? selected : 0);
        suppressDeviceCallback = false;
        deviceSpinner.setEnabled(type != TransportType.SIMULATED
                && ((type == TransportType.BLUETOOTH && !pairedBluetoothDevices.isEmpty())
                || (type == TransportType.USB && !supportedUsbDevices.isEmpty())));
        pairDeviceButton.setVisibility(type == TransportType.BLUETOOTH ? View.VISIBLE : View.GONE);
        updateTransportActionButton();
    }

    private void updateTransportActionButton() {
        if (transportActionButton == null || transportManager == null) return;
        ConnectionState state = transportManager.getState();
        transportActionButton.setText(state == ConnectionState.CONNECTED || state == ConnectionState.CONNECTING
                ? "Disconnect" : state == ConnectionState.ERROR ? "Retry connect" : "Connect");
    }

    private void toggleEsp32Connection() {
        ConnectionState state = transportManager.getState();
        if (state == ConnectionState.CONNECTED || state == ConnectionState.CONNECTING) {
            transportManager.disconnect();
            return;
        }
        switch (transportManager.getSelectedType()) {
            case BLUETOOTH:
                requestBluetoothPermissionOrConnect();
                break;
            case USB:
                if (selectedDeviceIndex < 0 || selectedDeviceIndex >= supportedUsbDevices.size()) {
                    transportManager.reportError(TransportType.USB, "Connect a supported USB serial adapter and retry");
                } else {
                    transportManager.connectUsb(supportedUsbDevices.get(selectedDeviceIndex).getDeviceId(),
                            prefs.getInt("esp32_usb_baud_rate", DEFAULT_USB_BAUD_RATE));
                }
                break;
            case SIMULATED:
                if (!prefs.getBoolean("test_mode", true)) {
                    transportManager.reportError(TransportType.SIMULATED, "Simulated transport is available only in TEST mode");
                } else {
                    transportManager.connectSimulated();
                }
                break;
        }
    }

    private void requestBluetoothPermissionOrConnect() {
        if (Build.VERSION.SDK_INT >= 31
                && (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED)) {
            new AlertDialog.Builder(this).setTitle("Bluetooth permission")
                    .setMessage("Bluetooth permissions let Trailwatch list paired devices and connect to "
                            + ESP32_PAIRING_NAMES_HINT + ". The app uses Classic Bluetooth SPP.")
                    .setNegativeButton("Not now", null)
                    .setPositiveButton("Continue", (dialog, which) -> requestPermissions(new String[]{
                            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN
                    }, BLUETOOTH_PERMISSION_REQUEST))
                    .show();
            return;
        }
        connectSelectedBluetooth();
    }

    private void connectSelectedBluetooth() {
        if (selectedDeviceIndex < 0) selectedDeviceIndex = deviceSpinner.getSelectedItemPosition();
        if (selectedDeviceIndex < 0 || selectedDeviceIndex >= pairedBluetoothDevices.size()) {
            transportManager.reportError(TransportType.BLUETOOTH,
                    "No paired device selected. Pair " + ESP32_PAIRING_NAMES_HINT + " in Bluetooth settings.");
            return;
        }
        BluetoothDevice device = pairedBluetoothDevices.get(selectedDeviceIndex);
        pendingBluetoothAddress = device.getAddress();
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        try {
            if (adapter == null) {
                transportManager.reportError(TransportType.BLUETOOTH, "Bluetooth is not supported on this phone");
            } else if (!adapter.isEnabled()) {
                startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), BLUETOOTH_ENABLE_REQUEST);
            } else {
                transportManager.connectBluetooth(pendingBluetoothAddress);
            }
        } catch (SecurityException denied) {
            transportManager.reportError(TransportType.BLUETOOTH, "Bluetooth permission denied; grant it and retry");
        }
    }

    private void handleBluetoothPermissionResult(int[] grantResults) {
        boolean granted = grantResults.length == 2
                && grantResults[0] == PackageManager.PERMISSION_GRANTED
                && grantResults[1] == PackageManager.PERMISSION_GRANTED;
        if (granted) {
            refreshTransportDevices();
            connectSelectedBluetooth();
        } else {
            transportManager.reportError(TransportType.BLUETOOTH, "Bluetooth permission denied · grant permission and retry");
            new AlertDialog.Builder(this).setTitle("Bluetooth permission denied")
                    .setMessage("Pair listing and ESP32 SPP connection need Bluetooth permissions. You can retry or choose USB serial.")
                    .setNegativeButton("Later", null)
                    .setPositiveButton("Retry", (dialog, which) -> requestBluetoothPermissionOrConnect())
                    .show();
        }
    }

    private boolean isSupportedEsp32BluetoothName(String name) {
        return ESP32_BLUETOOTH_NAME.equalsIgnoreCase(name)
                || TRAILHIKE_BLUETOOTH_NAME.equalsIgnoreCase(name);
    }

    private String safeBluetoothName(BluetoothDevice device) {
        try {
            String name = device.getName();
            return name == null || name.trim().isEmpty() ? "Bluetooth device" : name;
        } catch (SecurityException denied) {
            return "Bluetooth device";
        }
    }

    @Override public void onTransportStateChanged(TransportType type, ConnectionState state,
                                                   String message, String deviceName) {
        if (!transportObserverRegistered) return;
        runOnUiThread(() -> {
            if (!transportObserverRegistered || esp32LinkStatusView == null) return;
            if (designSpinner != null && transportManager != null
                    && designSpinner.getSelectedItemPosition() != type.ordinal()) {
                suppressDesignCallback = true;
                designSpinner.setSelection(type.ordinal());
                suppressDesignCallback = false;
            }
            String label = type == TransportType.BLUETOOTH ? "Bluetooth"
                    : type == TransportType.USB ? "USB" : "SIMULATED";
            String text = "ESP32 Link · " + state + " · " + label;
            if (deviceName != null && !deviceName.isEmpty()) text += " · " + deviceName;
            if (message != null && !message.isEmpty()) text += " · " + message;
            esp32LinkStatusView.setText(text);
            esp32LinkStatusView.setTextColor(state == ConnectionState.ERROR ? ERROR
                    : state == ConnectionState.CONNECTED ? GREEN
                    : state == ConnectionState.CONNECTING ? AMBER : MUTED);
            String compactLink = state == ConnectionState.CONNECTED
                    ? "Connected" + (deviceName == null || deviceName.isEmpty() ? "" : " · " + deviceName)
                    : state == ConnectionState.CONNECTING ? "Connecting…"
                    : state == ConnectionState.ERROR ? "Error" : "Disconnected";
            esp32Row.value.setText(compactLink);
            esp32Row.value.setTextColor(state == ConnectionState.CONNECTED ? GREEN
                    : state == ConnectionState.ERROR ? ERROR
                    : state == ConnectionState.CONNECTING ? AMBER : MUTED);
            setStatusDot(esp32Row.dot, state == ConnectionState.CONNECTED ? GREEN
                    : state == ConnectionState.ERROR ? ERROR
                    : state == ConnectionState.CONNECTING ? AMBER : getColor(R.color.tw_disabled_text));
            updateTransportActionButton();
            updateConnectionStrip();
        });
    }

    @Override public void onDownlink(HikerDownlink message) { }

    @Override public void onReplySlotClosed(boolean replyReceived) { }

    private void updateBatteryStatus() {
        if (batteryStatusView == null) return;
        String batteryLevel = phoneBatteryPercent < 0 ? "—" : phoneBatteryPercent + "%";
        String charging = phoneCharging ? "charging" : "not charging";
        String updated = batteryUpdatedAtMillis == 0 ? "not updated" : new java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(new java.util.Date(batteryUpdatedAtMillis));
        batteryStatusView.setText("Battery · " + batteryLevel + " · " + charging + " · updated " + updated);
        batteryRow.value.setText(batteryLevel + " · " + charging);
        batteryRow.value.setTextColor(phoneBatteryPercent < 20 && phoneBatteryPercent >= 0 ? AMBER : MUTED);
        setStatusDot(batteryRow.dot, phoneBatteryPercent < 0 ? getColor(R.color.tw_disabled_text)
                : phoneBatteryPercent < 20 ? AMBER : GREEN);
    }

    private void updateBatteryFromStickyIntent() {
        Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (battery != null) {
            int level = battery.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1);
            int scale = battery.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1);
            phoneBatteryPercent = level >= 0 && scale > 0 ? Math.round(level * 100f / scale) : -1;
            phoneCharging = battery.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0;
            batteryUpdatedAtMillis = System.currentTimeMillis();
            Log.d("TrailwatchStatus", "Battery update percent=" + phoneBatteryPercent + " charging=" + phoneCharging);
        }
        updateBatteryStatus();
        updatePermissionStatus();
    }

    private void maybePromptBatteryOptimization(Runnable continueTracking) {
        if (batteryOptimizationPromptShown || Build.VERSION.SDK_INT < 23) {
            continueTracking.run();
            return;
        }
        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
        if (pm == null || pm.isIgnoringBatteryOptimizations(getPackageName())) {
            continueTracking.run();
            return;
        }
        batteryOptimizationPromptShown = true;
        new AlertDialog.Builder(this).setTitle("Battery optimization")
                .setMessage("To keep GPS running with the screen off, set Trailwatch to 'No restrictions' / 'Don't optimize' in battery settings.")
                .setPositiveButton("Open settings", (dialog, which) -> {
                    continueTracking.run();
                    try {
                        startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                    } catch (RuntimeException ignored) {
                        Toast.makeText(this, "Open Trailwatch in battery settings", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Later", (dialog, which) -> continueTracking.run())
                .setOnCancelListener(dialog -> continueTracking.run())
                .show();
    }

    private boolean isXiaomiDevice() {
        String manufacturer = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER;
        String brand = Build.BRAND == null ? "" : Build.BRAND;
        return manufacturer.equalsIgnoreCase("Xiaomi")
                || brand.equalsIgnoreCase("Xiaomi")
                || brand.equalsIgnoreCase("Redmi")
                || brand.equalsIgnoreCase("POCO");
    }

    private boolean isTecnoDevice() {
        String manufacturer = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER;
        String brand = Build.BRAND == null ? "" : Build.BRAND;
        return manufacturer.equalsIgnoreCase("TECNO") || brand.equalsIgnoreCase("TECNO");
    }

    private void openBatterySettings() {
        Intent appDetails = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName()));
        boolean vendorSettings = isXiaomiDevice() || isTecnoDevice();
        Intent intent = vendorSettings
                ? appDetails
                : new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
        try {
            startActivity(intent);
            if (isXiaomiDevice()) {
                Toast.makeText(this, "Tap Battery saver, then choose No restrictions.", Toast.LENGTH_LONG).show();
            } else if (isTecnoDevice()) {
                Toast.makeText(this, "Open Battery settings and allow background activity. Wording varies by HiOS version.", Toast.LENGTH_LONG).show();
            }
        } catch (RuntimeException ignored) {
            try {
                startActivity(appDetails);
            } catch (RuntimeException ignoredAgain) {
                Toast.makeText(this, "Open Trailwatch in system settings", Toast.LENGTH_SHORT).show();
            }
        }
    }

    @Override protected void onResume() {
        super.onResume();
        updateBatteryFromStickyIntent();
        updatePermissionStatus();
        updateGpsStatus();
        updateBluetoothStatus();
        refreshTransportDevices();
        updateConnectionStrip();
        mainHandler.removeCallbacks(gpsAgeUpdater);
        mainHandler.post(gpsAgeUpdater);
        if (!bluetoothReceiverRegistered) {
            registerReceiver(bluetoothStateReceiver, new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED));
            bluetoothReceiverRegistered = true;
        }
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            android.bluetooth.BluetoothAdapter adapter = android.bluetooth.BluetoothAdapter.getDefaultAdapter();
            if (adapter != null && !adapter.isEnabled()) new AlertDialog.Builder(this).setTitle("Turn on Bluetooth").setMessage("Bluetooth can connect to the ESP32 board; GPS-only tracking remains available.")
                    .setPositiveButton("Settings", (dialog, which) -> startActivity(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)))
                    .setNegativeButton("Not now", null).show();
        }
    }

    @Override protected void onPause() {
        mainHandler.removeCallbacks(gpsAgeUpdater);
        if (bluetoothReceiverRegistered) {
            unregisterReceiver(bluetoothStateReceiver);
            bluetoothReceiverRegistered = false;
        }
        super.onPause();
    }

    @Override protected void onStart() {
        super.onStart();
        transportObserverRegistered = true;
        transportManager.addListener(this);
        refreshTransportDevices();
        transportManager.autoConnectLastBluetooth();
        if (prefs.getBoolean("tracking_active", false)) {
            String nodeId = prefs.getString("node_id", "");
            if (nodeId.matches("[A-Za-z0-9_-]{1,16}")) startTrackingService(nodeId);
            else prefs.edit().putBoolean("tracking_active", false).apply();
        }
    }

    @Override protected void onStop() {
        if (inactivityCountdown != null) inactivityCountdown.cancel();
        if (inactivityDialog != null && inactivityDialog.isShowing()) inactivityDialog.dismiss();
        if (simulationCountdown != null) simulationCountdown.cancel();
        if (simulationDialog != null && simulationDialog.isShowing()) simulationDialog.dismiss();
        if (sosProgressTimer != null) sosProgressTimer.cancel();
        mainHandler.removeCallbacks(sosHoldAction);
        simulationPromptPending = false;
        if (bound) {
            if (service != null) service.setListener(null);
            unbindService(connection);
            bound = false;
        }
        transportObserverRegistered = false;
        transportManager.removeListener(this);
        service = null;
        super.onStop();
    }

    private LinearLayout.LayoutParams params(int width, int height) { return new LinearLayout.LayoutParams(width, height); }
    private int dp(int value) {
        int resource = 0;
        switch (value) {
            case 4: resource = R.dimen.tw_space_1; break;
            case 8: resource = R.dimen.tw_space_2; break;
            case 12: resource = R.dimen.tw_space_3; break;
            case 16: resource = R.dimen.tw_space_4; break;
            case 20: resource = R.dimen.tw_space_5; break;
            case 24: resource = R.dimen.tw_space_6; break;
            default: break;
        }
        return resource == 0 ? Math.round(value * getResources().getDisplayMetrics().density)
                : getResources().getDimensionPixelSize(resource);
    }
}
